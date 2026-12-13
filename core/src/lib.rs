//! ValoStax core: talks to Riot's (unofficial) Valorant client endpoints and
//! valorant-api.com, and hands the app ready-to-draw JSON.
//!
//! Login itself happens in the app's WebView; the app passes us the tokens
//! from the `playvalorant.com/opt_in#access_token=...` redirect.

use std::{
    collections::{HashMap, HashSet},
    io::Read,
    sync::{
        Arc, Mutex, OnceLock,
        atomic::{AtomicU8, Ordering},
    },
    time::Duration,
};

use base64::Engine;
use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::jstring,
};
use reqwest::blocking::{Client, RequestBuilder};
use serde_json::{Value, json};

const VP: &str = "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741";
const RP: &str = "e59aa87c-4cbf-517a-5983-6e81511be9b7";
const KC: &str = "85ca954a-41f2-ce94-9b45-8ca3dd39a00d";
/// Store item type of a weapon skin level.
const SKIN_TYPE: &str = "e7c63390-eda7-46e0-bb7a-a6abdacd2433";
/// Entitlement types of the cosmetics a loadout can hold.
const CHROMA_TYPE: &str = "3ad1b2b2-acdb-4524-852f-954a76ddae0a";
const BUDDY_TYPE: &str = "dd3bf334-87f3-40bd-b043-682a57a8dc3a";
const SPRAY_TYPE: &str = "d5f120f8-ff8c-4aac-92ea-f2b5acbe9475";
const CARD_TYPE: &str = "3f296c07-64c3-494c-923b-fe692a4fa1bd";
const TITLE_TYPE: &str = "de7caa6b-adf7-4588-bbd1-143831e786c6";
const FLEX_TYPE: &str = "03a572de-4234-31ed-d344-ababa488f981";
/// Everyone owns the plain VALORANT card.
const DEFAULT_CARD: &str = "9fb348bc-41a0-91ad-8a3e-818035c4e561";
/// The same authorize URL the app's WebView opens; with the Riot session cookies it answers with fresh tokens.
const AUTH_URL: &str = "https://auth.riotgames.com/authorize?redirect_uri=https%3A%2F%2Fplayvalorant.com%2Fopt_in&client_id=play-valorant-web-prod&response_type=token%20id_token&nonce=1&scope=account%20openid";
/// The PC client's platform header; Riot's store endpoints require it.
const PLATFORM: &str = "ew0KCSJwbGF0Zm9ybVR5cGUiOiAiUEMiLA0KCSJwbGF0Zm9ybU9TIjogIldpbmRvd3MiLA0KCSJwbGF0Zm9ybU9TVmVyc2lvbiI6ICIxMC4wLjE5MDQyLjEuMjU2LjY0Yml0IiwNCgkicGxhdGZvcm1DaGlwc2V0IjogIlVua25vd24iDQp9";
/// Errors that mean "log in again" start with this, so the app can send the user back to the WebView.
const EXPIRED: &str = "EXPIRED";
/// The in-game order of weapon categories.
const CATEGORIES: [&str; 7] = ["Sidearm", "SMG", "Shotgun", "Rifle", "Sniper", "Heavy", "Melee"];

#[derive(Clone)]
struct Session {
    token: String,
    ent: String,
    puuid: String,
    shard: String,
    region: String,
    version: String,
    name: String,
}

#[derive(Default)]
pub struct Catalog {
    /// Skin by its own uuid and by its first level's uuid (the store sells the level).
    /// Each skin carries `_weapon` and `_category` added while indexing.
    pub skins: HashMap<String, Value>,
    pub tiers: HashMap<String, Value>,
    /// Item uuid -> its store `Cost` object ({currency uuid: amount}).
    pub prices: HashMap<String, Value>,
    pub bundles: HashMap<String, Value>,
    /// Buddy levels, sprays, cards and titles as {name, icon, kind, wide, large}.
    pub misc: HashMap<String, Value>,
}

static SESSION: Mutex<Option<Session>> = Mutex::new(None);
static CATALOG: Mutex<Option<Arc<Catalog>>> = Mutex::new(None);

fn client() -> &'static Client {
    static C: OnceLock<Client> = OnceLock::new();
    C.get_or_init(|| Client::builder().https_only(true).timeout(Duration::from_secs(30)).build().expect("http client"))
}

fn send(req: RequestBuilder) -> Result<Value, String> {
    let res = req.send().map_err(|e| format!("เชื่อมต่อไม่ได้: {e}"))?;
    let status = res.status();
    if status.as_u16() == 400 || status.as_u16() == 401 {
        return Err(format!("{EXPIRED}: HTTP {status}"));
    }
    if !status.is_success() {
        return Err(format!("HTTP {status} จาก {}", res.url().path()));
    }
    res.json().map_err(|e| format!("อ่านข้อมูลไม่ได้: {e}"))
}

fn riot(req: RequestBuilder, s: &Session) -> RequestBuilder {
    req.bearer_auth(&s.token)
        .header("X-Riot-Entitlements-JWT", &s.ent)
        .header("X-Riot-ClientPlatform", PLATFORM)
        .header("X-Riot-ClientVersion", &s.version)
}

fn session() -> Result<(Session, String), String> {
    let s = SESSION.lock().unwrap().clone().ok_or(format!("{EXPIRED}: ยังไม่ได้ล็อกอิน"))?;
    let pd = format!("https://pd.{}.a.pvp.net", s.shard);
    Ok((s, pd))
}

/// `data` of a valorant-api.com endpoint, fetched once per app run.
fn va(path: &str) -> Result<Arc<Value>, String> {
    static CACHE: Mutex<Option<HashMap<String, Arc<Value>>>> = Mutex::new(None);
    if let Some(v) = CACHE.lock().unwrap().as_ref().and_then(|m| m.get(path)) {
        return Ok(v.clone());
    }
    let v = Arc::new(send(client().get(format!("https://valorant-api.com/v1/{path}")))?["data"].take());
    CACHE.lock().unwrap().get_or_insert_with(HashMap::new).insert(path.into(), v.clone());
    Ok(v)
}

fn arr(v: &Value) -> &[Value] {
    v.as_array().map(Vec::as_slice).unwrap_or(&[])
}

fn first<'a>(vs: impl IntoIterator<Item = &'a Value>) -> Value {
    vs.into_iter().find(|v| !v.is_null()).cloned().unwrap_or(Value::Null)
}

// ───────────────────────────── API ─────────────────────────────

pub fn login(access: &str, id_token: &str) -> Result<Value, String> {
    let c = client();
    let ent = send(c.post("https://entitlements.auth.riotgames.com/api/token/v1").bearer_auth(access).json(&json!({})))?
        ["entitlements_token"]
        .as_str()
        .ok_or("ไม่ได้ entitlements token")?
        .to_string();
    let info = send(c.get("https://auth.riotgames.com/userinfo").bearer_auth(access))?;
    let puuid = info["sub"].as_str().ok_or("ไม่พบ PUUID")?.to_string();
    let name = format!(
        "{}#{}",
        info["acct"]["game_name"].as_str().unwrap_or("?"),
        info["acct"]["tag_line"].as_str().unwrap_or("?")
    );
    let geo = send(
        c.put("https://riot-geo.pas.si.riotgames.com/pas/v1/product/valorant")
            .bearer_auth(access)
            .json(&json!({ "id_token": id_token })),
    )?;
    let region = geo["affinities"]["live"].as_str().ok_or("ไม่พบภูมิภาคของบัญชี")?.to_string();
    let shard = match region.as_str() {
        "latam" | "br" => "na",
        r => r,
    }
    .to_string();
    let version = va("version")?["riotClientVersion"].as_str().ok_or("ไม่พบเวอร์ชันเกม")?.to_string();
    let s = Session { token: access.into(), ent, puuid, shard, region, version, name };
    let out = json!({ "name": s.name, "shard": s.shard });
    *SESSION.lock().unwrap() = Some(s);
    Ok(out)
}

