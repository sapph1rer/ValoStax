package app.valostax

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset

/** The Rust core. Every call blocks on the network: call it off the main thread. Results are JSON. */
object Core {
    init {
        System.loadLibrary("valostax")
    }

    external fun login(accessToken: String, idToken: String): String
    external fun store(): String
    external fun owned(): String
    external fun allSkins(): String
    external fun profile(): String
    external fun loadout(): String
    external fun settings(): String
    external fun inventory(): String
    /** Changes one thing in the loadout (see apply_change in the core) and returns the new loadout. */
    external fun equip(change: String): String
    /** Logs in again from the WebView's saved Riot cookies, for background checks. */
    external fun logout(): String
    external fun matches(): String
    external fun matchDetail(id: String): String
    external fun reauth(cookies: String): String
}

const val SPRAY_TYPE = "d5f120f8-ff8c-4aac-92ea-f2b5acbe9475"
const val FLEX_TYPE = "03a572de-4234-31ed-d344-ababa488f981"

class CoreError(message: String) : Exception(message) {
    /** The Riot token is gone or stale: the WebView login renews it (silently when "stay signed in" was ticked). */
    val expired get() = message.orEmpty().startsWith("EXPIRED")
}

fun parse(json: String): JSONObject = JSONObject(json).also { o ->
    o.optString("error").takeIf { it.isNotEmpty() }?.let { throw CoreError(it) }
}

// ───────────────────────────── models ─────────────────────────────

data class Level(val name: String, val kind: String?, val video: String?, val rp: Int?)
data class Chroma(val name: String, val icon: String?, val swatch: String?, val video: String?, val rp: Int?)

data class Item(
    val uuid: String,
    val name: String,
    val icon: String?,
    val weapon: String?,
    val tier: String?,
    val tierIcon: String?,
    val tierColor: Color,
    val vp: Int?,
    /** Discounted price: night market or bundle. */
    val nightVp: Int?,
    val discount: Int?,
    val levels: List<Level>,
    val chromas: List<Chroma>,
    /** Riot no longer serves its price list, so RP is the standard rate (10 per level, 15 per chroma). */
    val rpEstimated: Boolean,
    /** "skin", or "buddy" / "spray" / "card" / "title" inside bundles. */
    val kind: String,
    /** Can show up in the daily shop (a guess, see all_skins in the core). */
    val rotation: Boolean,
    val offerId: String?,
) {
    val isSkin get() = kind == "skin"
}

data class Bundle(val name: String, val icon: String?, val vp: Int?, val baseVp: Int?, val secs: Long?, val items: List<Item>)

data class Store(
    val name: String,
    val daily: List<Item>, val dailySecs: Long,
    val night: List<Item>, val nightSecs: Long?,
    val bundles: List<Bundle>,
    /** elapsedRealtime when fetched, for the countdowns. */
    val fetchedAt: Long,
)

data class Card(val icon: String?, val wide: String?, val large: String?)

data class Profile(
    val name: String, val region: String, val level: Int?,
    val rank: String?, val rankIcon: String?, val rankColor: Color, val rr: Int?,
    val card: Card, val title: String?,
    val vp: Int?, val rp: Int?, val kc: Int?,
)

data class Gun(
    val id: String, val skinId: String?, val chromaId: String?, val charm: String?,
    val weapon: String, val category: String, val skin: String, val icon: String?, val buddy: String?, val buddyIcon: String?, val item: Item?,
)
/** A spray or a flex in the expression wheel; also any cosmetic in the inventory. */
data class Cosmetic(val uuid: String, val name: String, val icon: String?, val kind: String, val wide: String? = null, val large: String? = null)
data class Agent(val name: String, val icon: String?, val portrait: String?)
data class Loadout(
    val name: String, val card: Card, val cardId: String?, val title: String?, val titleId: String?, val level: Int?,
    val agent: Agent?, val sprays: List<Cosmetic>, val guns: List<Gun>,
)

