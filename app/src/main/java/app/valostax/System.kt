package app.valostax

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.webkit.CookieManager
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.concurrent.thread

// ───────────────────────────── language ─────────────────────────────

/** "" follows the phone. */
val LANGUAGES = listOf("", "en", "es", "ru", "th")

/** This context with the language chosen in the app's settings, if any. */
fun Context.localized(): Context {
    val tag = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", "").orEmpty()
    if (tag.isEmpty()) return this
    val cfg = Configuration(resources.configuration)
    cfg.setLocale(Locale.forLanguageTag(tag))
    return createConfigurationContext(cfg)
}

// ───────────────────────────── session ─────────────────────────────

/** Riot tokens last about an hour; this renews one from the WebView's saved cookies instead of showing the login page again. */
object RiotSession {
    private var renewedAt = 0L

    /** Blocking. False when there is no saved Riot session (signed out, or "stay signed in" was not ticked). */
    @Synchronized
    fun renew(): Boolean {
        // Every tab expires at once; one renewal serves them all.
        if (renewedAt != 0L && android.os.SystemClock.elapsedRealtime() - renewedAt < 60_000) return true
        val cookies = CookieManager.getInstance().getCookie("https://auth.riotgames.com") ?: return false
        return runCatching { parse(Core.reauth(cookies)) }.isSuccess.also { if (it) renewedAt = android.os.SystemClock.elapsedRealtime() }
    }
}

/** Runs a core call; on an expired token, renews the session once and tries again. */
fun <T> renewing(f: () -> T): T = try {
    f()
} catch (e: CoreError) {
    if (e.expired && RiotSession.renew()) f() else throw e
}

// ───────────────────────────── updates ─────────────────────────────

/** Checks GitHub Releases for a newer version; the APK itself downloads in the browser. */
object Updates {
    private const val REPO = "https://github.com/sapph1rer/ValoStax/"
    data class Release(val version: String, val notes: String, val url: String)

    /** Blocking. Null when up to date, offline, or the answer looks wrong. */
    fun latest(current: String): Release? {
        val conn = (URL("https://api.github.com/repos/sapph1rer/ValoStax/releases/latest").openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        val o = try {
            org.json.JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
        val tag = o.optString("tag_name").removePrefix("v")
        if (!newer(tag, current)) return null
        val apk = o.optJSONArray("assets").map { it }.firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url")
        // Only ever send the user to this repository.
        val url = (apk ?: o.optString("html_url")).takeIf { it.startsWith(REPO) } ?: return null
        return Release(tag, o.optString("body"), url)
    }

    /** "0.10.0" > "0.9.1"; anything after a "-" is ignored. */
    fun newer(a: String, b: String): Boolean {
        val x = a.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c > 0
        }
        return false
    }
}

// ───────────────────────────── disk cache ─────────────────────────────

object DiskCache {
    /** Where skin pictures and videos come from; nothing else is downloaded. */
    private val TRUSTED = listOf("valorant-api.com", "riotcdn.net", "riotgames.com")
    private const val MAX_BYTES = 80L * 1024 * 1024

    fun trusted(url: String) = runCatching { URL(url) }.getOrNull()
        ?.let { u -> u.protocol == "https" && TRUSTED.any { u.host == it || u.host.endsWith(".$it") } } == true

    private fun name(url: String) = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
    fun dir(ctx: Context, kind: String) = File(ctx.cacheDir, kind).apply { mkdirs() }
    fun file(ctx: Context, kind: String, url: String, ext: String = "") = File(dir(ctx, kind), name(url) + ext)

    /** The cached copy of a URL, downloading it first if needed. Blocking. */
    fun fetch(ctx: Context, kind: String, url: String, ext: String = ""): File {
        val f = file(ctx, kind, url, ext)
        if (f.length() > 0) return f
        // Write to a temp file first so a cut download is never mistaken for a cached one.
        val tmp = File(f.path + ".part")
        val u = URL(url)
        require(trusted(url)) { "untrusted media host: ${u.host}" }
        val conn = (u.openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }
        try {
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    // Caps one file so a bad response can't fill the phone.
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf).takeIf { it > 0 } ?: break
                        total += n
                        check(total <= MAX_BYTES) { "media file too large" }
                        out.write(buf, 0, n)
                    }
                }
            }
            tmp.renameTo(f)
        } finally {
            conn.disconnect()
            tmp.delete()
        }
        return f
    }

    fun size(ctx: Context, kind: String) = dir(ctx, kind).listFiles().orEmpty().sumOf { it.length() }
    fun clear(ctx: Context, kind: String) = dir(ctx, kind).listFiles().orEmpty().forEach { it.delete() }
}