pub fn store() -> Result<Value, String> {
    let (s, pd) = session()?;
    let c = client();
    let front = send(riot(c.post(format!("{pd}/store/v3/storefront/{}", s.puuid)), &s).json(&json!({})))
        // shortcut: v2 fallback for shards that haven't moved to v3; drop once v2 is gone.
        .or_else(|_| send(riot(c.get(format!("{pd}/store/v2/storefront/{}", s.puuid)), &s)))?;
    let cat = catalog(&s, &pd)?;
    let mut out = build_store(&front, &cat);
    out["name"] = json!(s.name);
    Ok(out)
}

/// Uuids of the skins this account owns.
pub fn owned() -> Result<Value, String> {
    let (s, pd) = session()?;
    let cat = catalog(&s, &pd)?;
    let e = send(riot(client().get(format!("{pd}/store/v1/entitlements/{}/{SKIN_TYPE}", s.puuid)), &s))?;
    let mut skins: Vec<&Value> = arr(&e["Entitlements"])
        .iter()
        .filter_map(|x| x["ItemID"].as_str().and_then(|id| cat.skins.get(id)))
        .map(|skin| &skin["uuid"])
        .collect();
    skins.dedup();
    Ok(json!({ "skins": skins }))
}

/// Every buyable-looking weapon skin in the game, for search.
pub fn all_skins() -> Result<Value, String> {
    let (s, pd) = session()?;
    let cat = catalog(&s, &pd)?;
    let mut out = Vec::new();
    let weapons = va("weapons")?;
    for w in arr(&weapons) {
        for skin in arr(&w["skins"]) {
            let name = skin["displayName"].as_str().unwrap_or_default();
            if skin["uuid"] == w["defaultSkinUuid"] || name.contains("Random Favorite") {
                continue;
            }
            let Some(l0) = skin["levels"][0]["uuid"].as_str() else { continue };
            let mut item = build_item(l0, &Value::Null, &cat);
            // shortcut: "can show up in the daily shop" is guessed from having a tier; bundle-only and
            // event skins (e.g. Champions) also have one. Replace if Riot ever exposes the offer list again.
            item["rotation"] = json!(!skin["contentTierUuid"].is_null());
            out.push(item);
        }
    }
    Ok(json!({ "skins": out }))
}

pub fn profile() -> Result<Value, String> {
    let (s, pd) = session()?;
    let c = client();
    let wallet = send(riot(c.get(format!("{pd}/store/v1/wallet/{}", s.puuid)), &s))?;
    // The rest is nice-to-have: one failing must not blank the whole page.
    let xp = send(riot(c.get(format!("{pd}/account-xp/v1/players/{}", s.puuid)), &s)).unwrap_or_default();
    let mmr = send(riot(c.get(format!("{pd}/mmr/v1/players/{}", s.puuid)), &s)).unwrap_or_default();
    let lo = player_loadout(&s, &pd).unwrap_or_default();
    let cat = catalog(&s, &pd)?;
    let tier = mmr["LatestCompetitiveUpdate"]["TierAfterUpdate"].as_u64().unwrap_or(0);
    let tiers = va("competitivetiers")?;
    let rank = arr(&tiers.as_array().and_then(|t| t.last()).cloned().unwrap_or_default()["tiers"])
        .iter()
        .find(|t| t["tier"].as_u64() == Some(tier))
        .cloned()
        .unwrap_or_default();
    let bal = &wallet["Balances"];
    Ok(json!({
        "name": s.name,
        "region": s.region.to_uppercase(),
        "level": first([&xp["Progress"]["Level"], &lo["Identity"]["AccountLevel"]]),
        "rank": rank["tierName"],
        "rankIcon": first([&rank["largeIcon"], &rank["smallIcon"]]),
        "rankColor": rank["color"].as_str().and_then(|h| h.get(..6)).map(|h| format!("#{h}")),
        "rr": mmr["LatestCompetitiveUpdate"]["RankedRatingAfterUpdate"],
        "card": misc(&cat, &lo["Identity"]["PlayerCardID"]),
        "title": misc(&cat, &lo["Identity"]["PlayerTitleID"])["name"],
        "vp": bal[VP], "rp": bal[RP], "kc": bal[KC],
    }))
}

/// What the account has equipped: card, title, sprays, and each gun's skin and buddy.
/// shortcut: v2 answered 404 for an AP account in Dec 2026; v3 is a guess, drop whichever stays dead.
fn player_loadout(s: &Session, pd: &str) -> Result<Value, String> {
    let get = |v: u8| {
        send(riot(client().get(format!("{pd}/personalization/v{v}/players/{}/playerloadout", s.puuid)), s))
            .inspect(|_| LOADOUT_V.store(v, Ordering::Relaxed))
    };
    get(2).or_else(|e| if e.contains("404") { get(3) } else { Err(e) })
}

/// The loadout API version that answered last; saving goes to the same one.
static LOADOUT_V: AtomicU8 = AtomicU8::new(2);

/// The agent the player used in their most recent match, if any.
fn last_agent(s: &Session, pd: &str) -> Result<Value, String> {
    let h = send(riot(client().get(format!("{pd}/match-history/v1/history/{}?startIndex=0&endIndex=1", s.puuid)), s))?;
    let id = h["History"][0]["MatchID"].as_str().ok_or("no match")?;
    let m = send(riot(client().get(format!("{pd}/match-details/v1/matches/{id}")), s))?;
    let me = arr(&m["players"]).iter().find(|p| p["subject"] == s.puuid.as_str()).cloned().unwrap_or_default();
    let ch = me["characterId"].as_str().unwrap_or_default().to_lowercase();
    let agents = va("agents?isPlayableCharacter=true")?;
    let a = arr(&agents).iter().find(|a| a["uuid"].as_str().is_some_and(|u| u.to_lowercase() == ch)).cloned().unwrap_or_default();
    Ok(json!({ "name": a["displayName"], "icon": a["displayIcon"], "portrait": first([&a["fullPortrait"], &a["bustPortrait"]]) }))
}

fn entitled(s: &Session, pd: &str, ty: &str) -> Result<Vec<Value>, String> {
    let e = send(riot(client().get(format!("{pd}/store/v1/entitlements/{}/{ty}", s.puuid)), s))?;
    Ok(arr(&e["Entitlements"]).to_vec())
}

/// Everything the account could equip: cards, titles, sprays, flex, buddies and, per weapon, owned skins with their chromas.
pub fn inventory() -> Result<Value, String> {
    let (s, pd) = session()?;
    let cat = catalog(&s, &pd)?;
    let types = [SKIN_TYPE, CHROMA_TYPE, BUDDY_TYPE, SPRAY_TYPE, CARD_TYPE, TITLE_TYPE, FLEX_TYPE];
    let got: Vec<Result<Vec<Value>, String>> =
        std::thread::scope(|sc| types.map(|t| sc.spawn(|| entitled(&s, &pd, t))).map(|h| h.join().unwrap()).into());
    let [levels, chromas, buddies, sprays, cards, titles, flex] =
        <[Vec<Value>; 7]>::try_from(got.into_iter().collect::<Result<Vec<_>, _>>()?).unwrap();
    let lo = player_loadout(&s, &pd)?;
    let weapons = va("weapons")?;
    Ok(build_inventory(&lo, &weapons, &cat, [&levels, &chromas, &buddies, &sprays, &cards, &titles, &flex]))
}

/// The last 10 matches, newest first, and the competitive RR history for the chart.
pub fn matches() -> Result<Value, String> {
    let (s, pd) = session()?;
    let c = client();
    let h = send(riot(c.get(format!("{pd}/match-history/v1/history/{}?startIndex=0&endIndex=10", s.puuid)), &s))?;
    let comp = send(riot(c.get(format!("{pd}/mmr/v1/players/{}/competitiveupdates?startIndex=0&endIndex=20&queue=competitive", s.puuid)), &s))
        .unwrap_or_default();
    let ids: Vec<&str> = arr(&h["History"]).iter().filter_map(|m| m["MatchID"].as_str()).collect();
    // One bad or rate-limited match is skipped, not the whole list.
    let (s, pd) = (&s, &pd);
    let details: Vec<Value> = std::thread::scope(|sc| {
        let hs: Vec<_> = ids.iter().map(|id| sc.spawn(move || send(riot(c.get(format!("{pd}/match-details/v1/matches/{id}")), s)).unwrap_or_default())).collect();
        hs.into_iter().map(|h| h.join().unwrap()).collect()
    });
    let agents = va("agents?isPlayableCharacter=true")?;
    let maps = va("maps")?;
    let out = build_matches(&s.puuid, &details, &comp, &agents, &maps);
    // Kept for the scoreboard, so opening a match needs no second download.
    *MATCHES.lock().unwrap() = details.into_iter().filter_map(|m| Some((m["matchInfo"]["matchId"].as_str()?.to_string(), m))).collect();
    Ok(out)
}