data class Match(
    val id: String, val queue: String, val map: String?, val mapIcon: String?, val agent: String?, val agentIcon: String?,
    val won: Boolean, val us: Int?, val them: Int?, val kills: Int, val deaths: Int, val assists: Int, val start: Long, val rrDelta: Int?,
) {
    val draw get() = us != null && us == them
}
data class Player(
    val name: String, val tag: String, val me: Boolean, val agent: String?, val agentIcon: String?, val rank: String?, val rankIcon: String?,
    val kills: Int, val deaths: Int, val assists: Int, val acs: Int, val adr: Int, val hs: Int?,
)
data class Team(val won: Boolean, val rounds: Int?, val mine: Boolean, val players: List<Player>)
/** [rounds]: per round, true when your team won it. */
data class MatchDetail(val map: String?, val splash: String?, val queue: String, val start: Long, val lengthMs: Long, val teams: List<Team>, val rounds: List<Boolean>)

/** [rr]: tier * 100 + RR after each ranked game, oldest first. */
data class Matches(val list: List<Match>, val rr: List<Int>)

data class OwnedChroma(val uuid: String, val name: String, val icon: String?, val swatch: String?)
data class OwnedSkin(val uuid: String, val name: String, val icon: String?, val level: String, val chromas: List<OwnedChroma>)
data class BuddyCopy(val instance: String, val level: String, val buddy: String, val name: String, val icon: String?)
data class Inventory(
    val cards: List<Cosmetic>, val titles: List<Cosmetic>, val sprays: List<Cosmetic>, val flex: List<Cosmetic>,
    val buddies: List<BuddyCopy>, val guns: Map<String, List<OwnedSkin>>,
)

// ───────────────────────────── parsing ─────────────────────────────

fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }
fun JSONObject.int(k: String) = if (isNull(k) || !has(k)) null else optInt(k)
fun <T> JSONArray?.map(f: (JSONObject) -> T) = if (this == null) emptyList() else List(length()) { f(getJSONObject(it)) }
private fun color(hex: String?, fallback: Color) =
    hex?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() } ?: fallback

fun item(o: JSONObject) = Item(
    uuid = o.optString("uuid"),
    name = o.optString("name"),
    icon = o.str("icon"),
    weapon = o.str("weapon"),
    tier = o.str("tier"),
    tierIcon = o.str("tierIcon"),
    tierColor = color(o.str("tierColor"), Red),
    vp = o.int("vp"),
    nightVp = o.int("nightVp"),
    discount = o.int("discount"),
    levels = o.optJSONArray("levels").map { Level(it.optString("name"), it.str("kind"), it.str("video"), it.int("rp")) },
    chromas = o.optJSONArray("chromas").map { Chroma(it.optString("name"), it.str("icon"), it.str("swatch"), it.str("video"), it.int("rp")) },
    rpEstimated = o.optBoolean("rpEstimated"),
    kind = o.str("kind") ?: "skin",
    rotation = o.optBoolean("rotation"),
    offerId = o.str("offerId"),
)

private fun card(o: JSONObject?) = Card(o?.str("icon"), o?.str("wide"), o?.str("large"))

fun parseStore(o: JSONObject, now: Long) = Store(
    name = o.optString("name"),
    daily = o.optJSONArray("daily").map(::item), dailySecs = o.optLong("dailySecs"),
    night = o.optJSONArray("night").map(::item), nightSecs = if (o.isNull("nightSecs")) null else o.optLong("nightSecs"),
    bundles = o.optJSONArray("bundles").map {
        Bundle(it.optString("name"), it.str("icon"), it.int("vp"), it.int("baseVp"), if (it.isNull("secs")) null else it.optLong("secs"), it.optJSONArray("items").map(::item))
    },
    fetchedAt = now,
)

fun parseProfile(o: JSONObject) = Profile(
    name = o.optString("name"), region = o.optString("region"), level = o.int("level"),
    rank = o.str("rank"), rankIcon = o.str("rankIcon"), rankColor = color(o.str("rankColor"), Ink), rr = o.int("rr"),
    card = card(o.optJSONObject("card")), title = o.str("title"),
    vp = o.int("vp"), rp = o.int("rp"), kc = o.int("kc"),
)

private fun cosmetic(o: JSONObject) =
    Cosmetic(o.optString("uuid"), o.optString("name"), o.str("icon"), o.optString("kind"), o.str("wide"), o.str("large"))

