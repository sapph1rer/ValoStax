package app.valostax

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun currencyIcon(uuid: String) = "https://media.valorant-api.com/currencies/$uuid/displayicon.png"

@Composable
fun ProfileTab(app: AppState, onLogout: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    BackHandler(page != 0) { page = 0 }
    AnimatedContent(
        page,
        transitionSpec = {
            val dir = if (targetState > initialState) 1 else -1
            (slideInHorizontally(tween(300)) { it / 4 * dir } + fadeIn(tween(300))) togetherWith (slideOutHorizontally(tween(300)) { -it / 4 * dir } + fadeOut(tween(200)))
        },
        label = "profilePage",
    ) { p ->
        if (p == 0) ProfileHome(app, onLogout) { page = 1 } else NotificationSettings(app) { page = 0 }
    }
}

@Composable
private fun ProfileHome(app: AppState, onLogout: () -> Unit, openNotifications: () -> Unit) {
    val ctx = LocalContext.current
    var cacheTick by remember { mutableIntStateOf(0) }
    val imgSize = remember(cacheTick) { DiskCache.size(ctx, "img") }
    val videoSize = remember(cacheTick) { VideoCache.size(ctx) }
    var askLang by remember { mutableStateOf(false) }
    val o = app.options
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Loaded(app.profile, app) { ProfileCard(it) }
        MatchesSection(app)
        CollectionSection(app)

        GroupTitle(stringResource(R.string.settings))
        Group {
            NavRow(
                Icons.Filled.Notifications, stringResource(R.string.notifications),
                stringResource(if (o.anyNotification) R.string.on else R.string.off), openNotifications,
            )
            SwitchRow(
                Icons.Filled.SignalCellularAlt, stringResource(R.string.video_cellular), stringResource(R.string.video_cellular_sub),
                o.videoOnCellular,
            ) { o.set("video.cellular", it) }
            NavRow(Icons.Filled.Language, stringResource(R.string.language), languageName(ctx.getSharedPreferences(PREFS, 0).getString("lang", "").orEmpty())) { askLang = true }
        }

        GroupTitle(stringResource(R.string.storage))
        Group {
            CacheRow(Icons.Filled.Image, stringResource(R.string.cache_images), imgSize) { DiskCache.clear(ctx, "img"); cacheTick++ }
            CacheRow(Icons.Filled.Movie, stringResource(R.string.cache_videos), videoSize, stringResource(R.string.cache_videos_sub, megabytes(videoSize), megabytes(VideoCache.MAX_BYTES))) {
                VideoCache.clear(ctx); cacheTick++
            }
        }

        Spacer(Modifier.height(20.dp))
        OutlinedButton(
            onLogout, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Red.copy(alpha = 0.6f)),
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, null, tint = Red)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.logout), color = Red, fontWeight = FontWeight.Bold)
        }
        val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?" }
        Text(
            stringResource(R.string.version, version), Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp),
            color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
        )
    }
    if (askLang) LanguageDialog { askLang = false }
}

@Composable
private fun languageName(tag: String) = when (tag) {
    "" -> stringResource(R.string.lang_system)
    "en" -> "English"
    "es" -> "Español"
    "ru" -> "Русский"
    "th" -> "ไทย"
    else -> tag
}

@Composable
private fun LanguageDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val current = ctx.getSharedPreferences(PREFS, 0).getString("lang", "").orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        title = { Text(stringResource(R.string.language), color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                LANGUAGES.forEach { tag ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                            // "resume" brings the rebuilt screen back to these settings.
                            ctx.getSharedPreferences(PREFS, 0).edit().putString("lang", tag).putBoolean("resume", tag != current).commit()
                            onDismiss()
                            // Rebuilds the screen in the new language.
                            if (tag != current) (ctx as? Activity)?.recreate()
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(tag == current, null, colors = RadioButtonDefaults.colors(selectedColor = Red))
                        Spacer(Modifier.width(8.dp))
                        Text(languageName(tag), color = Ink)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = Ink) } },
    )
}

@Composable
private fun ProfileCard(p: Profile) {
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(CardBg).border(1.dp, Muted.copy(alpha = 0.3f), shape)) {
        Box(Modifier.fillMaxWidth().height(90.dp)) {
            NetImage(p.card.wide, Modifier.fillMaxSize(), ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, CardBg))))
        }
        Row(Modifier.padding(horizontal = 16.dp).offset(y = (-28).dp), verticalAlignment = Alignment.Bottom) {
            NetImage(p.card.icon, Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)).border(2.dp, CardBg, RoundedCornerShape(14.dp)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.region, p.region) + (p.level?.let { " · " + stringResource(R.string.level_n, it) } ?: ""),
                    color = Muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).offset(y = (-12).dp)) {
            p.title?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                NetImage(p.rankIcon, Modifier.size(40.dp))
                Spacer(Modifier.width(10.dp))
                Text(p.rank ?: "UNRANKED", color = p.rankColor, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(8.dp))
                p.rr?.let { Text("$it RR", color = Muted) }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Money("VP", currencyIcon("85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741"), p.vp)
                Money("RP", currencyIcon("e59aa87c-4cbf-517a-5983-6e81511be9b7"), p.rp)
                Money("KC", currencyIcon("85ca954a-41f2-ce94-9b45-8ca3dd39a00d"), p.kc)
            }
        }
    }
}

