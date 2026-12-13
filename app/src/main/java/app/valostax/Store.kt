package app.valostax

import android.os.SystemClock
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun StoreTab(app: AppState, ui: UiState, sh: Shared, open: Open) {
    Column(Modifier.fillMaxSize()) {
        SubTabs(ui.storePager, listOf(stringResource(R.string.daily), stringResource(R.string.bundles), stringResource(R.string.night_market)))
        Loaded(app.store, app) { store ->
            HorizontalPager(ui.storePager, Modifier.fillMaxSize()) { page ->
                when (page) {
                    0 -> StoreList {
                        item { Countdown(stringResource(R.string.refresh_in), store.dailySecs, store.fetchedAt) }
                        itemsIndexed(store.daily, key = { i, it -> "daily-$i-${it.uuid}" }) { i, item ->
                            val key = "daily-$i-${item.uuid}"
                            ItemCard(item, key, i, night = false, sh, animateIn = app.seenOnce(key)) { open(key, item) }
                        }
                    }
                    1 -> StoreList {
                        if (store.bundles.isEmpty()) item { Empty(stringResource(R.string.no_bundles)) }
                        itemsIndexed(store.bundles, key = { i, b -> "bundle-$i-${b.name}" }) { i, b -> BundleCard(b, i, store.fetchedAt, sh, open) }
                    }
                    else -> NightMarket(app, store, sh, open)
                }
            }
        }
    }
}

@Composable
private fun StoreList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
fun Empty(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(top = 48.dp, start = 24.dp, end = 24.dp), color = Muted, textAlign = TextAlign.Center)
}

// ───────────────────────────── night market ─────────────────────────────

@Composable
private fun NightMarket(app: AppState, store: Store, sh: Shared, open: Open) {
    val scope = rememberCoroutineScope()
    val keyOf = { i: Int, item: Item -> item.offerId ?: "night-$i-${item.uuid}" }
    val hidden = store.night.withIndex().filter { (i, item) -> keyOf(i, item) !in app.revealed }
    StoreList {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { store.nightSecs?.let { Countdown(stringResource(R.string.night_closes_in), it, store.fetchedAt) } }
                if (hidden.isNotEmpty()) {
                    TextButton({
                        // One after another, like the game's reveal.
                        scope.launch { for ((i, item) in hidden) { app.reveal(keyOf(i, item)); delay(260) } }
                    }) { Text(stringResource(R.string.reveal_all), color = Red, fontWeight = FontWeight.Bold) }
                }
            }
        }
        if (store.night.isEmpty()) item { Empty(stringResource(R.string.night_closed)) }
        itemsIndexed(store.night, key = { i, it -> "night-$i-${it.uuid}" }) { i, item ->
            val key = keyOf(i, item)
            FlipCard(item, "night-$i-${item.uuid}", i, sh, revealed = key in app.revealed, onReveal = { app.reveal(key) }) {
                open("night-$i-${item.uuid}", item)
            }
        }
    }
}

private class Spark(val angle: Float, val speed: Float, val size: Float, val tone: Int, val spin: Float)

/**
 * A night-market card that starts face down in its rarity colour. A tap charges it (a shake that grows with
 * rarity), flips it, and bursts: flash, light rays, a shockwave and sparks. Exclusive and Ultra keep a glowing rim.
 */
