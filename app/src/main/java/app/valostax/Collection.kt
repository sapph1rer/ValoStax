package app.valostax

import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneOffset

// ───────────────────────────── favourites ─────────────────────────────

@Composable
fun FavoritesTab(app: AppState, ui: UiState, sh: Shared, open: Open) {
    Column(Modifier.fillMaxSize()) {
        SubTabs(ui.favPager, listOf(stringResource(R.string.all), stringResource(R.string.owned), stringResource(R.string.not_owned)))
        Loaded(app.allSkins, app) { skins ->
            Loaded(app.owned, app) { owned ->
                val favs = skins.filter { it.uuid in app.favs }
                HorizontalPager(ui.favPager, Modifier.fillMaxSize()) { page ->
                    val list = when (page) {
                        0 -> favs
                        1 -> favs.filter { it.uuid in owned }
                        else -> favs.filter { it.uuid !in owned }
                    }
                    SkinGrid(list, "fav$page", app, owned, sh, open, rememberLazyGridState()) {
                        Empty(stringResource(if (app.favs.isEmpty()) R.string.no_favs else R.string.none_here))
                    }
                }
            }
        }
    }
}

// ───────────────────────────── search ─────────────────────────────

@Composable
fun SearchTab(app: AppState, ui: UiState, sh: Shared, open: Open) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            ui.query, { ui.query = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            placeholder = { Text(stringResource(R.string.search_skins), color = Muted) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Muted) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Red, unfocusedBorderColor = CardBg, cursorColor = Red,
                focusedContainerColor = CardBg, unfocusedContainerColor = CardBg, focusedTextColor = Ink, unfocusedTextColor = Ink,
            ),
        )
        SubTabs(ui.searchPager, listOf(stringResource(R.string.all), stringResource(R.string.owned), stringResource(R.string.in_rotation), stringResource(R.string.not_in_rotation)))
        Loaded(app.allSkins, app) { skins ->
            Loaded(app.owned, app) { owned ->
                val q = ui.query.trim()
                val found = remember(skins, q) {
                    if (q.isEmpty()) skins else skins.filter { it.name.contains(q, true) || it.weapon.orEmpty().contains(q, true) }
                }
                HorizontalPager(ui.searchPager, Modifier.fillMaxSize()) { page ->
                    val list = when (page) {
                        0 -> found
                        1 -> found.filter { it.uuid in owned }
                        2 -> found.filter { it.rotation }
                        else -> found.filter { !it.rotation }
                    }
                    SkinGrid(list, "search$page", app, owned, sh, open, if (page == 0) ui.searchGrid else rememberLazyGridState()) {
                        Empty(stringResource(R.string.no_results))
                    }
                }
            }
        }
    }
}

@Composable
private fun SkinGrid(
    list: List<Item>, prefix: String, app: AppState, owned: Set<String>, sh: Shared, open: Open, state: LazyGridState,
    empty: @Composable () -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize(), state,
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(2) }) { Text(stringResource(R.string.n_skins, fmt(list.size)), color = Muted, style = MaterialTheme.typography.bodySmall) }
        if (list.isEmpty()) item(span = { GridItemSpan(2) }) { empty() }
        itemsIndexed(list, key = { _, it -> it.uuid }) { _, item ->
            val key = "$prefix-${item.uuid}"
            SkinTile(item, key, sh, fav = item.uuid in app.favs, owned = item.uuid in owned, onFav = { app.toggleFav(item.uuid) }) { open(key, item) }
        }
    }
}

@Composable
fun SkinTile(item: Item, key: String, sh: Shared, fav: Boolean, owned: Boolean, onFav: () -> Unit, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.clip(shape)
            .background(Brush.verticalGradient(listOf(item.tierColor.copy(alpha = 0.22f), CardBg)))
            .border(1.dp, item.tierColor.copy(alpha = 0.35f), shape)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NetImage(item.tierIcon, Modifier.size(14.dp))
            Spacer(Modifier.weight(1f))
            if (owned) {
                Text(stringResource(R.string.owned), Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x334FD1C5)).padding(horizontal = 6.dp, vertical = 1.dp),
                    color = Color(0xFF4FD1C5), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            FavButton(fav, onFav, Modifier.size(30.dp))
        }
        NetImage(item.icon, Modifier.fillMaxWidth().height(64.dp).shared(sh, "img-$key"))
        Spacer(Modifier.height(6.dp))
        Text(item.name, color = Ink, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A heart that pops when toggled. */
@Composable
fun FavButton(fav: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (fav) 1.15f else 1f, spring(Spring.DampingRatioHighBouncy, Spring.StiffnessMedium), label = "heart")
    val tint by animateColorAsState(if (fav) Red else Muted, label = "heartTint")
    IconButton(onClick, modifier) {
        Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, stringResource(if (fav) R.string.unfavourite else R.string.favourite), Modifier.scale(scale), tint = tint)
    }
}