/**
 * Skin videos: streamed while they download, kept in a capped cache (least recently watched go first).
 * Replaces the 0.5 cache, which downloaded whole files before playing and never shrank.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VideoCache {
    const val MAX_BYTES = 150L * 1024 * 1024
    private var cache: androidx.media3.datasource.cache.SimpleCache? = null

    @Synchronized
    private fun get(ctx: Context) = cache ?: androidx.media3.datasource.cache.SimpleCache(
        File(ctx.cacheDir, "media"),
        androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(MAX_BYTES),
        androidx.media3.database.StandaloneDatabaseProvider(ctx),
    ).also {
        cache = it
        File(ctx.cacheDir, "video").deleteRecursively()
    }

    fun size(ctx: Context) = get(ctx.applicationContext).cacheSpace
    fun clear(ctx: Context) = get(ctx.applicationContext).let { c -> c.keys.toList().forEach(c::removeResource) }

    /** Whole video already on the phone, so it plays without mobile data. */
    fun complete(ctx: Context, url: String): Boolean {
        val c = get(ctx.applicationContext)
        val len = androidx.media3.datasource.cache.ContentMetadata.getContentLength(c.getContentMetadata(url))
        return len > 0 && c.getCachedBytes(url, 0, len) >= len
    }

    /** A looping player for one video, reading through the cache. */
    fun player(ctx: Context, url: String): androidx.media3.exoplayer.ExoPlayer {
        val net = androidx.media3.datasource.DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val source = androidx.media3.datasource.cache.CacheDataSource.Factory().setCache(get(ctx.applicationContext)).setUpstreamDataSourceFactory(net)
        // Start after 0.5 s of video instead of the default 2.5 s: skin clips are short and the first frame matters most.
        val buffer = androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 30_000, 500, 1_000).build()
        return androidx.media3.exoplayer.ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(source))
            .setLoadControl(buffer)
            .build()
            .apply {
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                playWhenReady = true
                prepare()
            }
    }
}