static MATCHES: Mutex<Vec<(String, Value)>> = Mutex::new(Vec::new());

/// The full scoreboard of one match: both teams, every player's stats, and who won each round.
pub fn match_detail(id: &str) -> Result<Value, String> {
    let (s, pd) = session()?;
    let cached = MATCHES.lock().unwrap().iter().find(|(k, _)| k == id).map(|(_, m)| m.clone());
    let mut m = match cached {
        Some(m) => m,
        None => send(riot(client().get(format!("{pd}/match-details/v1/matches/{id}")), &s))?,
    };
    // Match details leave names blank now; the name service still answers. Without it the table shows agents.
    let ids: Vec<&Value> = arr(&m["players"]).iter().map(|p| &p["subject"]).collect();
    if let Ok(names) = send(riot(client().put(format!("{pd}/name-service/v2/players")), &s).json(&ids)) {
        if let Some(players) = m["players"].as_array_mut() {
            for p in players {
                if let Some(n) = arr(&names).iter().find(|n| n["Subject"] == p["subject"]) {
                    p["gameName"] = n["GameName"].clone();
                    p["tagLine"] = n["TagLine"].clone();
                }
            }
        }
    }
    let agents = va("agents?isPlayableCharacter=true")?;
    let maps = va("maps")?;
    let tiers = va("competitivetiers")?;
    let tiers = tiers.as_array().and_then(|t| t.last()).map(|t| t["tiers"].clone()).unwrap_or_default();
    Ok(build_match_detail(&s.puuid, &m, &agents, &maps, &tiers))
}

/// Changes one thing in the loadout and saves it to Riot. Returns the new loadout as `loadout()` does.
pub fn equip(change: &str) -> Result<Value, String> {
    let (s, pd) = session()?;
    let change: Value = serde_json::from_str(change).map_err(|e| e.to_string())?;
    let mut lo = player_loadout(&s, &pd)?;
    apply_change(&mut lo, &change)?;
    let v = LOADOUT_V.load(Ordering::Relaxed);
    send(riot(client().put(format!("{pd}/personalization/v{v}/players/{}/playerloadout", s.puuid)), &s).json(&lo))?;
    // A GET straight after the PUT can still return the old loadout, so show what was just saved.
    render_loadout(&s, &pd, lo)
}

/// Logs in again in the background with the Riot session cookies the WebView kept ("stay signed in").
pub fn reauth(cookies: &str) -> Result<Value, String> {
    static C: OnceLock<Client> = OnceLock::new();
    let c = C.get_or_init(|| {
        Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .https_only(true)
            .user_agent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
            .timeout(Duration::from_secs(30))
            .build()
            .expect("http client")
    });
    let res = c.get(AUTH_URL).header("Cookie", cookies).send().map_err(|e| format!("reauth: {e}"))?;
    let loc = res.headers().get("location").and_then(|v| v.to_str().ok()).unwrap_or_default().to_string();
    let frag = loc.split_once('#').map(|x| x.1).ok_or(format!("{EXPIRED}: no saved Riot session"))?;
    let param = |k: &str| frag.split('&').find_map(|kv| kv.strip_prefix(&format!("{k}="))).map(String::from);
    match (param("access_token"), param("id_token")) {
        (Some(a), Some(i)) => login(&a, &i),
        _ => Err(format!("{EXPIRED}: no token in reauth")),
    }
}

/// Forgets the Riot session held in memory.
pub fn logout() -> Result<Value, String> {
    *SESSION.lock().unwrap() = None;
    Ok(json!({}))
}

pub fn loadout() -> Result<Value, String> {
    let (s, pd) = session()?;
    let lo = player_loadout(&s, &pd)?;
    render_loadout(&s, &pd, lo)
}

fn render_loadout(s: &Session, pd: &str, lo: Value) -> Result<Value, String> {
    let cat = catalog(&s, &pd)?;
    let weapons = va("weapons")?;
    let mut weapons: Vec<&Value> = arr(&weapons).iter().collect();
    weapons.sort_by_key(|w| {
        let cat = category(w);
        (CATEGORIES.iter().position(|c| *c == cat).unwrap_or(9), w["shopData"]["cost"].as_u64().unwrap_or(0))
    });
    let guns: Vec<Value> = weapons
        .iter()
        .map(|w| {
            let gun = arr(&lo["Guns"]).iter().find(|g| g["ID"] == w["uuid"]).cloned().unwrap_or_default();
            let skin = arr(&w["skins"]).iter().find(|k| k["uuid"] == gun["SkinID"]).unwrap_or(&Value::Null);
            let chroma = arr(&skin["chromas"]).iter().find(|c| c["uuid"] == gun["ChromaID"]).unwrap_or(&Value::Null);
            let buddy = misc(&cat, &gun["CharmLevelID"]);
            let standard = skin["uuid"] == w["defaultSkinUuid"];
            json!({
                "id": w["uuid"],
                "skinId": skin["uuid"],
                "chromaId": gun["ChromaID"],
                "charm": gun["CharmInstanceID"],
                "weapon": w["displayName"],
                "category": category(w),
                "skin": first([&skin["displayName"], &w["displayName"]]),
                "icon": first([&chroma["fullRender"], &skin["displayIcon"], &skin["chromas"][0]["fullRender"], &w["displayIcon"]]),
                "buddy": buddy["name"],
                "buddyIcon": buddy["icon"],
                // Standard skins have nothing worth a detail page.
                "item": if standard { Value::Null } else {
                    skin["levels"][0]["uuid"].as_str().map(|l| build_item(l, &Value::Null, &cat)).unwrap_or_default()
                },
            })
        })
        .collect();
    // v2 lists "Sprays"[].SprayID; v3 lists "ActiveExpressions"[].AssetID (sprays and flex share it).
    let sprays: Vec<Value> = arr(&lo["Sprays"]).iter().map(|sp| &sp["SprayID"])
        .chain(arr(&lo["ActiveExpressions"]).iter().map(|x| &x["AssetID"]))
        .map(|id| { let mut m = misc(&cat, id); m["uuid"] = id.clone(); m })
        .collect();
    Ok(json!({
        "name": s.name,
        "card": misc(&cat, &lo["Identity"]["PlayerCardID"]),
        "cardId": lo["Identity"]["PlayerCardID"],
        "title": misc(&cat, &lo["Identity"]["PlayerTitleID"])["name"],
        "titleId": lo["Identity"]["PlayerTitleID"],
        "level": lo["Identity"]["AccountLevel"],
        "agent": last_agent(&s, &pd).unwrap_or_default(),
        "sprays": sprays,
        "guns": guns,
    }))
}

/// Mouse sensitivity and crosshair profiles from the account's synced game settings.
pub fn settings() -> Result<Value, String> {
    let (s, _) = session()?;
    let r = send(
        client()
            .get("https://player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/getPreference/Ares.PlayerSettings")
            .bearer_auth(&s.token),
    )
    // The web-login token lacks the scope Riot's preference service wants.
    .map_err(|e| if e.contains("403") { "Riot ไม่อนุญาตให้อ่านการตั้งค่าเมาส์/เป้าเล็งด้วยการล็อกอินผ่านเว็บ (HTTP 403)".to_string() } else { e })?;
    let raw = base64::engine::general_purpose::STANDARD
        .decode(r["data"].as_str().ok_or("ไม่พบข้อมูลการตั้งค่า")?)
        .map_err(|e| format!("ถอดรหัสการตั้งค่าไม่ได้: {e}"))?;
    let mut text = String::new();
    flate2::read::DeflateDecoder::new(raw.as_slice())
        .read_to_string(&mut text)
        .map_err(|e| format!("แตกไฟล์การตั้งค่าไม่ได้: {e}"))?;
    Ok(shape_settings(&serde_json::from_str(&text).map_err(|e| e.to_string())?))
}

