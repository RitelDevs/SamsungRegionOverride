package com.riteldevelopment.carriertestoverride.ui.components

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App icons, loaded off the main thread and kept in a bounded cache.
 *
 * Kept out of the data layer on purpose. An icon is a bitmap with reference equality, so carrying one
 * on `TargetApp` would make every rescan produce a list unequal to the last and recompose the panel on
 * every resume. Loading by package name here keeps the model comparable across scans.
 *
 * A miss caches nothing, so an app installed while the screen is open picks up its icon on the next
 * pass instead of being remembered as iconless.
 */
private val iconCache = LruCache<String, ImageBitmap>(64)
private val iconDispatcher = Dispatchers.IO.limitedParallelism(4)

/** Adaptive icons rasterise at whatever size is asked for; this is comfortably past the display size. */
private const val ICON_PIXELS = 96

@Composable
fun rememberAppIcon(packageName: String, installed: Boolean = true): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    var icon by remember(packageName, installed) {
        mutableStateOf(if (installed) iconCache[packageName] else null)
    }
    LaunchedEffect(packageName, installed) {
        if (!installed) {
            iconCache.remove(packageName)
            return@LaunchedEffect
        }
        if (icon != null) return@LaunchedEffect
        val loaded = withContext(iconDispatcher) {
            iconCache[packageName] ?: loadIcon(context, packageName)
        } ?: return@LaunchedEffect
        iconCache.put(packageName, loaded)
        icon = loaded
    }
    return icon
}

private fun loadIcon(context: Context, packageName: String): ImageBitmap? = runCatching {
    context.packageManager
        .getApplicationIcon(packageName)
        .toBitmap(ICON_PIXELS, ICON_PIXELS)
        .asImageBitmap()
}.getOrNull()
