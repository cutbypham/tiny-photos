package com.cutbypham.tinyphotos

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.util.concurrent.Executors
import java.util.concurrent.Future

class ThumbLoader(private val resolver: ContentResolver) {

    private class PendingTask(
        val key: String,
        val signal: CancellationSignal,
        @Volatile var future: Future<*>? = null
    ) {
        fun cancel() {
            signal.cancel()
            future?.cancel(false)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    )

    private val cacheBytes = (Runtime.getRuntime().maxMemory() / 5L)
        .coerceIn(16L * 1024 * 1024, 96L * 1024 * 1024).toInt()

    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun loadThumb(view: ImageView, item: MediaItem, targetWidthPx: Int) {
        val w = targetWidthPx.coerceAtLeast(180)
        val h = (w * item.heightRatio).toInt().coerceAtLeast(180)
        val key = "${item.uri}@${w}x${h}"

        cancel(view)

        cache.get(key)?.let { cached ->
            view.setImageBitmap(cached)
            return
        }

        view.setImageBitmap(null)
        val signal = CancellationSignal()
        val task = PendingTask(key, signal)
        view.setTag(TAG_TASK, task)

        task.future = pool.submit {
            if (signal.isCanceled) return@submit
            var bmp = try {
                resolver.loadThumbnail(item.uri, Size(w, h), signal)
            } catch (_: Throwable) {
                null
            }
            if (bmp == null && !signal.isCanceled) {
                bmp = try {
                    if (item.isVideo) {
                        if (item.filePath.isEmpty()) return@submit
                        val mmr = android.media.MediaMetadataRetriever()
                        try {
                            mmr.setDataSource(item.filePath)
                            mmr.getScaledFrameAtTime(
                                0L,
                                android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                w,
                                h
                            )
                        } finally {
                            try { mmr.release() } catch (_: Throwable) {}
                        }
                    } else {
                        val src = ImageDecoder.createSource(resolver, item.uri)
                        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val longest = maxOf(info.size.width, info.size.height)
                            val target = maxOf(w, h)
                            if (longest > target) {
                                val s = target.toFloat() / longest.toFloat()
                                decoder.setTargetSize(
                                    (info.size.width * s).toInt().coerceAtLeast(1),
                                    (info.size.height * s).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                    null
                }
            }
            if (bmp == null || signal.isCanceled) return@submit
            cache.put(key, bmp)
            mainHandler.post {
                val active = view.getTag(TAG_TASK) as? PendingTask
                if (active === task) {
                    view.setImageBitmap(bmp)
                    view.setTag(TAG_TASK, null)
                }
            }
        }
    }

    fun loadFull(view: ImageView, item: MediaItem, maxDimPx: Int) {
        val isGif = item.mimeType.equals("image/gif", ignoreCase = true)
        if (isGif) {
            cancel(view)
            val signal = CancellationSignal()
            val task = PendingTask("${item.uri}@gif", signal)
            view.setTag(TAG_TASK, task)
            task.future = pool.submit {
                if (signal.isCanceled) return@submit
                val drawable: Drawable? = try {
                    val src = ImageDecoder.createSource(resolver, item.uri)
                    ImageDecoder.decodeDrawable(src)
                } catch (_: Throwable) {
                    null
                }
                if (drawable == null || signal.isCanceled) return@submit
                mainHandler.post {
                    val active = view.getTag(TAG_TASK) as? PendingTask
                    if (active === task) {
                        view.setImageDrawable(drawable)
                        if (drawable is AnimatedImageDrawable) {
                            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.start()
                        }
                        view.setTag(TAG_TASK, null)
                    }
                }
            }
            return
        }

        val key = "${item.uri}@full$maxDimPx"
        cancel(view)

        cache.get(key)?.let { cached ->
            view.setImageBitmap(cached)
            return
        }

        // Paint cached smaller thumb immediately as instant preview
        val thumbPrefix = "${item.uri}@"
        cache.snapshot().entries.firstOrNull { it.key.startsWith(thumbPrefix) }?.value?.let {
            view.setImageBitmap(it)
        } ?: view.setImageBitmap(null)

        val signal = CancellationSignal()
        val task = PendingTask(key, signal)
        view.setTag(TAG_TASK, task)

        task.future = pool.submit {
            if (signal.isCanceled) return@submit
            val bmp = try {
                if (item.isVideo) {
                    resolver.loadThumbnail(item.uri, Size(maxDimPx, maxDimPx), signal)
                } else {
                    val src = ImageDecoder.createSource(resolver, item.uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        val longest = maxOf(w, h)
                        if (longest > maxDimPx) {
                            val scale = maxDimPx.toFloat() / longest.toFloat()
                            decoder.setTargetSize(
                                (w * scale).toInt().coerceAtLeast(1),
                                (h * scale).toInt().coerceAtLeast(1)
                            )
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
            if (bmp == null || signal.isCanceled) return@submit
            cache.put(key, bmp)
            mainHandler.post {
                val active = view.getTag(TAG_TASK) as? PendingTask
                if (active === task) {
                    view.setImageBitmap(bmp)
                    view.setTag(TAG_TASK, null)
                }
            }
        }
    }

    fun cancel(view: ImageView) {
        val old = view.getTag(TAG_TASK) as? PendingTask
        old?.cancel()
        view.setTag(TAG_TASK, null)
    }

    fun clear() {
        cache.evictAll()
    }

    fun shutdown() {
        pool.shutdownNow()
        cache.evictAll()
    }

    companion object {
        private const val TAG_TASK = -0x545048
    }
}