pub fn shape_settings(prefs: &Value) -> Value {
    let setting = |list: &str, name: &str| {
        arr(&prefs[list])
            .iter()
            .find(|x| x["settingEnum"].as_str().is_some_and(|e| e.ends_with(&format!("::{name}"))))
            .map(|x| x["value"].clone())
            .unwrap_or(Value::Null)
    };
    let crosshair = setting("stringSettings", "SavedCrosshairProfileData")
        .as_str()
        .and_then(|t| serde_json::from_str::<Value>(t).ok())
        .unwrap_or_default();
    json!({
        "sens": setting("floatSettings", "MouseSensitivity"),
        "ads": setting("floatSettings", "MouseSensitivityADS"),
        "zoom": setting("floatSettings", "MouseSensitivityZoomed"),
        "invert": setting("boolSettings", "InvertMouse"),
        "crosshairs": crosshair["profiles"],
        "currentCrosshair": crosshair["currentProfile"],
    })
}

fn category(w: &Value) -> String {
    w["category"].as_str().and_then(|c| c.rsplit("::").next()).unwrap_or_default().to_string()
}

fn misc(cat: &Catalog, id: &Value) -> Value {
    id.as_str().and_then(|i| cat.misc.get(i)).cloned().unwrap_or_default()
}

/// Skins, tiers, bundles and cosmetics; fetched once per app run, in parallel.
fn catalog(s: &Session, pd: &str) -> Result<Arc<Catalog>, String> {
    if let Some(c) = CATALOG.lock().unwrap().clone() {
        return Ok(c);
    }
    let paths = ["weapons", "contenttiers", "bundles", "buddies", "sprays", "playercards", "playertitles", "flex"];
    let fetched: Vec<Result<Arc<Value>, String>> =
        std::thread::scope(|sc| paths.map(|p| sc.spawn(move || va(p))).map(|h| h.join().unwrap()).into());
    let [weapons, tiers, bundles, buddies, sprays, cards, titles, flex] =
        <[Arc<Value>; 8]>::try_from(fetched.into_iter().collect::<Result<Vec<_>, _>>()?).unwrap();

    let mut cat = Catalog::default();
    for w in arr(&weapons) {
        for skin in arr(&w["skins"]) {
            let mut skin = skin.clone();
            skin["_weapon"] = w["displayName"].clone();
            skin["_category"] = json!(category(w));
            if let Some(l0) = skin["levels"][0]["uuid"].as_str() {
                cat.skins.insert(l0.into(), skin.clone());
            }
            if let Some(u) = skin["uuid"].as_str() {
                cat.skins.insert(u.into(), skin);
            }
        }
    }
    let index = |map: &mut HashMap<String, Value>, list: &Value, f: &dyn Fn(&Value) -> Value| {
        for x in arr(list) {
            if let Some(u) = x["uuid"].as_str() {
                map.insert(u.into(), f(x));
            }
        }
    };
    index(&mut cat.tiers, &tiers, &|t| t.clone());
    index(&mut cat.bundles, &bundles, &|b| b.clone());
    index(&mut cat.misc, &sprays, &|x| json!({ "name": x["displayName"], "icon": first([&x["fullTransparentIcon"], &x["displayIcon"]]), "kind": "spray" }));
    index(&mut cat.misc, &cards, &|x| json!({ "name": x["displayName"], "icon": x["smallArt"], "wide": x["wideArt"], "large": x["largeArt"], "kind": "card" }));
    index(&mut cat.misc, &titles, &|x| json!({ "name": first([&x["titleText"], &x["displayName"]]), "kind": "title" }));
    index(&mut cat.misc, &flex, &|x| json!({ "name": x["displayName"], "icon": x["displayIcon"], "kind": "flex" }));
    for b in arr(&buddies) {
        // Loadouts and bundles name the buddy's level, not the buddy.
        for l in arr(&b["levels"]) {
            if let Some(u) = l["uuid"].as_str() {
                cat.misc.insert(u.into(), json!({ "name": b["displayName"], "icon": first([&l["displayIcon"], &b["displayIcon"]]), "kind": "buddy", "parent": b["uuid"] }));
            }
        }
    }
    // Riot removed this endpoint in 2025 (404 now); when it fails, build_item uses the standard RP rates instead.
    let offers = send(riot(client().get(format!("{pd}/store/v1/offers/")), s)).unwrap_or(Value::Null);
    for o in arr(&offers["Offers"]) {
        for r in arr(&o["Rewards"]) {
            if let Some(id) = r["ItemID"].as_str() {
                cat.prices.insert(id.into(), o["Cost"].clone());
            }
        }
    }
    let cat = Arc::new(cat);
    *CATALOG.lock().unwrap() = Some(cat.clone());
    Ok(cat)
}

// ─────────────────────── shaping (pure, tested) ───────────────────────

/// `ents`: entitlements of skin levels, chromas, buddies, sprays, cards, titles, flex (in that order).
pub fn build_inventory(lo: &Value, weapons: &Value, cat: &Catalog, ents: [&[Value]; 7]) -> Value {
    let ids = |v: &[Value]| v.iter().filter_map(|e| e["ItemID"].as_str().map(str::to_lowercase)).collect::<HashSet<String>>();
    let owns = |set: &HashSet<String>, v: &Value| v.as_str().is_some_and(|u| set.contains(&u.to_lowercase()));
    let (levels, chromas) = (ids(ents[0]), ids(ents[1]));
    let guns: Vec<Value> = arr(weapons)
        .iter()
        .map(|w| {
            let skins: Vec<Value> = arr(&w["skins"])
                .iter()
                .filter(|k| !k["displayName"].as_str().unwrap_or_default().contains("Random"))
                .filter(|k| k["uuid"] == w["defaultSkinUuid"] || arr(&k["levels"]).iter().any(|l| owns(&levels, &l["uuid"])))
                .map(|k| {
                    let ls = arr(&k["levels"]);
                    // Equip the highest level the account owns; standard skins have just one.
                    let level = ls.iter().rev().find(|l| owns(&levels, &l["uuid"])).or(ls.first()).map(|l| l["uuid"].clone());
                    let ch: Vec<Value> = arr(&k["chromas"])
                        .iter()
                        .enumerate()
                        .filter(|(i, c)| *i == 0 || owns(&chromas, &c["uuid"]))
                        .map(|(_, c)| json!({ "uuid": c["uuid"], "name": c["displayName"], "icon": first([&c["fullRender"], &c["displayIcon"]]), "swatch": c["swatch"] }))
                        .collect();
                    json!({ "uuid": k["uuid"], "name": k["displayName"], "icon": first([&k["chromas"][0]["fullRender"], &k["displayIcon"]]), "level": level, "chromas": ch })
                })
                .collect();
            json!({ "id": w["uuid"], "skins": skins })
        })
        .collect();
    let buddies: Vec<Value> = ents[2]
        .iter()
        .map(|e| {
            let m = misc(cat, &e["ItemID"]);
            json!({ "instance": e["InstanceID"], "level": e["ItemID"], "buddy": m["parent"], "name": m["name"], "icon": m["icon"] })
        })
        .filter(|b| !b["name"].is_null())
        .collect();
    // Owned ones, plus whatever is equipped now (and the free default card), so the current choice is always listed.
    let pick = |ents: &[Value], also: &[&Value]| -> Vec<Value> {
        let mut seen = HashSet::new();
        ents.iter()
            .map(|e| &e["ItemID"])
            .chain(also.iter().copied())
            .filter_map(|id| id.as_str().map(str::to_lowercase))
            .filter(|id| seen.insert(id.clone()))
            .filter_map(|id| cat.misc.get(&id).map(|m| { let mut m = m.clone(); m["uuid"] = json!(id); m }))
            .collect()
    };
    let equipped: Vec<&Value> = arr(&lo["ActiveExpressions"]).iter().map(|x| &x["AssetID"]).chain(arr(&lo["Sprays"]).iter().map(|x| &x["SprayID"])).collect();
    json!({
        "cards": pick(ents[4], &[&lo["Identity"]["PlayerCardID"], &json!(DEFAULT_CARD)]),
        "titles": pick(ents[5], &[&lo["Identity"]["PlayerTitleID"]]),
        "sprays": pick(ents[3], &equipped).into_iter().filter(|m| m["kind"] == "spray").collect::<Vec<_>>(),
        "flex": pick(ents[6], &equipped).into_iter().filter(|m| m["kind"] == "flex").collect::<Vec<_>>(),
        "buddies": buddies,
        "guns": guns,
    })
}