fun megabytes(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

fun onCellular(ctx: Context): Boolean {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
}

// ───────────────────────────── notifications ─────────────────────────────

private const val CH_DAILY = "daily"
private const val CH_WISH = "wishlist"
private const val CH_NIGHT = "night"
private const val JOB_ID = 1
private val PREMIUM_UP = setOf("Premium", "Exclusive", "Ultra")

object Notifier {
    /** Runs the background check every few hours while any notification is on. */
    fun schedule(ctx: Context, on: Boolean) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (!on) return js.cancel(JOB_ID)
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(ctx, CheckJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                // shortcut: polls every 3 h instead of firing right at the 00:00 UTC reset; good enough to catch each shop once.
                .setPeriodic(3 * 60 * 60 * 1000L)
                .setPersisted(true)
                .build(),
        )
    }

    fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * Logs in from the saved cookies, reads the shop, and posts what the settings ask for. Blocking.
     * [force] ignores "already told the user today", for the settings page's test button.
     * Returns how many notifications were posted.
     */
    fun check(base: Context, force: Boolean = false): Int {
        val ctx = base.localized()
        val prefs = Prefs(ctx)
        val s = Settings(prefs)
        if (!s.anyNotification || !allowed(ctx)) return 0
        val cookies = CookieManager.getInstance().getCookie("https://auth.riotgames.com") ?: return 0
        parse(Core.reauth(cookies))
        val o = parse(Core.store())
        prefs.saveDay(o.optJSONArray("daily") ?: org.json.JSONArray())
        val store = parseStore(o, 0)
        val today = LocalDate.now(ZoneOffset.UTC).toString()
        val favs = prefs.set("favs")
        var posted = 0
        fun once(key: String, value: String, post: () -> Unit) {
            if (!force && prefs.str(key) == value) return
            prefs.putStr(key, value)
            post()
            posted++
        }
        val names = { list: List<Item> -> list.joinToString(", ") { it.name } }
        if (s.notifyDaily && store.daily.isNotEmpty()) {
            once("told.daily", today) { postDaily(ctx, store.daily, favs) }
        }
        val wanted = store.daily.filter { it.uuid in favs }.map { it to false } + store.night.filter { it.uuid in favs }.map { it to true }
        if (s.notifyWishlist && wanted.isNotEmpty()) {
            once("told.wish", today + wanted.joinToString { it.first.uuid }) { postWish(ctx, wanted) }
        }
        if (s.notifyNight && store.night.isNotEmpty()) {
            once("told.night", store.night.joinToString { it.offerId ?: it.uuid }) {
                val top = store.night.filter { it.tier in PREMIUM_UP }.sortedByDescending { tierRank(it.tier) }
                // Without the highlight option the cards stay a surprise, as in the game.
                val text = when {
                    !s.nightPremiumOnly -> ctx.getString(R.string.n_night_text)
                    top.isEmpty() -> ctx.getString(R.string.n_night_none)
                    else -> ctx.getString(R.string.n_night_top, top.joinToString(", ") { "${it.name} (-${it.discount ?: 0}%)" })
                }
                val hero = if (s.nightPremiumOnly) top.firstOrNull() else null
                post(ctx, 3, CH_NIGHT, ctx.getString(R.string.n_night_title), text, page = 2,
                    style = android.app.Notification.BigTextStyle().bigText(text), largeIcon = hero?.let { square(ctx, it.icon) })
            }
        }
        return posted
    }

    /** Most valuable first: the highlight is the rarest, priciest skin. */
    private fun ranked(items: List<Item>) = items.sortedWith(compareByDescending<Item> { tierRank(it.tier) }.thenByDescending { it.vp ?: 0 })

    private fun postDaily(ctx: Context, items: List<Item>, favs: Set<String>) {
        val sorted = ranked(items)
        val hero = sorted.first()
        val total = items.sumOf { it.vp ?: 0 }
        val text = ctx.getString(R.string.n_daily_hero, hero.name, hero.tier ?: "-")
        // Expanded: one line per skin, a heart on the ones the user wants.
        val inbox = android.app.Notification.InboxStyle().setSummaryText(ctx.getString(R.string.n_total_vp, fmt(total)))
        sorted.forEach { inbox.addLine((if (it.uuid in favs) "♥ " else "") + "${it.name} · ${fmt(it.vp)} VP · ${it.tier ?: ""}") }
        post(ctx, 1, CH_DAILY, ctx.getString(R.string.n_daily_title), text, page = 0, style = inbox, largeIcon = square(ctx, hero.icon))
    }

    private fun postWish(ctx: Context, wanted: List<Pair<Item, Boolean>>) {
        val (first, night) = wanted.first()
        val where = { it: Item, n: Boolean ->
            if (n) ctx.getString(R.string.n_in_night, fmt(it.nightVp ?: it.vp), it.discount ?: 0) else ctx.getString(R.string.n_in_daily, fmt(it.vp))
        }
        val text = wanted.joinToString("\n") { (it, n) -> "${it.name} · ${where(it, n)}" }
        // The skin itself, big: the reason this alert exists.
        val picture = picture(ctx, first.icon)
        val style = if (picture != null) {
            android.app.Notification.BigPictureStyle().bigPicture(picture).setSummaryText(text)
        } else {
            android.app.Notification.BigTextStyle().bigText(text)
        }
        post(ctx, 2, CH_WISH, ctx.getString(R.string.n_wish_title), text, page = if (night) 2 else 0, style = style, largeIcon = square(ctx, first.icon))
    }

    private fun picture(ctx: Context, url: String?): android.graphics.Bitmap? =
        url?.let { runCatching { android.graphics.BitmapFactory.decodeFile(DiskCache.fetch(ctx, "img", it).path) }.getOrNull() }

    /** Skin renders are wide; a large icon is square, so centre the render on a clear square instead of cropping it. */
    private fun square(ctx: Context, url: String?): android.graphics.Bitmap? {
        val src = picture(ctx, url) ?: return null
        val side = 256
        val out = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val scale = minOf(side.toFloat() / src.width, side.toFloat() / src.height)
        val w = src.width * scale
        val h = src.height * scale
        android.graphics.Canvas(out).drawBitmap(src, null, android.graphics.RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun channels(ctx: Context, nm: NotificationManager) {
        nm.deleteNotificationChannel("shop") // the single channel of 0.2
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_DAILY, ctx.getString(R.string.n_daily), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CH_WISH, ctx.getString(R.string.n_wish), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CH_NIGHT, ctx.getString(R.string.n_night), NotificationManager.IMPORTANCE_HIGH),
        ))
    }

    private fun post(ctx: Context, id: Int, channel: String, title: String, text: String, page: Int, style: android.app.Notification.Style, largeIcon: android.graphics.Bitmap?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channels(ctx, nm)
        // Opens the store on the page the alert is about.
        val open = android.content.Intent(ctx, MainActivity::class.java)
            .putExtra(EXTRA_STORE_PAGE, page)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val tap = android.app.PendingIntent.getActivity(ctx, id, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(
            id,
            android.app.Notification.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(0xFFFF5757.toInt())
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(style)
                .apply { largeIcon?.let { setLargeIcon(it) } }
                .setContentIntent(tap)
                .setAutoCancel(true)
                .setCategory(android.app.Notification.CATEGORY_RECOMMENDATION)
                .build(),
        )
    }
}

const val EXTRA_STORE_PAGE = "store_page"

/** 1 (Select) to 5 (Ultra). */
fun tierRank(tier: String?) = when (tier) {
    "Select" -> 1
    "Deluxe" -> 2
    "Premium" -> 3
    "Exclusive" -> 4
    "Ultra" -> 5
    else -> 2
}

class CheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            val ok = runCatching { Notifier.check(this) }.isSuccess
            jobFinished(params, !ok)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