@Composable
private fun Money(label: String, icon: String, amount: Int?) {
    Column {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            NetImage(icon, Modifier.size(18.dp).clip(CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(fmt(amount), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
        }
    }
}

// ───────────────────────────── notifications page ─────────────────────────────

@Composable
private fun NotificationSettings(app: AppState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val o = app.options
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(Notifier.allowed(ctx)) }
    var result by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    fun set(key: String, value: Boolean) {
        o.set(key, value)
        if (value && !allowed && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        Notifier.schedule(ctx, o.anyNotification)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Ink) }
            Text(stringResource(R.string.notifications), color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
        }
        if (!allowed && o.anyNotification) {
            Text(
                stringResource(R.string.n_permission_off), Modifier.padding(vertical = 8.dp).clip(RoundedCornerShape(12.dp))
                    .background(Red.copy(alpha = 0.15f)).padding(12.dp),
                color = Red, style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        Group {
            SwitchRow(Icons.Filled.Storefront, stringResource(R.string.n_daily), stringResource(R.string.n_daily_sub), o.notifyDaily) { set("n.daily", it) }
            SwitchRow(Icons.Filled.Favorite, stringResource(R.string.n_wish), stringResource(R.string.n_wish_sub), o.notifyWishlist) { set("n.wish", it) }
            SwitchRow(Icons.Filled.NightsStay, stringResource(R.string.n_night), stringResource(R.string.n_night_sub), o.notifyNight) { set("n.night", it) }
            SwitchRow(
                Icons.Filled.AutoAwesome, stringResource(R.string.n_premium), stringResource(R.string.n_premium_sub),
                o.nightPremiumOnly, enabled = o.notifyNight,
            ) { set("n.premium", it) }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            {
                checking = true
                scope.launch {
                    result = withContext(Dispatchers.IO) {
                        runCatching { Notifier.check(ctx, force = true) }.fold(
                            { n -> ctx.getString(if (n > 0) R.string.n_test_sent else R.string.n_test_none, n) },
                            { e -> e.message ?: e.toString() },
                        )
                    }
                    checking = false
                }
            },
            Modifier.fillMaxWidth(), enabled = !checking && o.anyNotification, shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Red),
        ) {
            if (checking) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
            else Text(stringResource(R.string.n_test), fontWeight = FontWeight.Bold)
        }
        result?.let { Text(it, Modifier.padding(top = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall) }
        Text(stringResource(R.string.n_note), Modifier.padding(top = 16.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

// ───────────────────────────── rows ─────────────────────────────

@Composable
fun GroupTitle(text: String) {
    Text(text, Modifier.padding(top = 22.dp, bottom = 8.dp, start = 4.dp), color = Muted, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardBg), content = content)
}

@Composable
private fun RowShell(icon: ImageVector, onClick: (() -> Unit)?, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(enabled, onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (enabled) Red else Muted.copy(alpha = 0.4f))
        Spacer(Modifier.width(14.dp))
        content()
    }
}

@Composable
private fun NavRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) = RowShell(icon, onClick) {
    Text(title, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold)
    Text(value, color = Muted, style = MaterialTheme.typography.bodySmall)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted)
}

@Composable
private fun SwitchRow(
    icon: ImageVector, title: String, sub: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) = RowShell(icon, { onChange(!on) }, enabled) {
    Column(Modifier.weight(1f)) {
        Text(title, color = if (enabled) Ink else Muted, fontWeight = FontWeight.SemiBold)
        Text(sub, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.width(8.dp))
    Switch(
        on, onChange, enabled = enabled,
        colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = Color.White, uncheckedTrackColor = Bg, uncheckedBorderColor = Muted),
    )
}

@Composable
private fun CacheRow(icon: ImageVector, title: String, bytes: Long, sub: String = megabytes(bytes), onClear: () -> Unit) = RowShell(icon, null) {
    Column(Modifier.weight(1f)) {
        Text(title, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(sub, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    TextButton(onClear, enabled = bytes > 0) { Text(stringResource(R.string.clear), color = if (bytes > 0) Red else Muted, fontWeight = FontWeight.Bold) }
}