@Composable
private fun FlipCard(item: Item, key: String, index: Int, sh: Shared, revealed: Boolean, onReveal: () -> Unit, onOpen: () -> Unit) {
    val rank = tierRank(item.tier)
    val color = item.tierColor
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val shake = remember { Animatable(0f) }
    var charging by remember { mutableStateOf(false) }
    // Effects play only for a reveal seen on screen, not for cards opened on an earlier visit.
    var played by remember { mutableStateOf(revealed) }
    val burst = remember { Animatable(1f) }
    LaunchedEffect(revealed) {
        if (revealed && !played) {
            played = true
            delay(330) // the face turns into view about here
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            burst.snapTo(0f)
            burst.animateTo(1f, tween(1400 + rank * 200, easing = LinearEasing))
        }
    }
    val rot by animateFloatAsState(if (revealed) 180f else 0f, tween(800, easing = FastOutSlowInEasing), label = "flip")
    val front = rot > 90f
    val sparks = remember {
        val r = kotlin.random.Random(item.uuid.hashCode())
        List(16 + rank * 14) { Spark(r.nextFloat() * 2 * PI.toFloat(), 0.45f + r.nextFloat() * 0.75f, 2f + r.nextFloat() * (2f + rank), r.nextInt(3), r.nextFloat() * 6f - 3f) }
    }
    val t = burst.value
    Box {
        if (t < 1f) Rays(t, rank, color, Modifier.matchParentSize())
        Box(
            Modifier.graphicsLayer {
                rotationY = rot
                rotationZ = shake.value
                cameraDistance = 16 * density
                // A small lift at the middle of the turn, bigger for rarer cards.
                val pop = 1f + (0.05f + rank * 0.015f) * sin(rot / 180f * PI).toFloat()
                scaleX = pop
                scaleY = pop
            },
        ) {
            // The front is always laid out so both faces share one size; it is mirrored back while turned.
            ItemCard(
                item, key, index, night = true, sh, animateIn = false,
                modifier = Modifier.graphicsLayer { rotationY = 180f; alpha = if (front) 1f else 0f },
                onClick = onOpen,
            )
            if (!front) {
                CardBack(index, color, item.tierIcon, rank, charging, Modifier.matchParentSize().clickable(enabled = !charging) {
                    charging = true
                    scope.launch {
                        // The charge-up: a shake that grows with rarity.
                        val amp = 1.5f + rank
                        repeat(2 + rank) { i ->
                            val a = amp * (i + 1) / (2 + rank)
                            shake.animateTo(a, tween(45))
                            shake.animateTo(-a, tween(45))
                        }
                        shake.animateTo(0f, tween(60))
                        onReveal()
                    }
                })
            }
        }
        if (front && rank >= 4) Aura(color, rank, Modifier.matchParentSize())
        if (t < 1f) Burst(t, rank, color, sparks, Modifier.matchParentSize())
    }
}

/** Light rays turning behind the card. */
@Composable
private fun Rays(t: Float, rank: Int, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val c = center
        val reach = size.maxDimension * (0.7f + 0.15f * rank) * (0.6f + 0.4f * t)
        val fade = (if (t < 0.15f) t / 0.15f else 1f - (t - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val n = 6 + rank * 2
        val turn = t * 70f
        for (i in 0 until n) {
            val a = ((i * 360f / n) + turn) * PI.toFloat() / 180f
            val w = 0.09f
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(c.x, c.y)
                lineTo(c.x + reach * kotlin.math.cos(a - w), c.y + reach * sin(a - w))
                lineTo(c.x + reach * kotlin.math.cos(a + w), c.y + reach * sin(a + w))
                close()
            }
            drawPath(path, Brush.radialGradient(listOf(color.copy(alpha = 0.55f * fade), Color.Transparent), c, reach))
        }
    }
}

/** Flash, shockwave rings and sparks over the card. */
@Composable
private fun Burst(t: Float, rank: Int, color: Color, sparks: List<Spark>, modifier: Modifier) {
    Canvas(modifier) {
        val c = center
        val r = 18.dp.toPx()
        // Flash: a white-hot blink that cools into the tier colour.
        if (t < 0.3f) {
            val f = 1f - t / 0.3f
            drawRoundRect(
                Brush.radialGradient(listOf(Color.White.copy(alpha = 0.9f * f), color.copy(alpha = 0.6f * f), Color.Transparent), c, size.maxDimension * 0.7f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
            )
        }
        // Shockwave rings.
        val rings = if (rank >= 3) 2 else 1
        for (k in 0 until rings) {
            val p = ((t - k * 0.12f) / 0.6f).coerceIn(0f, 1f)
            if (p <= 0f || p >= 1f) continue
            val ease = 1f - (1f - p) * (1f - p)
            drawCircle(
                color.copy(alpha = (1f - p) * 0.8f), radius = size.maxDimension * (0.15f + 0.75f * ease), center = c,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = (10f - 8f * p).dp.toPx()),
            )
        }
        // Sparks fly out, slow down, and fall a little.
        val tones = listOf(color, Color.White, Color(0xFFFFD27A))
        val ease = 1f - (1f - t) * (1f - t) * (1f - t)
        sparks.forEach { s ->
            val d = size.maxDimension * 0.75f * s.speed * ease
            val x = c.x + d * kotlin.math.cos(s.angle)
            val y = c.y + d * sin(s.angle) * 0.75f + t * t * 60.dp.toPx()
            val a = (1f - t).coerceIn(0f, 1f)
            val sz = s.size.dp.toPx() * (1f - 0.5f * t)
            val tone = tones[s.tone].copy(alpha = a)
            if (rank >= 4 && s.tone != 0) {
                // A four-point twinkle for the top tiers.
                val arm = sz * 1.8f
                val rot = s.spin * t
                for (j in 0 until 2) {
                    val ang = rot + j * PI.toFloat() / 2
                    val dx = arm * kotlin.math.cos(ang)
                    val dy = arm * sin(ang)
                    drawLine(tone, Offset(x - dx, y - dy), Offset(x + dx, y + dy), sz / 2.5f)
                }
            } else {
                drawCircle(tone, sz / 2, Offset(x, y))
            }
        }
    }
}

