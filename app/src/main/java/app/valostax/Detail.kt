package app.valostax

import android.widget.VideoView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun DetailScreen(item: Item, key: String, app: AppState, sh: Shared, onBack: () -> Unit) {
    LaunchedEffect(Unit) { app.owned.load(onExpired = app.onExpired) }
    val walletRp = app.profile.value?.rp
    val owned = app.owned.value?.contains(item.uuid) == true
    var chroma by remember { mutableIntStateOf(0) }
    // Start on the highest level that has a video: it shows the most of the skin.
    var level by remember { mutableIntStateOf(item.levels.indexOfLast { it.video != null }.coerceAtLeast(0)) }
    var video by remember {
        mutableStateOf(item.levels.getOrNull(level)?.video ?: item.chromas.firstNotNullOfOrNull { it.video })
    }
    val image = item.chromas.getOrNull(chroma)?.icon ?: item.icon
    // Body slides up under the hero while the image flies in.
    val enter = with(sh.page) {
        Modifier.animateEnterExit(slideInVertically(tween(450)) { it / 5 } + fadeIn(tween(450)), fadeOut(tween(150)))
    }

    Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState())) {
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(item.tierColor.copy(alpha = 0.45f), Bg)))
                .statusBarsPadding(),
        ) {
            IconButton(onBack, Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Ink) }
            FavButton(item.uuid in app.favs, { app.toggleFav(item.uuid) }, Modifier.align(Alignment.TopEnd).padding(4.dp))
            Box(Modifier.fillMaxWidth().height(200.dp).padding(start = 24.dp, end = 24.dp, top = 52.dp, bottom = 8.dp).shared(sh, "img-$key")) {
                AnimatedContent(
                    image,
                    transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(300)) },
                    label = "chroma",
                ) { NetImage(it, Modifier.fillMaxSize()) }
            }
        }

        Column(enter.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NetImage(item.tierIcon, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(item.tier.orEmpty(), color = item.tierColor, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (owned) {
                    Text(stringResource(R.string.owned), Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x334FD1C5)).padding(horizontal = 10.dp, vertical = 3.dp),
                        color = Color(0xFF4FD1C5), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }
            item.weapon?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
            Text(item.name, color = Ink, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(4.dp))
            Price(item, night = item.nightVp != null)

            Section(stringResource(R.string.video_preview))
            val v = video
            if (v != null) VideoPlayer(v, app.options.videoOnCellular) else Text(stringResource(R.string.no_video), color = Muted)

            if (item.levels.isNotEmpty()) {
                Section(stringResource(R.string.levels_n, item.levels.size))
                item.levels.forEachIndexed { i, l ->
                    Choice(selected = i == level, enabled = l.video != null, onClick = { level = i; video = l.video }) {
                        Text(
                            "${i + 1}", Modifier.size(28.dp).clip(CircleShape).background(if (i == level) Red else CardBg)
                                .padding(top = 4.dp),
                            color = Ink, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(l.name, color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(l.kind ?: stringResource(R.string.base_skin), color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        RpTag(if (i == 0) null else l.rp, base = i == 0)
                    }
                }
            }

            if (item.chromas.size > 1) {
                Section(stringResource(R.string.chroma))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item.chromas.forEachIndexed { i, c ->
                        val border by animateColorAsState(if (i == chroma) Red else Color.Transparent, label = "swatch")
                        NetImage(
                            c.swatch ?: c.icon,
                            Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(CardBg)
                                .border(2.dp, border, RoundedCornerShape(12.dp))
                                .clickable { chroma = i; c.video?.let { video = it } }
                                .padding(4.dp),
                        )
                    }
                }
                val c = item.chromas[chroma]
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, Modifier.weight(1f), color = Ink, maxLines = 2)
                    RpTag(c.rp, base = chroma == 0)
                }
                Text(stringResource(R.string.chroma_note), color = Muted, style = MaterialTheme.typography.bodySmall)
            }

            Section(stringResource(R.string.rp_needed))
            val levelRp = item.levels.drop(1).sumOf { it.rp ?: 0 }
            val chromaRp = item.chromas.drop(1).sumOf { it.rp ?: 0 }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardBg).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SumRow(stringResource(R.string.all_levels), levelRp)
                SumRow(stringResource(R.string.all_chromas), chromaRp)
                SumRow(stringResource(R.string.total), levelRp + chromaRp, strong = true)
                if (item.rpEstimated) {
                    Text(
                        stringResource(R.string.rp_estimated),
                        color = Muted, style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (walletRp != null) {
                    val short = levelRp + chromaRp - walletRp
                    Text(
                        if (short > 0) stringResource(R.string.rp_short, fmt(walletRp), fmt(short)) else stringResource(R.string.rp_enough, fmt(walletRp)),
                        color = if (short > 0) Red else Color(0xFF4FD1C5), style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(32.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(24.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(4.dp, 18.dp).background(Red))
        Spacer(Modifier.width(8.dp))
        Text(title.uppercase(), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun Choice(selected: Boolean, enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val border by animateColorAsState(if (selected) Red else Color.Transparent, tween(250), label = "choice")
    val bg by animateColorAsState(if (selected) Red.copy(alpha = 0.12f) else CardBg, tween(250), label = "choiceBg")
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp)).background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(enabled, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun RpTag(rp: Int?, base: Boolean) {
    Text(
        when {
            base -> stringResource(R.string.included)
            rp == null -> "-"
            else -> "${fmt(rp)} RP"
        },
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (base) Color.Transparent else Color(0x334FD1C5))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        color = if (base) Muted else Color(0xFF4FD1C5), fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
private fun SumRow(label: String, rp: Int, strong: Boolean = false) {
    Row {
        Text(label, Modifier.weight(1f), color = if (strong) Ink else Muted, fontWeight = if (strong) FontWeight.Bold else null)
        Text("${fmt(rp)} RP", color = if (strong) Red else Ink, fontWeight = FontWeight.Bold)
    }
}

/** Plays a skin video from the disk cache, downloading it first; on mobile data only if the settings allow it. */
@Composable
private fun VideoPlayer(url: String, allowCellular: Boolean) {
    val ctx = LocalContext.current.applicationContext
    var file by remember(url) { mutableStateOf<java.io.File?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    // Asked once per video: cached ones and Wi-Fi play straight away.
    var go by remember(url) { mutableStateOf(allowCellular || DiskCache.file(ctx, "video", url, ".mp4").length() > 0 || !onCellular(ctx)) }
    LaunchedEffect(url, go) {
        if (!go) return@LaunchedEffect
        file = withContext(Dispatchers.IO) { runCatching { DiskCache.fetch(ctx, "video", url, ".mp4") }.getOrNull() }
        failed = file == null
    }
    var ready by remember(url) { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(14.dp)).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val f = file
        when {
            !go -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                Text(stringResource(R.string.video_cellular_off), color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                TextButton({ go = true }) { Text(stringResource(R.string.video_play_once), color = Red, fontWeight = FontWeight.Bold) }
            }
            failed -> Text(stringResource(R.string.video_failed), color = Muted)
            f != null -> key(f.path) {
                AndroidView(
                    factory = { c ->
                        VideoView(c).apply {
                            setOnPreparedListener { mp -> mp.isLooping = true; ready = true; start() }
                            setOnErrorListener { _, _, _ -> ready = true; true }
                            setVideoPath(f.path)
                        }
                    },
                    onRelease = { it.stopPlayback() },
                )
            }
        }
        if (go && !failed && !ready) CircularProgressIndicator(color = Red, strokeWidth = 3.dp)
    }
}