// ───────────────────────────── calendar ─────────────────────────────


@Composable
fun CalendarTab(app: AppState, ui: UiState, sh: Shared, open: Open) {
    // Opening the shop records today's offers; reread the diary once that has happened.
    LaunchedEffect(Unit) { app.store.load(onExpired = app.onExpired) }
    val days = remember(app.store.value) { app.prefs.days() }
    val items = remember(ui.day, app.store.value) { app.prefs.day(ui.day) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { MonthCard(ui, days) }
        item {
            Text(stringResource(R.string.shop_of_day, "${ui.day.dayOfMonth}/${ui.day.monthValue}/${ui.day.year}"), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
        }
        if (items == null) item { Empty(stringResource(R.string.no_record)) }
        itemsIndexed(items.orEmpty(), key = { i, it -> "cal-${ui.day}-$i-${it.uuid}" }) { i, item ->
            val key = "cal-${ui.day}-$i-${item.uuid}"
            ItemCard(item, key, i, night = false, sh, animateIn = app.seenOnce(key)) { open(key, item) }
        }
    }
}

@Composable
private fun MonthCard(ui: UiState, days: Set<LocalDate>) {
    val today = LocalDate.now(ZoneOffset.UTC)
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(CardBg).border(1.dp, Red.copy(alpha = 0.25f), shape).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${ui.month.monthValue} / ${ui.month.year}", Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
            IconButton({ ui.month = ui.month.minusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.prev_month), tint = Ink) }
            IconButton({ ui.month = ui.month.plusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.next_month), tint = Ink) }
            OutlinedButton(
                { ui.month = today.withDayOfMonth(1); ui.day = today },
                shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 10.dp),
            ) { Text("${today.dayOfMonth}", color = Ink, fontWeight = FontWeight.Bold) }
        }
        Row(Modifier.padding(vertical = 8.dp)) {
            val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
            java.time.DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.SHORT, locale) }.forEach { Text(it, Modifier.weight(1f), color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium) }
        }
        AnimatedContent(
            ui.month,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(280)) { it / 3 * dir } + fadeIn(tween(280))) togetherWith
                    (slideOutHorizontally(tween(280)) { -it / 3 * dir } + fadeOut(tween(180)))
            },
            label = "month",
        ) { month ->
            // Six weeks starting on the Monday on or before the 1st.
            val start = month.minusDays((month.dayOfWeek.value - 1).toLong())
            Column {
                for (w in 0 until 6) Row {
                    for (d in 0 until 7) {
                        val date = start.plusDays((w * 7 + d).toLong())
                        DayCell(date, Modifier.weight(1f), inMonth = date.month == month.month, has = date in days, selected = date == ui.day) { ui.day = date }
                    }
                }
            }
        }
        Text(stringResource(R.string.utc_note), Modifier.align(Alignment.End).padding(top = 6.dp), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun DayCell(date: LocalDate, modifier: Modifier, inMonth: Boolean, has: Boolean, selected: Boolean, onClick: () -> Unit) {
    val border by animateColorAsState(if (selected) Red else Color.Transparent, tween(200), label = "day")
    val bg by animateColorAsState(if (selected) Red.copy(alpha = 0.15f) else Color.Transparent, tween(200), label = "dayBg")
    Column(
        modifier.padding(2.dp).aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(bg)
            .border(1.5.dp, border, RoundedCornerShape(10.dp)).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "${date.dayOfMonth}",
            color = when { !inMonth -> Muted.copy(alpha = 0.35f); has -> Ink; else -> Muted },
            fontWeight = if (has) FontWeight.Bold else FontWeight.Normal,
        )
        Box(Modifier.padding(top = 3.dp).size(5.dp).clip(CircleShape).background(if (has) Red else Color.Transparent))
    }
}