fun parseLoadout(o: JSONObject) = Loadout(
    name = o.optString("name"), card = card(o.optJSONObject("card")), cardId = o.str("cardId"),
    title = o.str("title"), titleId = o.str("titleId"), level = o.int("level"),
    agent = o.optJSONObject("agent")?.takeIf { it.str("name") != null }?.let { Agent(it.optString("name"), it.str("icon"), it.str("portrait")) },
    sprays = o.optJSONArray("sprays").map(::cosmetic),
    guns = o.optJSONArray("guns").map {
        Gun(it.optString("id"), it.str("skinId"), it.str("chromaId"), it.str("charm"),
            it.optString("weapon"), it.optString("category"), it.optString("skin"), it.str("icon"), it.str("buddy"), it.str("buddyIcon"),
            it.optJSONObject("item")?.takeIf { i -> i.has("uuid") }?.let(::item))
    },
)

fun parseInventory(o: JSONObject) = Inventory(
    cards = o.optJSONArray("cards").map(::cosmetic),
    titles = o.optJSONArray("titles").map(::cosmetic),
    sprays = o.optJSONArray("sprays").map(::cosmetic),
    flex = o.optJSONArray("flex").map(::cosmetic),
    buddies = o.optJSONArray("buddies").map { BuddyCopy(it.optString("instance"), it.optString("level"), it.optString("buddy"), it.optString("name"), it.str("icon")) },
    guns = o.optJSONArray("guns").map { g ->
        g.optString("id").lowercase() to g.optJSONArray("skins").map { k ->
            OwnedSkin(k.optString("uuid"), k.optString("name"), k.str("icon"), k.optString("level"),
                k.optJSONArray("chromas").map { OwnedChroma(it.optString("uuid"), it.optString("name"), it.str("icon"), it.str("swatch")) })
        }
    }.toMap(),
)

fun parseMatches(o: JSONObject) = Matches(
    list = o.optJSONArray("matches").map {
        Match(it.optString("id"), it.optString("queue"), it.str("map"), it.str("mapIcon"), it.str("agent"), it.str("agentIcon"),
            it.optBoolean("won"), it.int("us"), it.int("them"), it.optInt("kills"), it.optInt("deaths"), it.optInt("assists"),
            it.optLong("start"), it.int("rrDelta"))
    },
    rr = o.optJSONArray("rr").let { a -> List(a?.length() ?: 0) { a!!.getInt(it) } },
)

fun parseMatchDetail(o: JSONObject) = MatchDetail(
    map = o.str("map"), splash = o.str("splash"), queue = o.optString("queue"), start = o.optLong("start"), lengthMs = o.optLong("lengthMs"),
    teams = o.optJSONArray("teams").map { t ->
        Team(t.optBoolean("won"), t.int("rounds"), t.optBoolean("mine"), t.optJSONArray("players").map {
            Player(it.optString("name"), it.optString("tag"), it.optBoolean("me"), it.str("agent"), it.str("agentIcon"), it.str("rank"), it.str("rankIcon"),
                it.optInt("kills"), it.optInt("deaths"), it.optInt("assists"), it.optInt("acs"), it.optInt("adr"), it.int("hs"))
        })
    },
    rounds = o.optJSONArray("rounds").map { it.optBoolean("mine") },
)

// ───────────────────────────── local storage ─────────────────────────────

/** What the app keeps on the phone: favourites, opened night-market cards, and a daily-shop diary. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun bool(key: String, default: Boolean = false) = sp.getBoolean(key, default)
    fun putBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
    fun str(key: String): String? = sp.getString(key, null)
    fun putStr(key: String, value: String) = sp.edit().putString(key, value).apply()

    fun set(key: String): Set<String> = sp.getStringSet(key, null)?.toSet() ?: emptySet()
    fun putSet(key: String, value: Set<String>) = sp.edit().putStringSet(key, value).apply()

    /** The shop resets at 00:00 UTC (07:00 in Thailand), so a shop belongs to its UTC date. */
    fun saveDay(daily: JSONArray) = sp.edit().putString("day:${LocalDate.now(ZoneOffset.UTC)}", daily.toString()).apply()
    fun day(date: LocalDate): List<Item>? = sp.getString("day:$date", null)?.let { JSONArray(it).map(::item) }
    fun days(): Set<LocalDate> = sp.all.keys.filter { it.startsWith("day:") }.mapNotNull { runCatching { LocalDate.parse(it.removePrefix("day:")) }.getOrNull() }.toSet()
}

