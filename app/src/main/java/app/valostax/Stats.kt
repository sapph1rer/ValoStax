package app.valostax

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val Win = Color(0xFF3DD6A0)

/** Usual shop price of a tier; knives cost double. shortcut: Riot's price list is gone (see build_item), so this is the standard rate, not what each skin cost. */
fun standardVp(it: Item): Int {
    val base = when (it.tier) {
        "Select" -> 875
        "Deluxe" -> 1275
        "Premium" -> 1775
        "Exclusive" -> 2175
        "Ultra" -> 2475
        else -> 0
    }
    return if (it.weapon == "Melee") base * 2 else base
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardBg).padding(16.dp), content = content)

/** A section that loads its own data: a small spinner while empty, nothing if it failed (the rest of the page still works). */
@Composable
private fun <T> Section(app: AppState, vararg remotes: Remote<*>, title: String, value: () -> T?, content: @Composable (T) -> Unit) {
    remotes.forEach { r -> LaunchedEffect(r) { r.load(onExpired = app.onExpired) } }
    if (remotes.any { it.error != null }) return
    GroupTitle(title)
    val v = value()
    if (v == null) Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), color = Red, strokeWidth = 2.dp)
    } else content(v)
}

@Composable
fun CollectionSection(app: AppState) = Section(
    app, app.owned, app.allSkins, title = stringResource(R.string.collection),
    value = { app.owned.value?.let { o -> app.allSkins.value?.let { all -> o to all } } },
) { (owned, all) ->
    val mine = remember(owned, all) { all.filter { it.uuid in owned } }
    val tiers = remember(mine) { mine.filter { it.tier != null }.groupBy { it.tier }.toList().sortedByDescending { tierRank(it.first) } }
    Panel {
        Row {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.skins_owned), color = Muted, style = MaterialTheme.typography.labelMedium)
                Text("${fmt(mine.size)} / ${fmt(all.size)}", color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(stringResource(R.string.est_value), color = Muted, style = MaterialTheme.typography.labelMedium)
                Text("≈ ${fmt(mine.sumOf(::standardVp))} VP", color = Red, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
            }
        }
        Spacer(Modifier.height(14.dp))
        val most = tiers.maxOfOrNull { it.second.size } ?: 1
        tiers.forEach { (tier, items) ->
            val first = items.first()
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                NetImage(first.tierIcon, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(tier.orEmpty(), Modifier.width(78.dp), color = Ink, style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Bg)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(items.size / most.toFloat()).clip(RoundedCornerShape(4.dp)).background(first.tierColor))
                }
                Text(fmt(items.size), Modifier.width(40.dp), color = Ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        Text(stringResource(R.string.est_value_note), Modifier.padding(top = 8.dp), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun MatchesSection(app: AppState) = Section(app, app.matches, title = stringResource(R.string.matches), value = { app.matches.value }) { m ->
    if (m.rr.size >= 2) {
        Panel {
            val net = m.rr.last() - m.rr.first()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.rr_trend, m.rr.size), Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelMedium)
                Text((if (net >= 0) "+" else "") + "$net RR", color = if (net >= 0) Win else Red, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.height(10.dp))
            RrChart(m.rr, Modifier.fillMaxWidth().height(90.dp))
        }
        Spacer(Modifier.height(10.dp))
    }
    if (m.list.isEmpty()) Text(stringResource(R.string.no_matches), color = Muted)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { m.list.forEach { MatchRow(it) } }
}

@Composable
private fun RrChart(points: List<Int>, modifier: Modifier) = Canvas(modifier) {
    val lo = points.min() - 10f
    val span = (points.max() + 10f - lo).coerceAtLeast(1f)
    val at = { i: Int -> Offset(size.width * i / (points.size - 1), size.height * (1 - (points[i] - lo) / span)) }
    val line = Path().apply { points.indices.forEach { i -> at(i).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
    val fill = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
    drawPath(fill, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Red.copy(alpha = 0.35f), Color.Transparent)))
    drawPath(line, Red, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    points.indices.forEach { drawCircle(if (it == points.lastIndex) Ink else Red, 3.dp.toPx(), at(it)) }
}

private fun queueName(q: String) = when (q) {
    "competitive" -> "Competitive"
    "unrated" -> "Unrated"
    "swiftplay" -> "Swiftplay"
    "spikerush" -> "Spike Rush"
    "deathmatch" -> "Deathmatch"
    "hurm" -> "Team Deathmatch"
    "ggteam" -> "Escalation"
    "premier" -> "Premier"
    "" -> "Custom"
    else -> q.replaceFirstChar { it.uppercase() }
}

@Composable
private fun MatchRow(m: Match) {
    val accent = when {
        m.us == null || m.draw -> Muted
        m.won -> Win
        else -> Red
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(14.dp)).background(CardBg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
        Box(Modifier.size(width = 76.dp, height = 60.dp)) {
            NetImage(m.mapIcon, Modifier.fillMaxSize(), ContentScale.Crop)
            NetImage(m.agentIcon, Modifier.size(40.dp).align(Alignment.Center).clip(RoundedCornerShape(8.dp)))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(m.map ?: "?", color = Ink, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val ago = DateUtils.getRelativeTimeSpanString(m.start, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            Text("${queueName(m.queue)} · $ago", color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${m.kills} / ${m.deaths} / ${m.assists}", color = Ink, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.padding(end = 14.dp), horizontalAlignment = Alignment.End) {
            if (m.us != null && m.them != null) Text("${m.us}–${m.them}", color = accent, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
            m.rrDelta?.let { Text((if (it >= 0) "+" else "") + "$it RR", color = if (it >= 0) Win else Red, style = MaterialTheme.typography.labelMedium) }
        }
    }
}