/// Applies one edit to a raw Riot loadout. Kinds: card, title, expression (slot + id + type), skin, charm.
pub fn apply_change(lo: &mut Value, c: &Value) -> Result<(), String> {
    let str_of = |k: &str| c[k].as_str().map(String::from).ok_or(format!("missing {k}"));
    let gun = |lo: &mut Value| -> Result<usize, String> {
        let id = str_of("gun")?.to_lowercase();
        arr(&lo["Guns"]).iter().position(|g| g["ID"].as_str().is_some_and(|x| x.to_lowercase() == id)).ok_or("gun not in loadout".into())
    };
    match c["kind"].as_str().unwrap_or_default() {
        "card" => lo["Identity"]["PlayerCardID"] = json!(str_of("id")?),
        "title" => lo["Identity"]["PlayerTitleID"] = json!(str_of("id")?),
        "expression" => {
            let slot = c["slot"].as_u64().ok_or("missing slot")? as usize;
            if lo["ActiveExpressions"].is_array() {
                let list = lo["ActiveExpressions"].as_array_mut().unwrap();
                let entry = json!({ "AssetID": str_of("id")?, "TypeID": str_of("type")? });
                if slot < list.len() { list[slot] = entry } else { list.push(entry) }
            } else {
                let sp = lo["Sprays"].get_mut(slot).ok_or("no such spray slot")?;
                sp["SprayID"] = json!(str_of("id")?);
            }
        }
        "skin" => {
            let i = gun(lo)?;
            let g = &mut lo["Guns"][i];
            g["SkinID"] = json!(str_of("skin")?);
            g["SkinLevelID"] = json!(str_of("level")?);
            g["ChromaID"] = json!(str_of("chroma")?);
        }
        "charm" => {
            let i = gun(lo)?;
            let inst = c["instance"].as_str().map(str::to_lowercase);
            for (j, g) in lo["Guns"].as_array_mut().into_iter().flatten().enumerate() {
                let holds = g["CharmInstanceID"].as_str().map(str::to_lowercase) == inst && inst.is_some();
                // A buddy copy hangs on one gun only: take it off wherever it is now. The target gun loses its old one.
                if j == i || holds {
                    if let Some(o) = g.as_object_mut() {
                        for k in ["CharmInstanceID", "CharmID", "CharmLevelID"] {
                            o.remove(k);
                        }
                    }
                }
            }
            if let Some(inst) = c["instance"].as_str() {
                let g = &mut lo["Guns"][i];
                g["CharmInstanceID"] = json!(inst);
                g["CharmID"] = json!(str_of("buddy")?);
                g["CharmLevelID"] = json!(str_of("level")?);
            }
        }
        k => return Err(format!("unknown change {k}")),
    }
    Ok(())
}

/// `details`: match-details answers (empty ones are skipped); `comp`: competitiveupdates.
pub fn build_matches(me: &str, details: &[Value], comp: &Value, agents: &Value, maps: &Value) -> Value {
    let updates: HashMap<&str, &Value> = arr(&comp["Matches"]).iter().filter_map(|m| Some((m["MatchID"].as_str()?, m))).collect();
    let by_uuid = |list: &Value, id: &Value| {
        let id = id.as_str().unwrap_or_default().to_lowercase();
        arr(list).iter().find(|x| x["uuid"].as_str().is_some_and(|u| u.to_lowercase() == id)).cloned().unwrap_or_default()
    };
    let matches: Vec<Value> = details
        .iter()
        .filter_map(|m| {
            let info = &m["matchInfo"];
            let id = info["matchId"].as_str()?;
            let p = arr(&m["players"]).iter().find(|p| p["subject"] == me)?;
            let teams = arr(&m["teams"]);
            let mine = teams.iter().find(|t| t["teamId"] == p["teamId"]).cloned().unwrap_or_default();
            // Deathmatch has no other team: no score then.
            let other = teams.iter().find(|t| t["teamId"] != p["teamId"]);
            let agent = by_uuid(agents, &p["characterId"]);
            let map = arr(maps).iter().find(|x| x["mapUrl"] == info["mapId"]).cloned().unwrap_or_default();
            let st = &p["stats"];
            Some(json!({
                "id": id,
                "queue": info["queueID"],
                "map": map["displayName"],
                "mapIcon": first([&map["listViewIcon"], &map["splash"]]),
                "agent": agent["displayName"],
                "agentIcon": agent["displayIcon"],
                "won": mine["won"].as_bool().unwrap_or(false),
                "us": other.and(mine.get("roundsWon").cloned()),
                "them": other.map(|t| t["roundsWon"].clone()),
                "kills": st["kills"], "deaths": st["deaths"], "assists": st["assists"],
                "start": info["gameStartMillis"],
                "rrDelta": updates.get(id).map(|u| u["RankedRatingEarned"].clone()),
            }))
        })
        .collect();
    // Oldest first, ranked games only; tier*100+RR so a rank-up keeps the line going up.
    let rr: Vec<Value> = arr(&comp["Matches"])
        .iter()
        .rev()
        .filter_map(|u| {
            let tier = u["TierAfterUpdate"].as_u64().filter(|t| *t > 2)?;
            Some(json!(tier * 100 + u["RankedRatingAfterUpdate"].as_u64().unwrap_or(0)))
        })
        .collect();
    json!({ "matches": matches, "rr": rr })
}

pub fn build_match_detail(me: &str, m: &Value, agents: &Value, maps: &Value, tiers: &Value) -> Value {
    let info = &m["matchInfo"];
    let by = |list: &Value, key: &str, id: &Value| {
        let id = id.as_str().unwrap_or_default().to_lowercase();
        arr(list).iter().find(|x| x[key].as_str().is_some_and(|u| u.to_lowercase() == id)).cloned().unwrap_or_default()
    };
    let map = arr(maps).iter().find(|x| x["mapUrl"] == info["mapId"]).cloned().unwrap_or_default();
    let rounds = arr(&m["roundResults"]);
    let played = rounds.len().max(1) as f64;
    // Headshots and damage only exist per round.
    let mut shots: HashMap<&str, [u64; 3]> = HashMap::new();
    for r in rounds {
        for ps in arr(&r["playerStats"]) {
            let Some(who) = ps["subject"].as_str() else { continue };
            let e = shots.entry(who).or_default();
            for d in arr(&ps["damage"]) {
                e[0] += d["headshots"].as_u64().unwrap_or(0);
                e[1] += d["headshots"].as_u64().unwrap_or(0) + d["bodyshots"].as_u64().unwrap_or(0) + d["legshots"].as_u64().unwrap_or(0);
                e[2] += d["damage"].as_u64().unwrap_or(0);
            }
        }
    }
    let mine = arr(&m["players"]).iter().find(|p| p["subject"] == me).map(|p| p["teamId"].clone()).unwrap_or_default();
    let mut team_ids: Vec<Value> = Vec::new();
    for p in arr(&m["players"]) {
        if !team_ids.contains(&p["teamId"]) {
            team_ids.push(p["teamId"].clone());
        }
    }
    // Your team first.
    team_ids.sort_by_key(|t| *t != mine);
    let teams: Vec<Value> = team_ids
        .iter()
        .map(|tid| {
            let t = arr(&m["teams"]).iter().find(|t| &t["teamId"] == tid).cloned().unwrap_or_default();
            let mut players: Vec<Value> = arr(&m["players"])
                .iter()
                .filter(|p| &p["teamId"] == tid)
                .map(|p| {
                    let st = &p["stats"];
                    let who = p["subject"].as_str().unwrap_or_default();
                    let [hs, hits, dmg] = shots.get(who).copied().unwrap_or_default();
                    let agent = by(agents, "uuid", &p["characterId"]);
                    let rank = arr(tiers).iter().find(|x| x["tier"] == p["competitiveTier"]).cloned().unwrap_or_default();
                    json!({
                        "name": p["gameName"], "tag": p["tagLine"], "me": who == me,
                        "agent": agent["displayName"], "agentIcon": agent["displayIcon"],
                        "rank": rank["tierName"], "rankIcon": rank["smallIcon"],
                        "kills": st["kills"], "deaths": st["deaths"], "assists": st["assists"],
                        "acs": (st["score"].as_f64().unwrap_or(0.0) / played).round(),
                        "adr": (dmg as f64 / played).round(),
                        "hs": if hits > 0 { json!((hs as f64 * 100.0 / hits as f64).round()) } else { Value::Null },
                    })
                })
                .collect();
            players.sort_by(|a, b| b["acs"].as_f64().partial_cmp(&a["acs"].as_f64()).unwrap_or(std::cmp::Ordering::Equal));
            json!({ "id": tid, "won": t["won"].as_bool().unwrap_or(false), "rounds": t["roundsWon"], "mine": *tid == mine, "players": players })
        })
        .collect();
    json!({
        "map": map["displayName"], "splash": first([&map["splash"], &map["listViewIcon"]]),
        "queue": info["queueID"], "start": info["gameStartMillis"], "lengthMs": info["gameLengthMillis"],
        "teams": teams,
        "rounds": rounds.iter().map(|r| json!({ "mine": r["winningTeam"] == mine, "how": r["roundResult"] })).collect::<Vec<_>>(),
    })
}