const val PREFS = "valostax"

/** The app's own settings (profile tab), as Compose state that writes through to Prefs. */
class Settings(private val prefs: Prefs) {
    private fun flag(key: String, default: Boolean = false) = mutableStateOf(prefs.bool(key, default))

    var notifyDaily by flag("n.daily"); private set
    var notifyWishlist by flag("n.wish"); private set
    var notifyNight by flag("n.night"); private set
    var nightPremiumOnly by flag("n.premium", true); private set
    var videoOnCellular by flag("video.cellular"); private set

    val anyNotification get() = notifyDaily || notifyWishlist || notifyNight

    fun set(key: String, value: Boolean) {
        prefs.putBool(key, value)
        when (key) {
            "n.daily" -> notifyDaily = value
            "n.wish" -> notifyWishlist = value
            "n.night" -> notifyNight = value
            "n.premium" -> nightPremiumOnly = value
            "video.cellular" -> videoOnCellular = value
        }
    }
}

// ───────────────────────────── remote data ─────────────────────────────

/** One piece of data from the core: loaded once, kept while the app runs, reloaded on refresh. */
class Remote<T>(private val fetch: () -> T) {
    var value by mutableStateOf<T?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set

    suspend fun load(force: Boolean = false, onExpired: () -> Unit) {
        if (loading || (value != null && !force)) return
        loading = true
        error = null
        try {
            value = withContext(Dispatchers.IO) { renewing(fetch) }
        } catch (e: CoreError) {
            if (e.expired) onExpired() else error = e.message
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
        loading = false
    }

    fun set(v: T) {
        value = v
    }
}

class AppState(ctx: Context, val onExpired: () -> Unit) {
    val prefs = Prefs(ctx)
    val store = Remote {
        val o = parse(Core.store())
        prefs.saveDay(o.optJSONArray("daily") ?: JSONArray())
        parseStore(o, SystemClock.elapsedRealtime())
    }
    val owned = Remote { parse(Core.owned()).optJSONArray("skins").let { a -> List(a?.length() ?: 0) { a!!.getString(it) }.toSet() } }
    val allSkins = Remote { parse(Core.allSkins()).optJSONArray("skins").map(::item) }
    val profile = Remote { parseProfile(parse(Core.profile())) }
    val loadout = Remote { parseLoadout(parse(Core.loadout())) }
    val settings = Remote { parse(Core.settings()) }
    val inventory = Remote { parseInventory(parse(Core.inventory())) }
    val matches = Remote { parseMatches(parse(Core.matches())) }
    val options = Settings(prefs)

    var favs by mutableStateOf(prefs.set("favs"))
        private set
    var revealed by mutableStateOf(prefs.set("revealed"))
        private set

    private val seen = mutableSetOf<String>()

    /** True the first time a card key is shown, so the slide-in plays once and not on every return from a detail page. */
    fun seenOnce(key: String) = seen.add(key)

    fun toggleFav(uuid: String) {
        favs = if (uuid in favs) favs - uuid else favs + uuid
        prefs.putSet("favs", favs)
    }

    fun reveal(key: String) {
        revealed = revealed + key
        prefs.putSet("revealed", revealed)
    }

    /** Saves one loadout change to Riot; throws CoreError on failure. */
    suspend fun equip(change: JSONObject) {
        val lo = withContext(Dispatchers.IO) { renewing { parseLoadout(parse(Core.equip(change.toString()))) } }
        loadout.set(lo)
        // The profile shows the card and title too.
        profile.value?.let { p -> profile.set(p.copy(card = lo.card, title = lo.title)) }
    }

    /** Reloads what was already loaded; tabs not opened yet load on their own when opened. */
    fun refresh(scope: CoroutineScope) {
        for (r in listOf(store, owned, allSkins, profile, loadout, settings, inventory, matches)) {
            if (r.value != null || r.error != null) scope.launch { r.load(force = true, onExpired = onExpired) }
        }
    }
}
