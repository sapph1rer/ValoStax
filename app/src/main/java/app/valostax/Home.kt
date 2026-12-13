package app.valostax

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneOffset

/** What a shared element needs: the layout's scope and the AnimatedContent page it sits in. */
@OptIn(ExperimentalSharedTransitionApi::class)
class Shared(val layout: SharedTransitionScope, val page: AnimatedVisibilityScope)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.shared(sh: Shared, key: String): Modifier = with(sh.layout) {
    this@shared.sharedElement(rememberSharedContentState(key), sh.page)
}

fun fmt(n: Int?) = if (n == null) "-" else "%,d".format(n)

/** Opens an item's detail page; the key names the image the page flies out of. */
typealias Open = (key: String, item: Item) -> Unit

/** Tab and scroll positions that must survive a trip to a detail page and back. */
class UiState(
    val storePager: PagerState,
    val favPager: PagerState,
    val searchPager: PagerState,
    val searchGrid: androidx.compose.foundation.lazy.grid.LazyGridState,
) {
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var month by mutableStateOf(LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1))
    var day by mutableStateOf(LocalDate.now(ZoneOffset.UTC))
    var loadoutTab by mutableIntStateOf(0)
}

private data class TabInfo(val label: Int, val icon: ImageVector)

private val tabs = listOf(
    TabInfo(R.string.tab_store, Icons.Filled.ShoppingBag),
    TabInfo(R.string.tab_favs, Icons.Filled.Favorite),
    TabInfo(R.string.tab_calendar, Icons.Filled.CalendarMonth),
    TabInfo(R.string.tab_search, Icons.Filled.Search),
    TabInfo(R.string.tab_loadout, Icons.Filled.Tune),
    TabInfo(R.string.tab_profile, Icons.Filled.Person),
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun HomeScreen(onExpired: () -> Unit, onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val app = remember { AppState(ctx, onExpired) }
    // Opened from a shop notification: start on the store page it is about.
    val fromAlert = remember { (ctx as? android.app.Activity)?.intent?.run { getIntExtra(EXTRA_STORE_PAGE, -1).also { removeExtra(EXTRA_STORE_PAGE) } }?.takeIf { it in 0..2 } ?: -1 }
    val storePager = rememberPagerState(initialPage = fromAlert.coerceAtLeast(0)) { 3 }
    val favPager = rememberPagerState { 3 }
    val searchPager = rememberPagerState { 4 }
    val searchGrid = rememberLazyGridState()
    val ui = remember {
        UiState(storePager, favPager, searchPager, searchGrid).also {
            // Back from a language change: reopen the profile tab, where the setting is.
            if (app.prefs.bool("resume")) { it.tab = tabs.lastIndex; app.prefs.putBool("resume", false) }
        }
    }
    var open by remember { mutableStateOf<Pair<String, Item>?>(null) }
    var askLogout by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    BackHandler(open != null) { open = null }
    BackHandler(open == null && ui.tab != 0) { ui.tab = 0 }
    // The profile powers the bottom bar's avatar and the detail page's RP check, so load it up front.
    LaunchedEffect(Unit) {
        // Keeps the background shop check registered (it survives reboots, but not an app update).
        Notifier.schedule(ctx, app.options.anyNotification)
        app.profile.load(onExpired = onExpired)
    }

    SharedTransitionLayout {
        AnimatedContent(open, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(300)) }, label = "detail") { target ->
            val sh = Shared(this@SharedTransitionLayout, this@AnimatedContent)
            val openItem: Open = { key, item -> if (item.isSkin) open = key to item }
            if (target != null) {
                DetailScreen(target.second, target.first, app, sh) { open = null }
            } else {
                Column(Modifier.fillMaxSize().background(Bg)) {
                    Header(app.profile.value?.name ?: app.store.value?.name.orEmpty(), { app.refresh(scope) })
                    Box(Modifier.weight(1f)) {
                        AnimatedContent(
                            ui.tab,
                            transitionSpec = {
                                val dir = if (targetState > initialState) 1 else -1
                                (slideInHorizontally(tween(320)) { it / 6 * dir } + fadeIn(tween(320))) togetherWith
                                    (slideOutHorizontally(tween(320)) { -it / 6 * dir } + fadeOut(tween(200)))
                            },
                            label = "tab",
                        ) { t ->
                            when (t) {
                                0 -> StoreTab(app, ui, sh, openItem)
                                1 -> FavoritesTab(app, ui, sh, openItem)
                                2 -> CalendarTab(app, ui, sh, openItem)
                                3 -> SearchTab(app, ui, sh, openItem)
                                4 -> LoadoutTab(app, ui, sh, openItem)
                                else -> ProfileTab(app) { askLogout = true }
                            }
                        }
                    }
                    BottomBar(ui.tab, app.profile.value?.card?.icon) { ui.tab = it }
                }
            }
        }
    }

    if (askLogout) {
        AlertDialog(
            onDismissRequest = { askLogout = false },
            containerColor = CardBg,
            title = { Text(stringResource(R.string.logout_ask), color = Ink, fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.logout_sub), color = Muted) },
            confirmButton = {
                Button({ askLogout = false; onLogout() }, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text(stringResource(R.string.logout)) }
            },
            dismissButton = { TextButton({ askLogout = false }) { Text(stringResource(R.string.cancel), color = Ink) } },
        )
    }
}