/** The lasting glow round an opened Exclusive or Ultra card. */
@Composable
private fun Aura(color: Color, rank: Int, modifier: Modifier) {
    val spin by rememberInfiniteTransition(label = "aura").animateFloat(0f, 360f, infiniteRepeatable(tween(if (rank >= 5) 2200 else 3200, easing = LinearEasing)), label = "aura")
    Canvas(modifier) {
        val w = 3.dp.toPx()
        val r = 18.dp.toPx()
        val outer = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size), androidx.compose.ui.geometry.CornerRadius(r)))
        }
        val inner = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(Offset(w, w), androidx.compose.ui.geometry.Size(size.width - 2 * w, size.height - 2 * w)), androidx.compose.ui.geometry.CornerRadius(r - w)))
        }
        val ring = androidx.compose.ui.graphics.Path().apply { op(outer, inner, androidx.compose.ui.graphics.PathOperation.Difference) }
        // A bright arc runs round the rim: a turning sweep gradient seen only through the ring.
        val brush = Brush.sweepGradient(listOf(Color.Transparent, color, Color.White, color, Color.Transparent, Color.Transparent, Color.Transparent), center)
        clipPath(ring) {
            rotate(spin) { drawCircle(brush, size.maxDimension, center) }
        }
    }
}

@Composable
private fun CardBack(index: Int, color: Color, tierIcon: String?, rank: Int, charging: Boolean, modifier: Modifier) {
    val loop = rememberInfiniteTransition(label = "back")
    val glow by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, delayMillis = index * 180, easing = LinearEasing)), label = "sheen")
    val pulse by loop.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val shape = RoundedCornerShape(18.dp)
    val heat = if (charging) 1f else pulse
    Box(
        modifier
            .drawBehind {
                // A soft halo in the tier colour, breathing.
                for (i in 1..4) {
                    val grow = i * 3.dp.toPx() * heat
                    drawRoundRect(
                        color.copy(alpha = 0.10f * heat * (5 - i) / 4f * (0.6f + rank * 0.1f)),
                        topLeft = Offset(-grow, -grow), size = androidx.compose.ui.geometry.Size(size.width + 2 * grow, size.height + 2 * grow),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx() + grow),
                    )
                }
            }
            .clip(shape)
            .background(Brush.linearGradient(listOf(color.copy(alpha = 0.45f), Color(0xFF0E0B10), color.copy(alpha = 0.3f))))
            .border(1.5.dp, color.copy(alpha = 0.5f + 0.5f * heat), shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            // Diagonal stripes, and a sheen sweeping across them.
            val step = 26.dp.toPx()
            var x = -size.height
            while (x < size.width) {
                drawLine(color.copy(alpha = 0.10f), Offset(x, size.height), Offset(x + size.height, 0f), 2.dp.toPx())
                x += step
            }
            val sweep = -size.width + glow * size.width * 3
            drawRect(Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.16f), Color.Transparent), Offset(sweep, 0f), Offset(sweep + size.width / 2, size.height)))
        }
        NetImage(tierIcon, Modifier.align(Alignment.TopStart).padding(14.dp).size(22.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("?", Modifier.scale(1f + 0.08f * heat), color = color, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Black)
            Text(stringResource(R.string.tap_to_reveal), color = Ink.copy(alpha = 0.85f), fontWeight = FontWeight.Bold)
        }
    }
}

