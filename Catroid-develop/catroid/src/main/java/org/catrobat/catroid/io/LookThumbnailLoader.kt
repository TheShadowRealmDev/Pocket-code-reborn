package org.catrobat.catroid.io

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import org.catrobat.catroid.common.LookData
import org.catrobat.catroid.utils.ImageEditing
import java.io.File
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors

object LookThumbnailLoader {
    private const val DEFAULT_THUMB_SIZE = 150
    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(32768)
    private val cacheSizeKb = (maxMemoryKb / 12).coerceAtLeast(4096)

    private val thumbnailCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val imageViews = Collections.synchronizedMap(WeakHashMap<ImageView, String>())

    private fun cacheKey(file: File, width: Int, height: Int): String = "${file.absolutePath}:${width}x${height}"

    @JvmStatic
    fun getCachedOrLoadSync(file: File?, width: Int, height: Int): Bitmap? {
        file ?: return null
        val key = cacheKey(file, width, height)
        val cached = thumbnailCache.get(key)
        if (cached != null && !cached.isRecycled) return cached
        val decoded = ImageEditing.getScaledBitmapFromPath(
            file.absolutePath, width, height,
            ImageEditing.ResizeType.STAY_IN_RECTANGLE_WITH_SAME_ASPECT_RATIO, false
        )
        if (decoded != null && !decoded.isRecycled) thumbnailCache.put(key, decoded)
        return decoded
    }

    @JvmStatic
    fun invalidate(file: File?) {
        file ?: return
        val prefix = "${file.absolutePath}:"
        thumbnailCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { thumbnailCache.remove(it) }
    }

    @JvmStatic
    @JvmOverloads
    fun loadThumbnail(lookData: LookData?, imageView: ImageView, width: Int = DEFAULT_THUMB_SIZE, height: Int = DEFAULT_THUMB_SIZE) {
        val file = lookData?.file
        if (file == null) {
            imageViews.remove(imageView)
            imageView.setImageDrawable(null)
            return
        }
        val key = cacheKey(file, width, height)
        imageViews[imageView] = key
        val cached = thumbnailCache.get(key)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageDrawable(null)
        executor.submit {
            if (imageViews[imageView] != key) return@submit
            val bitmap = getCachedOrLoadSync(file, width, height)
            if (imageViews[imageView] != key) return@submit
            mainHandler.post {
                if (imageViews[imageView] == key && bitmap != null && !bitmap.isRecycled) {
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
    }
}