@Composable
private fun Header(name: String, onRefresh: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("VALOSTAX", color = Red, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
            if (name.isNotEmpty()) Text(name, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.refresh), tint = Ink) }
    }
}

@Composable
private fun BottomBar(selected: Int, avatar: String?, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(CardBg).navigationBarsPadding().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        tabs.forEachIndexed { i, t ->
            val on = i == selected
            val tint by animateColorAsState(if (on) Red else Muted, tween(250), label = "tabTint")
            val scale by animateFloatAsState(if (on) 1.15f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "tabScale")
            val bar by animateDpAsState(if (on) 20.dp else 0.dp, label = "tabBar")
            Column(
                Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, null) { onSelect(i) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (i == tabs.lastIndex && avatar != null) {
                    NetImage(
                        avatar,
                        Modifier.size(26.dp).scale(scale).clip(RoundedCornerShape(6.dp))
                            .border(if (on) 2.dp else 0.dp, tint, RoundedCornerShape(6.dp)),
                    )
                } else {
                    Icon(t.icon, stringResource(t.label), Modifier.size(26.dp).scale(scale), tint = tint)
                }
                Spacer(Modifier.height(5.dp))
                Box(Modifier.width(bar).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Red))
            }
        }
    }
}

/** Shows a Remote's value, loading it the first time; a spinner while empty, an error with retry if it failed. */
@Composable
fun <T> Loaded(remote: Remote<T>, app: AppState, content: @Composable (T) -> Unit) {
    LaunchedEffect(remote) { remote.load(onExpired = app.onExpired) }
    val scope = rememberCoroutineScope()
    val v = remote.value
    when {
        v != null -> content(v)
        remote.error != null -> Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.load_failed), color = Red, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(remote.error.orEmpty(), color = Muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button({ scope.launch { remote.load(force = true, onExpired = app.onExpired) } }, colors = ButtonDefaults.buttonColors(containerColor = Red)) {
                Text(stringResource(R.string.retry))
            }
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Red, strokeWidth = 3.dp) }
    }
}

/** The red-underlined tab strip used at the top of several tabs, driving a pager. */
@Composable
fun SubTabs(pager: PagerState, titles: List<String>) {
    val scope = rememberCoroutineScope()
    val indicator: @Composable TabIndicatorScope.() -> Unit = {
        TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(pager.currentPage, matchContentSize = true), color = Red, width = 40.dp)
    }
    val tabs: @Composable () -> Unit = {
        titles.forEachIndexed { i, title ->
            Tab(
                pager.currentPage == i,
                onClick = { scope.launch { pager.animateScrollToPage(i) } },
                text = { Text(title, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) },
                selectedContentColor = Red, unselectedContentColor = Muted,
            )
        }
    }
    // Four Thai labels don't fit side by side on a phone, so that row scrolls.
    if (titles.size > 3) {
        PrimaryScrollableTabRow(pager.currentPage, containerColor = Color.Transparent, contentColor = Ink, edgePadding = 8.dp, indicator = indicator, tabs = tabs)
    } else {
        PrimaryTabRow(pager.currentPage, containerColor = Color.Transparent, contentColor = Ink, indicator = indicator, tabs = tabs)
    }
}
