package app.valostax

import androidx.compose.material3.OutlinedTextField
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What the edit sheet is choosing. */
private sealed interface Pick {
    data object Card : Pick
    data object Title : Pick
    data class Expression(val slot: Int) : Pick
    data class Weapon(val id: String) : Pick
}

@Composable
private fun categoryName(cat: String) = when (cat) {
    "Sidearm" -> stringResource(R.string.cat_sidearm)
    "SMG" -> stringResource(R.string.cat_smg)
    "Shotgun" -> stringResource(R.string.cat_shotgun)
    "Rifle" -> stringResource(R.string.cat_rifle)
    "Sniper" -> stringResource(R.string.cat_sniper)
    "Heavy" -> stringResource(R.string.cat_heavy)
    "Melee" -> stringResource(R.string.cat_melee)
    else -> cat
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoadoutTab(app: AppState, ui: UiState, sh: Shared, open: Open) {
    var pick by remember { mutableStateOf<Pick?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun save(change: JSONObject, close: Boolean) {
        saving = true
        error = null
        scope.launch {
            try {
                app.equip(change)
                if (close) pick = null
            } catch (e: CoreError) {
                if (e.expired) app.onExpired() else error = e.message
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            saving = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(R.string.lo_profile, R.string.lo_equipment, R.string.lo_mouse, R.string.lo_crosshair).forEachIndexed { i, label ->
                val on = ui.loadoutTab == i
                val bg by animateColorAsState(if (on) Red else Color.Transparent, tween(250), label = "pill")
                Text(
                    stringResource(label),
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(bg)
                        .border(1.dp, if (on) Red else Muted.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .clickable { ui.loadoutTab = i }.padding(vertical = 10.dp),
                    color = if (on) Color.White else Muted, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold, maxLines = 1,
                    // Longer words ("Equipment", "Снаряжение") shrink to fit instead of being cut off.
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = if (stringResource(label).length > 8) 12.sp else 14.sp),
                )
            }
        }
        AnimatedContent(ui.loadoutTab, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "loadout") { t ->
            when (t) {
                0 -> Loaded(app.loadout, app) { IdentityPage(it, app.profile.value?.level ?: it.level) { p -> pick = p } }
                1 -> Loaded(app.loadout, app) { EquipmentPage(it, sh) { p -> pick = p } }
                // Riot's settings service refuses the web-login token (HTTP 403), so these wait for another way in.
                else -> ComingSoon()
            }
        }
    }
    val p = pick
    val lo = app.loadout.value
    if (p != null && lo != null) {
        ModalBottomSheet({ pick = null; error = null }, containerColor = Bg, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxHeight(0.85f)) {
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
                error?.let { Text(it, Modifier.fillMaxWidth().background(Red.copy(alpha = 0.15f)).padding(12.dp), color = Red, style = MaterialTheme.typography.bodySmall) }
                Loaded(app.inventory, app) { inv ->
                    when (p) {
                        Pick.Card -> CardPicker(inv.cards, lo.cardId) { save(change("card", "id" to it.uuid), close = true) }
                        Pick.Title -> TitlePicker(inv.titles, lo.titleId) { save(change("title", "id" to it.uuid), close = true) }
                        is Pick.Expression -> ExpressionPicker(inv, lo.sprays.getOrNull(p.slot)?.uuid) {
                            save(change("expression", "slot" to p.slot, "id" to it.uuid, "type" to if (it.kind == "flex") FLEX_TYPE else SPRAY_TYPE), close = true)
                        }
                        is Pick.Weapon -> lo.guns.find { it.id.equals(p.id, true) }?.let { g ->
                            WeaponEditor(g, lo, inv, enabled = !saving, onDetail = { item -> pick = null; open("gun-${g.weapon}", item) }) { save(it, close = false) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComingSoon() {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.coming_soon), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.coming_soon_sub), color = Muted, textAlign = TextAlign.Center)
    }
}

private fun change(kind: String, vararg kv: Pair<String, Any?>) = JSONObject().put("kind", kind).apply { kv.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), content = content)
}

@Composable
private fun Label(text: String) {
    Text(text, Modifier.padding(top = 14.dp, bottom = 8.dp), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
}

/** A small pencil in a corner: this can be changed. */
@Composable
private fun BoxScope.EditBadge() {
    Icon(
        Icons.Filled.Edit, null,
        Modifier.align(Alignment.BottomEnd).padding(6.dp).size(26.dp).clip(CircleShape).background(Red).padding(5.dp),
        tint = Color.White,
    )
}

// ───────────────────────────── profile ─────────────────────────────

@Composable
private fun IdentityPage(lo: Loadout, level: Int?, pick: (Pick) -> Unit) = Page {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.player_card), color = Ink, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.clip(RoundedCornerShape(6.dp)).clickable { pick(Pick.Card) }) {
                NetImage(lo.card.large, Modifier.width(130.dp).aspectRatio(268 / 640f), ContentScale.Crop)
                level?.takeIf { it > 0 }?.let {
                    Text("$it", Modifier.align(Alignment.TopCenter).padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(Bg.copy(alpha = 0.85f))
                        .border(1.dp, Ink.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp),
                        color = Ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
                EditBadge()
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.player_icon), color = Muted, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            NetImage(lo.card.icon, Modifier.size(96.dp).clip(RoundedCornerShape(6.dp)))
            Text(stringResource(R.string.icon_follows_card), Modifier.width(120.dp).padding(top = 6.dp), color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall)
        }
    }
    Label(stringResource(R.string.player_title))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardBg).clickable { pick(Pick.Title) }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(lo.title ?: stringResource(R.string.no_title), Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
        Icon(Icons.Filled.Edit, null, tint = Red)
    }
    Label(stringResource(R.string.in_game_preview))
    Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)).background(CardBg)) {
        NetImage(lo.card.wide, Modifier.fillMaxSize(), ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Bg.copy(alpha = 0.9f), Bg.copy(alpha = 0.3f), Bg.copy(alpha = 0.7f)))))
        // The agent's portrait peeks in from the right, like the in-game banner.
        lo.agent?.portrait?.let { NetImage(it, Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(1f).alpha(0.9f), ContentScale.Crop) }
        Box(Modifier.width(4.dp).fillMaxHeight().background(Color(0xFFE5C76B)))
        Row(Modifier.align(Alignment.CenterStart).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            lo.agent?.icon?.let { NetImage(it, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)).background(Bg.copy(alpha = 0.6f))) }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(lo.name.substringBefore('#'), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                lo.title?.let { Text(it, color = Ink.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    Text(
        lo.agent?.let { stringResource(R.string.agent_last_match, it.name) } ?: stringResource(R.string.agent_unknown),
        Modifier.padding(top = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall,
    )
    Text(stringResource(R.string.edit_hint), Modifier.padding(top = 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
}

// ───────────────────────────── equipment ─────────────────────────────

@Composable
private fun EquipmentPage(lo: Loadout, sh: Shared, pick: (Pick) -> Unit) = Page {
    Label(stringResource(R.string.sprays_flex))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // The in-game wheel has four slots.
        for (slot in 0 until maxOf(4, lo.sprays.size)) {
            val s = lo.sprays.getOrNull(slot)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(CardBg).clickable { pick(Pick.Expression(slot)) }) {
                    NetImage(s?.icon, Modifier.fillMaxSize().padding(6.dp))
                    if (s?.kind == "flex") {
                        Text("FLEX", Modifier.align(Alignment.TopStart).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(Red).padding(horizontal = 4.dp),
                            color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black)
                    }
                }
                Text(s?.name ?: stringResource(R.string.empty_slot), color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    lo.guns.groupBy { it.category }.forEach { (cat, guns) ->
        Label(categoryName(cat))
        guns.chunked(3).forEach { row ->
            Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { g -> GunCard(g, sh, Modifier.weight(1f)) { pick(Pick.Weapon(g.id)) } }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    Text(stringResource(R.string.edit_hint), Modifier.padding(top = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun GunCard(g: Gun, sh: Shared, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val key = "gun-${g.weapon}"
    Column(
        modifier.clip(shape).background(CardBg).border(1.dp, Muted.copy(alpha = 0.25f), shape).clickable(onClick = onClick).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(g.weapon, color = Ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
        NetImage(g.icon, Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp).then(if (g.item != null) Modifier.shared(sh, "img-$key") else Modifier))
        Text(g.skin, color = Ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        if (g.buddy != null) {
            NetImage(g.buddyIcon, Modifier.size(22.dp))
            Text(g.buddy, color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (g.category != "Melee") {
            Text(stringResource(R.string.no_buddy), color = Muted.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
        }
    }
}

// ───────────────────────────── pickers ─────────────────────────────

@Composable
private fun SheetTitle(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun SearchBox(q: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        q, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        placeholder = { Text(stringResource(R.string.search), color = Muted) },
        leadingIcon = { Icon(Icons.Filled.Search, null, tint = Muted) },
        singleLine = true, shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Red, unfocusedBorderColor = CardBg, cursorColor = Red,
            focusedContainerColor = CardBg, unfocusedContainerColor = CardBg, focusedTextColor = Ink, unfocusedTextColor = Ink,
        ),
    )
}

private fun Modifier.selectable(on: Boolean, shape: RoundedCornerShape) = this.clip(shape).background(if (on) Red.copy(alpha = 0.15f) else CardBg)
    .border(if (on) 2.dp else 0.dp, if (on) Red else Color.Transparent, shape)

@Composable
private fun CardPicker(cards: List<Cosmetic>, current: String?, onPick: (Cosmetic) -> Unit) {
    var q by remember { mutableStateOf("") }
    SheetTitle(stringResource(R.string.player_card))
    SearchBox(q) { q = it }
    val list = cards.filter { it.name.contains(q.trim(), true) }
    LazyVerticalGrid(GridCells.Fixed(3), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.uuid }) { c ->
            val on = c.uuid.equals(current, true)
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.selectable(on, shape).clickable { if (!on) onPick(c) }.padding(4.dp)) {
                NetImage(c.large ?: c.icon, Modifier.fillMaxWidth().aspectRatio(268 / 640f).clip(RoundedCornerShape(6.dp)), ContentScale.Crop)
                Text(c.name, color = Ink, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TitlePicker(titles: List<Cosmetic>, current: String?, onPick: (Cosmetic) -> Unit) {
    var q by remember { mutableStateOf("") }
    SheetTitle(stringResource(R.string.player_title))
    SearchBox(q) { q = it }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(titles.filter { it.name.contains(q.trim(), true) }, key = { it.uuid }) { t ->
            val on = t.uuid.equals(current, true)
            val shape = RoundedCornerShape(12.dp)
            Row(Modifier.fillMaxWidth().selectable(on, shape).clickable { if (!on) onPick(t) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.name.ifEmpty { stringResource(R.string.no_title) }, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold)
                if (on) Icon(Icons.Filled.Check, null, tint = Red)
            }
        }
    }
}

@Composable
private fun ExpressionPicker(inv: Inventory, current: String?, onPick: (Cosmetic) -> Unit) {
    var q by remember { mutableStateOf("") }
    SheetTitle(stringResource(R.string.sprays_flex))
    SearchBox(q) { q = it }
    val match = { c: Cosmetic -> c.name.contains(q.trim(), true) }
    LazyVerticalGrid(GridCells.Fixed(4), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((title, list) in listOf(R.string.sprays to inv.sprays.filter(match), R.string.flex to inv.flex.filter(match))) {
            if (list.isEmpty()) continue
            item(span = { GridItemSpan(4) }) { Text(stringResource(title), color = Muted, fontWeight = FontWeight.Bold) }
            items(list, key = { it.kind + it.uuid }) { c ->
                val on = c.uuid.equals(current, true)
                val shape = RoundedCornerShape(10.dp)
                Column(Modifier.selectable(on, shape).clickable { if (!on) onPick(c) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    NetImage(c.icon, Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(c.name, color = Ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Skin, chroma and buddy of one weapon. Each tap saves right away. */
@Composable
private fun WeaponEditor(g: Gun, lo: Loadout, inv: Inventory, enabled: Boolean, onDetail: (Item) -> Unit, save: (JSONObject) -> Unit) {
    val skins = inv.guns[g.id.lowercase()].orEmpty()
    val current = skins.find { it.uuid.equals(g.skinId, true) }
    // Which gun each buddy copy hangs on now.
    val holder = lo.guns.filter { it.charm != null }.associate { it.charm!!.lowercase() to it.weapon }
    LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { GridItemSpan(2) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(g.weapon, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
                g.item?.let { TextButton({ onDetail(it) }) { Text(stringResource(R.string.details), color = Red, fontWeight = FontWeight.Bold) } }
            }
        }
        if (current != null && current.chromas.size > 1) {
            item(span = { GridItemSpan(2) }) {
                Column {
                    Text(stringResource(R.string.chroma), color = Muted, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        current.chromas.forEach { c ->
                            val on = c.uuid.equals(g.chromaId, true)
                            NetImage(
                                c.swatch ?: c.icon,
                                Modifier.size(52.dp).selectable(on, RoundedCornerShape(12.dp))
                                    .clickable(enabled && !on) { save(change("skin", "gun" to g.id, "skin" to current.uuid, "level" to current.level, "chroma" to c.uuid)) }
                                    .padding(4.dp),
                            )
                        }
                    }
                }
            }
        }
        if (g.category != "Melee") {
            item(span = { GridItemSpan(2) }) {
                var expanded by remember { mutableStateOf(false) }
                var query by remember { mutableStateOf("") }
                val tile: @Composable (Modifier, Boolean, String, String?, Boolean, () -> Unit) -> Unit = { mod, on, label, icon, dim, onTap ->
                    Column(
                        mod.selectable(on, RoundedCornerShape(12.dp)).clickable(enabled && !on, onClick = onTap).padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            if (icon != null) NetImage(icon, Modifier.fillMaxSize().alpha(if (dim) 0.45f else 1f))
                        }
                        Text(label, color = if (dim) Muted else Ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val tiles: @Composable (Modifier) -> Unit = { mod ->
                    tile(mod, g.charm == null, stringResource(R.string.none), null, false) { save(change("charm", "gun" to g.id)) }
                    inv.buddies.filter { query.isBlank() || it.name.contains(query, true) }.forEach { b ->
                        val on = b.instance.equals(g.charm, true)
                        val elsewhere = holder[b.instance.lowercase()]?.takeIf { !on }
                        tile(mod, on, elsewhere ?: b.name, b.icon, elsewhere != null) {
                            save(change("charm", "gun" to g.id, "instance" to b.instance, "buddy" to b.buddy, "level" to b.level))
                        }
                    }
                }
                Column(Modifier.animateContentSize()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.buddy) + " (${inv.buddies.size})", Modifier.weight(1f), color = Muted, fontWeight = FontWeight.Bold)
                        TextButton({ expanded = !expanded; query = "" }) {
                            Text(stringResource(if (expanded) R.string.collapse else R.string.expand), color = Red, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (expanded) {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text(stringResource(R.string.search), color = Muted) },
                            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Muted) },
                        )
                        FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 4) {
                            tiles(Modifier.weight(1f))
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            tiles(Modifier.width(64.dp))
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(2) }) { Text(stringResource(R.string.skins), color = Muted, fontWeight = FontWeight.Bold) }
        items(skins, key = { it.uuid }) { k ->
            val on = k.uuid.equals(g.skinId, true)
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier.selectable(on, shape)
                    .clickable(enabled && !on) { save(change("skin", "gun" to g.id, "skin" to k.uuid, "level" to k.level, "chroma" to k.chromas.firstOrNull()?.uuid)) }
                    .padding(8.dp),
            ) {
                NetImage(k.icon, Modifier.fillMaxWidth().height(56.dp))
                Spacer(Modifier.height(4.dp))
                Text(k.name, color = Ink, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ───────────────────────────── mouse ─────────────────────────────

@Composable
private fun MousePage(s: JSONObject) = Page {
    val sens = s.optDouble("sens", Double.NaN)
    var dpi by remember { mutableStateOf("800") }
    StatRow(stringResource(R.string.sens), sens)
    StatRow(stringResource(R.string.sens_ads), s.optDouble("ads", Double.NaN), suffix = "×")
    StatRow(stringResource(R.string.sens_zoom), s.optDouble("zoom", Double.NaN), suffix = "×")
    StatRow(stringResource(R.string.invert), stringResource(if (s.optBoolean("invert")) R.string.on else R.string.off))
    Label(stringResource(R.string.edpi_calc))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            dpi, { dpi = it.filter(Char::isDigit).take(5) }, Modifier.width(140.dp),
            label = { Text(stringResource(R.string.mouse_dpi)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Red, focusedLabelColor = Red, cursorColor = Red, focusedTextColor = Ink, unfocusedTextColor = Ink),
        )
        Spacer(Modifier.width(16.dp))
        val edpi = dpi.toIntOrNull()?.let { if (sens.isNaN()) null else it * sens }
        Text("eDPI = ${edpi?.let { "%.1f".format(it) } ?: "-"}", color = Red, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
    }
    Text(stringResource(R.string.mouse_note), Modifier.padding(top = 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun StatRow(label: String, value: Double, suffix: String = "") =
    StatRow(label, if (value.isNaN()) "-" else "%.3f".format(value).trimEnd('0').trimEnd('.') + suffix)

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp)).background(CardBg).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = Muted)
        Text(value, color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
    }
}

// ───────────────────────────── crosshair ─────────────────────────────

@Composable
private fun CrosshairPage(s: JSONObject) = Page {
    val profiles = s.optJSONArray("crosshairs").map { it }
    val current = s.optInt("currentCrosshair", 0)
    if (profiles.isEmpty()) Empty(stringResource(R.string.no_crosshair))
    profiles.forEachIndexed { i, p ->
        val on = i == current
        Column(
            Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(16.dp)).background(CardBg)
                .border(1.dp, if (on) Red else Color.Transparent, RoundedCornerShape(16.dp)),
        ) {
            Crosshair(p.optJSONObject("primary"), Modifier.fillMaxWidth().height(120.dp))
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.optString("profileName").ifEmpty { stringResource(R.string.profile_n, i + 1) }, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
                if (on) Text(stringResource(R.string.in_use), Modifier.clip(RoundedCornerShape(6.dp)).background(Red).padding(horizontal = 8.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun JSONObject?.rgba(fallback: Color): Color =
    if (this == null) fallback else Color(optInt("r", 255), optInt("g", 255), optInt("b", 255), optInt("a", 255))

/** Draws a Valorant crosshair profile's primary crosshair: inner and outer lines, center dot, outline. */
@Composable
private fun Crosshair(p: JSONObject?, modifier: Modifier) {
    Canvas(modifier.background(Brush.verticalGradient(listOf(Color(0xFF7D8B99), Color(0xFF46505C))))) {
        if (p == null) return@Canvas
        val u = 2.5.dp.toPx() // one crosshair pixel
        val c = center
        val color = (if (p.optBoolean("bUseCustomColor")) p.optJSONObject("colorCustom") else p.optJSONObject("color")).rgba(Color.White)
        val outline = p.optBoolean("bHasOutline", true)
        val ot = p.optDouble("outlineThickness", 1.0).toFloat() * u
        val oc = p.optJSONObject("outlineColor").rgba(Color.Black).copy(alpha = p.optDouble("outlineOpacity", 0.5).toFloat())
        fun rect(x: Float, y: Float, w: Float, h: Float, fill: Color) {
            if (outline) drawRect(oc, Offset(c.x + x - ot, c.y + y - ot), Size(w + 2 * ot, h + 2 * ot))
            drawRect(fill, Offset(c.x + x, c.y + y), Size(w, h))
        }
        fun lines(l: JSONObject?) {
            if (l == null || !l.optBoolean("bShowLines", true)) return
            val t = l.optDouble("lineThickness", 2.0).toFloat() * u
            val len = l.optDouble("lineLength", 6.0).toFloat() * u
            val vert = (if (l.optBoolean("bAllowVertScaling")) l.optDouble("lineLengthVertical", 6.0) else l.optDouble("lineLength", 6.0)).toFloat() * u
            val off = l.optDouble("lineOffset", 3.0).toFloat() * u
            val fill = color.copy(alpha = l.optDouble("opacity", 0.8).toFloat())
            if (len > 0) {
                rect(off, -t / 2, len, t, fill)
                rect(-off - len, -t / 2, len, t, fill)
            }
            if (vert > 0) {
                rect(-t / 2, off, t, vert, fill)
                rect(-t / 2, -off - vert, t, vert, fill)
            }
        }
        lines(p.optJSONObject("innerLines"))
        lines(p.optJSONObject("outerLines"))
        if (p.optBoolean("bDisplayCenterDot")) {
            val d = p.optDouble("centerDotSize", 2.0).toFloat() * u
            rect(-d / 2, -d / 2, d, d, color.copy(alpha = p.optDouble("centerDotOpacity", 1.0).toFloat()))
        }
    }
}