pub fn build_store(front: &Value, cat: &Catalog) -> Value {
    let p = &front["SkinsPanelLayout"];
    let daily: Vec<Value> = arr(&p["SingleItemStoreOffers"])
        .iter()
        .map(|o| {
            let id = o["Rewards"][0]["ItemID"].as_str().or(o["OfferID"].as_str()).unwrap_or_default();
            build_item(id, &o["Cost"][VP], cat)
        })
        .collect();
    let bonus = &front["BonusStore"];
    let night: Vec<Value> = arr(&bonus["BonusStoreOffers"])
        .iter()
        .map(|b| {
            let id = b["Offer"]["Rewards"][0]["ItemID"].as_str().unwrap_or_default();
            let mut item = build_item(id, &b["Offer"]["Cost"][VP], cat);
            item["nightVp"] = b["DiscountCosts"][VP].clone();
            item["discount"] = b["DiscountPercent"].clone();
            item["offerId"] = b["BonusOfferID"].clone();
            item
        })
        .collect();
    let fb = &front["FeaturedBundle"];
    let bundles: Vec<Value> = if fb["Bundles"].is_array() { arr(&fb["Bundles"]).to_vec() } else { vec![fb["Bundle"].clone()] }
        .iter()
        .filter(|b| b.is_object())
        .map(|b| build_bundle(b, cat))
        .collect();
    json!({
        "daily": daily,
        "dailySecs": p["SingleItemOffersRemainingDurationInSeconds"],
        "night": night,
        "nightSecs": bonus["BonusStoreRemainingDurationInSeconds"],
        "bundles": bundles,
    })
}

fn build_bundle(b: &Value, cat: &Catalog) -> Value {
    let info = b["DataAssetID"].as_str().and_then(|u| cat.bundles.get(u)).unwrap_or(&Value::Null);
    let items: Vec<Value> = arr(&b["Items"])
        .iter()
        .map(|it| {
            let id = it["Item"]["ItemID"].as_str().unwrap_or_default();
            let mut item = if it["Item"]["ItemTypeID"] == SKIN_TYPE {
                build_item(id, &it["BasePrice"], cat)
            } else {
                let m = cat.misc.get(id).cloned().unwrap_or_default();
                json!({ "uuid": id, "name": m["name"], "icon": first([&m["icon"], &m["wide"]]), "kind": m["kind"],
                        "vp": it["BasePrice"], "levels": [], "chromas": [] })
            };
            item["nightVp"] = it["DiscountedPrice"].clone();
            item
        })
        .collect();
    json!({
        "name": first([&info["displayName"], &json!("Bundle")]),
        "icon": first([&info["displayIcon"], &info["displayIcon2"], &info["verticalPromoImage"]]),
        "vp": b["TotalDiscountedCost"][VP],
        "baseVp": b["TotalBaseCost"][VP],
        "secs": b["DurationRemainingInSeconds"],
        "items": items,
    })
}

fn build_item(id: &str, vp: &Value, cat: &Catalog) -> Value {
    let Some(skin) = cat.skins.get(id) else {
        return json!({ "uuid": id, "name": "ไม่รู้จักไอเท็ม", "vp": vp, "levels": [], "chromas": [] });
    };
    // Without Riot's price list, use the standard rates: 10 RP per level, 15 RP per chroma. The first of each is free.
    let estimated = cat.prices.is_empty();
    let rp = |i: usize, v: &Value, standard: u64| match v.as_str().and_then(|u| cat.prices.get(u)) {
        _ if i == 0 => Value::Null,
        Some(c) => c[RP].clone(),
        None if estimated => json!(standard),
        None => Value::Null,
    };
    let tier = skin["contentTierUuid"].as_str().and_then(|t| cat.tiers.get(t)).unwrap_or(&Value::Null);
    let levels: Vec<Value> = arr(&skin["levels"])
        .iter()
        .enumerate()
        .map(|(i, l)| {
            json!({
                "name": l["displayName"],
                "kind": l["levelItem"].as_str().and_then(|k| k.rsplit("::").next()),
                "video": l["streamedVideo"],
                "rp": rp(i, &l["uuid"], 10),
            })
        })
        .collect();
    let chromas: Vec<Value> = arr(&skin["chromas"])
        .iter()
        .enumerate()
        .map(|(i, c)| {
            json!({
                "name": c["displayName"],
                "icon": first([&c["fullRender"], &c["displayIcon"]]),
                "swatch": c["swatch"],
                "video": c["streamedVideo"],
                "rp": rp(i, &c["uuid"], 15),
            })
        })
        .collect();
    json!({
        "uuid": skin["uuid"],
        "name": skin["displayName"],
        "icon": first([&skin["chromas"][0]["fullRender"], &skin["displayIcon"], &skin["levels"][0]["displayIcon"]]),
        "weapon": skin["_weapon"],
        "category": skin["_category"],
        "tier": tier["devName"],
        "tierIcon": tier["displayIcon"],
        // valorant-api gives RRGGBBAA; the app wants #RRGGBB.
        "tierColor": tier["highlightColor"].as_str().and_then(|h| h.get(..6)).map(|h| format!("#{h}")),
        "vp": vp,
        "levels": levels,
        "chromas": chromas,
        "rpEstimated": estimated,
        "kind": "skin",
    })
}

// ───────────────────────────── JNI ─────────────────────────────

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

fn ret(env: &mut JNIEnv, f: impl FnOnce() -> Result<Value, String> + std::panic::UnwindSafe) -> jstring {
    let v = match std::panic::catch_unwind(f) {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => json!({ "error": e }),
        Err(_) => json!({ "error": "core panicked" }),
    };
    env.new_string(v.to_string()).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_valostax_Core_login<'l>(
    mut env: JNIEnv<'l>,
    _: JObject<'l>,
    access: JString<'l>,
    id_token: JString<'l>,
) -> jstring {
    let (a, i) = (jstr(&mut env, &access), jstr(&mut env, &id_token));
    ret(&mut env, move || login(&a, &i))
}

