package app.valostax

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decoded images in memory, sized by bytes; the files stay in the disk cache ("img") across app starts. */
private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** Biggest side kept after decoding: plenty for a phone screen, and far less work than a 2000 px render. */
private const val MAX_SIDE = 720

private fun decode(path: String): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?.also { it.prepareToDraw() }?.asImageBitmap()
}

/** A web image that fades in once downloaded. */
@Composable
fun NetImage(url: String?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val ctx = LocalContext.current.applicationContext
    // Keyed on url: produceState alone keeps the old picture when the url changes (a new spray or card).
    val bitmap by key(url) { produceState(url?.let(cache::get), url) {
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { decode(DiskCache.fetch(ctx, "img", url).path) }.getOrNull()
        }?.also { cache.put(url, it) }
    } }
    Box(modifier) {
        Crossfade(bitmap, label = "image") { b ->
            if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = contentScale)
        }
    }
}