// ───────────────────────────── bundles ─────────────────────────────

@Composable
private fun BundleCard(b: Bundle, index: Int, fetchedAt: Long, sh: Shared, open: Open) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(CardBg).border(1.dp, Red.copy(alpha = 0.35f), shape)) {
        Box {
            NetImage(b.icon, Modifier.fillMaxWidth().aspectRatio(16 / 9f), ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, CardBg))))
            Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                Text(b.name, color = Ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (b.baseVp != null && b.baseVp != b.vp) {
                        Text(fmt(b.baseVp), color = Muted, textDecoration = TextDecoration.LineThrough, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(fmt(b.vp), color = Red, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                    Text(" VP", color = Red, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
        }
        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            b.secs?.let { Countdown(stringResource(R.string.time_left), it, fetchedAt) }
            b.items.withIndex().chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (i, item) ->
                        val key = "bundle-$index-$i-${item.uuid}"
                        MiniCard(item, key, sh, Modifier.weight(1f)) { open(key, item) }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** A small tile: picture, name and price. Used in bundles. */
@Composable
private fun MiniCard(item: Item, key: String, sh: Shared, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.clip(shape).background(Bg).border(1.dp, item.tierColor.copy(alpha = if (item.isSkin) 0.4f else 0.1f), shape)
            .clickable(enabled = item.isSkin, onClick = onClick).padding(10.dp),
    ) {
        NetImage(item.icon, Modifier.fillMaxWidth().height(56.dp).then(if (item.isSkin) Modifier.shared(sh, "img-$key") else Modifier))
        Spacer(Modifier.height(6.dp))
        Text(item.name, color = Ink, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${fmt(item.nightVp ?: item.vp)} VP", color = Red, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
    }
}

// ───────────────────────────── shared pieces ─────────────────────────────

@Composable
fun Countdown(label: String, secs: Long, fetchedAt: Long) {
    val left by produceState(secs) {
        while (true) {
            value = (secs - (SystemClock.elapsedRealtime() - fetchedAt) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    val d = left / 86400
    val text = (if (d > 0) stringResource(R.string.days_n, d) + " " else "") + "%02d:%02d:%02d".format(left % 86400 / 3600, left % 3600 / 60, left % 60)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(6.dp))
        Text(text, color = Red, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun ItemCard(
    item: Item, key: String, index: Int, night: Boolean, sh: Shared, animateIn: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val appear = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(Unit) {
        delay(index * 90L)
        appear.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "press")
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = appear.value
                translationY = (1 - appear.value) * 80.dp.toPx()
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(Brush.linearGradient(listOf(item.tierColor.copy(alpha = 0.32f), CardBg, CardBg)))
            .border(1.dp, item.tierColor.copy(alpha = 0.45f), shape)
            .clickable(interaction, ripple(color = Red)) { onClick() }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NetImage(item.tierIcon, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(item.tier.orEmpty(), color = item.tierColor, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (night && item.discount != null) {
                Text(
                    "-${item.discount}%",
                    Modifier.clip(RoundedCornerShape(6.dp)).background(Red).padding(horizontal = 8.dp, vertical = 2.dp),
                    color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        NetImage(item.icon, Modifier.fillMaxWidth().height(110.dp).padding(vertical = 10.dp).shared(sh, "img-$key"))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                item.name, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Price(item, night)
        }
    }
}

@Composable
fun Price(item: Item, night: Boolean) {
    if (item.vp == null && item.nightVp == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (night && item.nightVp != null && item.nightVp != item.vp) {
            Text(fmt(item.vp), color = Muted, textDecoration = TextDecoration.LineThrough, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.width(6.dp))
            Text(fmt(item.nightVp), color = Red, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
        } else {
            Text(fmt(item.vp), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(4.dp))
        Text("VP", color = Red, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
    }
}