macro_rules! jni_call {
    ($($name:ident => $f:path),* $(,)?) => {$(
        #[unsafe(no_mangle)]
        pub extern "system" fn $name<'l>(mut env: JNIEnv<'l>, _: JObject<'l>) -> jstring {
            ret(&mut env, $f)
        }
    )*};
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_valostax_Core_equip<'l>(mut env: JNIEnv<'l>, _: JObject<'l>, change: JString<'l>) -> jstring {
    let c = jstr(&mut env, &change);
    ret(&mut env, move || equip(&c))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_valostax_Core_matchDetail<'l>(mut env: JNIEnv<'l>, _: JObject<'l>, id: JString<'l>) -> jstring {
    let id = jstr(&mut env, &id);
    ret(&mut env, move || match_detail(&id))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_valostax_Core_reauth<'l>(mut env: JNIEnv<'l>, _: JObject<'l>, cookies: JString<'l>) -> jstring {
    let c = jstr(&mut env, &cookies);
    ret(&mut env, move || reauth(&c))
}

jni_call! {
    Java_app_valostax_Core_logout => logout,
    Java_app_valostax_Core_matches => matches,
    Java_app_valostax_Core_inventory => inventory,
    Java_app_valostax_Core_store => store,
    Java_app_valostax_Core_owned => owned,
    Java_app_valostax_Core_allSkins => all_skins,
    Java_app_valostax_Core_profile => profile,
    Java_app_valostax_Core_loadout => loadout,
    Java_app_valostax_Core_settings => settings,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cat_with_skin() -> Catalog {
        let mut cat = Catalog::default();
        let skin = json!({
            "uuid": "skin", "displayName": "Prime Vandal", "contentTierUuid": "tier", "_weapon": "Vandal", "_category": "Rifle",
            "levels": [
                { "uuid": "lv1", "displayName": "Prime Vandal", "levelItem": null, "streamedVideo": null },
                { "uuid": "lv2", "displayName": "Prime Vandal Level 2", "levelItem": "EEquippableSkinLevelItem::VFX", "streamedVideo": "v2.mp4" }
            ],
            "chromas": [
                { "uuid": "c1", "displayName": "Base", "fullRender": "full.png", "swatch": null, "streamedVideo": null },
                { "uuid": "c2", "displayName": "Blue", "fullRender": "blue.png", "swatch": "s.png", "streamedVideo": "c2.mp4" }
            ]
        });
        cat.skins.insert("lv1".into(), skin);
        cat.tiers.insert("tier".into(), json!({ "devName": "Premium", "highlightColor": "d1548dff" }));
        cat
    }

    #[test]
    fn shapes_daily_and_night_market() {
        let mut cat = cat_with_skin();
        cat.prices.insert("lv2".into(), json!({ RP: 10 }));
        cat.prices.insert("c2".into(), json!({ RP: 15 }));
        let front = json!({
            "SkinsPanelLayout": {
                "SingleItemStoreOffers": [{ "OfferID": "lv1", "Cost": { VP: 1775 }, "Rewards": [{ "ItemID": "lv1" }] }],
                "SingleItemOffersRemainingDurationInSeconds": 3600
            },
            "BonusStore": {
                "BonusStoreOffers": [{ "BonusOfferID": "b1", "Offer": { "Cost": { VP: 1775 }, "Rewards": [{ "ItemID": "lv1" }] },
                                      "DiscountPercent": 30, "DiscountCosts": { VP: 1242 } }],
                "BonusStoreRemainingDurationInSeconds": 99
            }
        });
        let out = build_store(&front, &cat);
        let d = &out["daily"][0];
        assert_eq!(d["name"], "Prime Vandal");
        assert_eq!(d["weapon"], "Vandal");
        assert_eq!(d["vp"], 1775);
        assert_eq!(d["icon"], "full.png");
        assert_eq!(d["tierColor"], "#d1548d");
        assert_eq!(d["levels"][0]["rp"], Value::Null);
        assert_eq!(d["levels"][1]["rp"], 10);
        assert_eq!(d["levels"][1]["kind"], "VFX");
        assert_eq!(d["chromas"][1]["rp"], 15);
        assert_eq!(out["dailySecs"], 3600);
        assert_eq!(out["night"][0]["nightVp"], 1242);
        assert_eq!(out["night"][0]["discount"], 30);
        assert_eq!(out["night"][0]["offerId"], "b1");
        assert_eq!(out["nightSecs"], 99);
        assert_eq!(out["bundles"], json!([]));
        // Night market closed: no BonusStore at all.
        let closed = build_store(&json!({ "SkinsPanelLayout": {} }), &cat);
        assert_eq!(closed["night"], json!([]));
        assert_eq!(closed["nightSecs"], Value::Null);
    }

    #[test]
    fn shapes_bundles_with_skins_and_cosmetics() {
        let mut cat = cat_with_skin();
        cat.bundles.insert("bd".into(), json!({ "displayName": "Prime", "displayIcon": "banner.png" }));
        cat.misc.insert("spray".into(), json!({ "name": "Prime Spray", "icon": "spray.png", "kind": "spray" }));
        let front = json!({ "FeaturedBundle": { "Bundles": [{
            "DataAssetID": "bd", "DurationRemainingInSeconds": 500,
            "TotalBaseCost": { VP: 9000 }, "TotalDiscountedCost": { VP: 7100 },
            "Items": [
                { "Item": { "ItemTypeID": SKIN_TYPE, "ItemID": "lv1" }, "BasePrice": 1775, "DiscountedPrice": 1400 },
                { "Item": { "ItemTypeID": "other", "ItemID": "spray" }, "BasePrice": 325, "DiscountedPrice": 325 }
            ]
        }]}});
        let b = &build_store(&front, &cat)["bundles"][0];
        assert_eq!(b["name"], "Prime");
        assert_eq!(b["icon"], "banner.png");
        assert_eq!(b["vp"], 7100);
        assert_eq!(b["baseVp"], 9000);
        assert_eq!(b["secs"], 500);
        assert_eq!(b["items"][0]["name"], "Prime Vandal");
        assert_eq!(b["items"][0]["nightVp"], 1400);
        assert_eq!(b["items"][1]["name"], "Prime Spray");
        assert_eq!(b["items"][1]["kind"], "spray");
    }

    #[test]
    fn standard_rp_when_price_list_is_gone() {
        let mut cat = Catalog::default();
        cat.skins.insert("lv1".into(), json!({
            "uuid": "skin", "displayName": "X",
            "levels": [{ "uuid": "lv1" }, { "uuid": "lv2" }, { "uuid": "lv3" }],
            "chromas": [{ "uuid": "c1" }, { "uuid": "c2" }]
        }));
        let out = build_store(&json!({ "SkinsPanelLayout": { "SingleItemStoreOffers": [{ "OfferID": "lv1", "Cost": {} }] } }), &cat);
        let d = &out["daily"][0];
        assert_eq!(d["rpEstimated"], true);
        assert_eq!(d["levels"][0]["rp"], Value::Null);
        assert_eq!(d["levels"][1]["rp"], 10);
        assert_eq!(d["levels"][2]["rp"], 10);
        assert_eq!(d["chromas"][0]["rp"], Value::Null);
        assert_eq!(d["chromas"][1]["rp"], 15);
    }

    #[test]
    fn reads_mouse_and_crosshair_settings() {
        let prefs = json!({
            "floatSettings": [
                { "settingEnum": "EAresFloatSettingName::MouseSensitivity", "value": 0.35 },
                { "settingEnum": "EAresFloatSettingName::MouseSensitivityADS", "value": 1.0 }
            ],
            "stringSettings": [{ "settingEnum": "EAresStringSettingName::SavedCrosshairProfileData",
                "value": "{\"currentProfile\":1,\"profiles\":[{\"profileName\":\"A\"},{\"profileName\":\"B\"}]}" }]
        });
        let s = shape_settings(&prefs);
        assert_eq!(s["sens"], 0.35);
        assert_eq!(s["ads"], 1.0);
        assert_eq!(s["zoom"], Value::Null);
        assert_eq!(s["currentCrosshair"], 1);
        assert_eq!(s["crosshairs"][1]["profileName"], "B");
    }

    #[test]
    fn unknown_item_does_not_crash() {
        let out = build_store(&json!({ "SkinsPanelLayout": { "SingleItemStoreOffers": [{ "OfferID": "x", "Cost": {} }] } }), &Catalog::default());
        assert_eq!(out["daily"][0]["uuid"], "x");
    }

    #[test]
    fn edits_loadout_and_moves_a_buddy() {
        let mut lo = json!({
            "Identity": { "PlayerCardID": "c0", "PlayerTitleID": "t0" },
            "ActiveExpressions": [{ "AssetID": "s0", "TypeID": SPRAY_TYPE }],
            "Guns": [
                { "ID": "vandal", "SkinID": "a", "SkinLevelID": "a1", "ChromaID": "a2", "CharmInstanceID": "b1", "CharmID": "bud", "CharmLevelID": "bl" },
                { "ID": "phantom", "SkinID": "p", "SkinLevelID": "p1", "ChromaID": "p2" }
            ]
        });
        apply_change(&mut lo, &json!({ "kind": "card", "id": "c1" })).unwrap();
        apply_change(&mut lo, &json!({ "kind": "expression", "slot": 0, "id": "f1", "type": FLEX_TYPE })).unwrap();
        apply_change(&mut lo, &json!({ "kind": "skin", "gun": "PHANTOM", "skin": "x", "level": "x4", "chroma": "x2" })).unwrap();
        apply_change(&mut lo, &json!({ "kind": "charm", "gun": "phantom", "instance": "B1", "buddy": "bud", "level": "bl" })).unwrap();
        assert_eq!(lo["Identity"]["PlayerCardID"], "c1");
        assert_eq!(lo["ActiveExpressions"][0]["AssetID"], "f1");
        assert_eq!(lo["Guns"][1]["SkinLevelID"], "x4");
        assert_eq!(lo["Guns"][1]["CharmInstanceID"], "B1");
        assert!(lo["Guns"][0].get("CharmInstanceID").is_none(), "buddy left the vandal");
        apply_change(&mut lo, &json!({ "kind": "charm", "gun": "phantom" })).unwrap();
        assert!(lo["Guns"][1].get("CharmID").is_none());
        assert!(apply_change(&mut lo, &json!({ "kind": "skin", "gun": "odin", "skin": "x", "level": "x", "chroma": "x" })).is_err());
    }

    #[test]
    fn inventory_lists_owned_skins_and_the_equipped_card() {
        let mut cat = Catalog::default();
        cat.misc.insert("c0".into(), json!({ "name": "Equipped", "kind": "card" }));
        cat.misc.insert(DEFAULT_CARD.into(), json!({ "name": "VALORANT", "kind": "card" }));
        cat.misc.insert("bl".into(), json!({ "name": "Buddy", "kind": "buddy", "parent": "bud" }));
        let weapons = json!([{ "uuid": "vandal", "defaultSkinUuid": "std", "skins": [
            { "uuid": "std", "displayName": "Standard Vandal", "levels": [{ "uuid": "std1" }], "chromas": [{ "uuid": "stdc" }] },
            { "uuid": "prime", "displayName": "Prime Vandal", "levels": [{ "uuid": "pr1" }, { "uuid": "pr2" }], "chromas": [{ "uuid": "pc1" }, { "uuid": "pc2" }, { "uuid": "pc3" }] },
            { "uuid": "rgx", "displayName": "RGX Vandal", "levels": [{ "uuid": "rg1" }], "chromas": [] }
        ]}]);
        let lo = json!({ "Identity": { "PlayerCardID": "c0" } });
        let e = |ids: &[&str]| ids.iter().map(|i| json!({ "ItemID": i, "InstanceID": format!("i-{i}") })).collect::<Vec<_>>();
        let inv = build_inventory(&lo, &weapons, &cat, [&e(&["PR1", "pr2"]), &e(&["pc3"]), &e(&["bl"]), &[], &[], &[], &[]]);
        let skins = &inv["guns"][0]["skins"];
        assert_eq!(skins.as_array().unwrap().len(), 2, "standard + prime, not rgx");
        assert_eq!(skins[1]["level"], "pr2");
        assert_eq!(skins[1]["chromas"].as_array().unwrap().len(), 2, "base + owned pc3");
        assert_eq!(inv["cards"].as_array().unwrap().len(), 2);
        assert_eq!(inv["buddies"][0]["instance"], "i-bl");
    }

    #[test]
    fn shapes_matches_with_score_and_rr() {
        let agents = json!([{ "uuid": "AG", "displayName": "Jett", "displayIcon": "j.png" }]);
        let maps = json!([{ "mapUrl": "/Game/Maps/Ascent/Ascent", "displayName": "Ascent", "listViewIcon": "a.png" }]);
        let m = |id: &str, red_won: bool| json!({
            "matchInfo": { "matchId": id, "mapId": "/Game/Maps/Ascent/Ascent", "queueID": "competitive", "gameStartMillis": 1 },
            "players": [{ "subject": "me", "teamId": "Red", "characterId": "ag", "stats": { "kills": 20, "deaths": 10, "assists": 5 } }],
            "teams": [{ "teamId": "Red", "won": red_won, "roundsWon": 13 }, { "teamId": "Blue", "won": !red_won, "roundsWon": 7 }]
        });
        let comp = json!({ "Matches": [
            { "MatchID": "m1", "TierAfterUpdate": 13, "RankedRatingAfterUpdate": 5, "RankedRatingEarned": 18 },
            { "MatchID": "old", "TierAfterUpdate": 12, "RankedRatingAfterUpdate": 87, "RankedRatingEarned": -15 },
            { "MatchID": "placement", "TierAfterUpdate": 0, "RankedRatingAfterUpdate": 0 }
        ]});
        let out = build_matches("me", &[m("m1", true), Value::Null, m("m2", false)], &comp, &agents, &maps);
        let ms = out["matches"].as_array().unwrap();
        assert_eq!(ms.len(), 2, "the failed fetch is skipped");
        assert_eq!(ms[0]["agent"], "Jett");
        assert_eq!(ms[0]["map"], "Ascent");
        assert_eq!((ms[0]["us"].clone(), ms[0]["them"].clone()), (json!(13), json!(7)));
        assert_eq!(ms[0]["rrDelta"], 18);
        assert_eq!(ms[1]["won"], false);
        assert!(ms[1]["rrDelta"].is_null());
        assert_eq!(out["rr"], json!([1287, 1305]), "oldest first, unranked dropped");
    }

    #[test]
    fn scoreboard_puts_my_team_first_with_acs_and_headshots() {
        let agents = json!([{ "uuid": "ag", "displayName": "Jett" }]);
        let tiers = json!([{ "tier": 13, "tierName": "GOLD 2", "smallIcon": "g.png" }]);
        let p = |id: &str, team: &str, score: u64| json!({ "subject": id, "teamId": team, "gameName": id, "tagLine": "TH", "characterId": "AG",
            "competitiveTier": 13, "stats": { "score": score, "kills": 1, "deaths": 2, "assists": 3 } });
        let m = json!({
            "matchInfo": { "matchId": "m", "mapId": "x", "queueID": "competitive" },
            "players": [p("foe", "Blue", 4000), p("me", "Red", 2000), p("mate", "Red", 6000)],
            "teams": [{ "teamId": "Red", "won": true, "roundsWon": 2 }, { "teamId": "Blue", "won": false, "roundsWon": 0 }],
            "roundResults": [
                { "winningTeam": "Red", "roundResult": "Eliminated", "playerStats": [{ "subject": "me", "damage": [{ "headshots": 1, "bodyshots": 3, "legshots": 0, "damage": 150 }] }] },
                { "winningTeam": "Red", "roundResult": "Bomb defused", "playerStats": [] }
            ]
        });
        let d = build_match_detail("me", &m, &agents, &json!([]), &tiers);
        let red = &d["teams"][0];
        assert_eq!(red["mine"], true);
        assert_eq!(red["players"][0]["name"], "mate", "sorted by ACS");
        assert_eq!(red["players"][1]["acs"], 1000.0);
        assert_eq!(red["players"][1]["hs"], 25.0);
        assert_eq!(red["players"][1]["adr"], 75.0);
        assert_eq!(red["players"][1]["rank"], "GOLD 2");
        assert_eq!(d["teams"][1]["rounds"], 0);
        assert_eq!(d["rounds"], json!([{ "mine": true, "how": "Eliminated" }, { "mine": true, "how": "Bomb defused" }]));
    }
}
