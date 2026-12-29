package com.cutbypham.tinyphotos

import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class ThumbLoader private constructor(private val resolver: ContentResolver) {

    private class PrioritizedRunnable(
        val priority: Int,
        val seq: Long,
        val block: () -> Unit
    ) : Runnable, Comparable<PrioritizedRunnable> {
        override fun run() {
            block()
        }

        override fun compareTo(other: PrioritizedRunnable): Int {
            val byPrio = other.priority.compareTo(this.priority)
            if (byPrio != 0) return byPrio
            // LIFO within the same priority so fast flings decode what is currently on screen first.
            return other.seq.compareTo(this.seq)
        }
    }

    private class PendingTask(
        val key: String,
        val signal: CancellationSignal,
        @Volatile var cancelled: Boolean = false
    ) {
        fun cancel() {
            cancelled = true
            signal.cancel()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val seqGen = AtomicLong(0L)
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    private val pool = ThreadPoolExecutor(
        threads,
        threads,
        30L,
        TimeUnit.SECONDS,
        PriorityBlockingQueue<Runnable>()
    )

    private val cacheBytes = (Runtime.getRuntime().maxMemory() / 5L)
        .coerceIn(16L * 1024 * 1024, 96L * 1024 * 1024).toInt()

    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private val latestThumbKeyByUri = ConcurrentHashMap<String, String>()
    private val inFlightPreloads = ConcurrentHashMap.newKeySet<String>()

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

        pool.execute(PrioritizedRunnable(PRIO_THUMB, seqGen.incrementAndGet()) {
            if (task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            var bmp = try {
                resolver.loadThumbnail(item.uri, Size(w, h), signal)
            } catch (_: Throwable) {
                null
            }
            if (bmp == null && !task.cancelled && !signal.isCanceled) {
                bmp = try {
                    if (item.isVideo) {
                        if (item.filePath.isEmpty()) return@PrioritizedRunnable
                        val mmr = MediaMetadataRetriever()
                        try {
                            mmr.setDataSource(item.filePath)
                            mmr.getScaledFrameAtTime(
                                0L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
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
            if (bmp == null || task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            cache.put(key, bmp)
            latestThumbKeyByUri[item.uri.toString()] = key
            mainHandler.post {
                val active = view.getTag(TAG_TASK) as? PendingTask
                if (active === task && !task.cancelled) {
                    view.setImageBitmap(bmp)
                    view.setTag(TAG_TASK, null)
                }
            }
        })
    }

    fun loadFileThumb(view: ImageView, file: File, isVideo: Boolean, maxPx: Int) {
        val px = maxPx.coerceAtLeast(120)
        val key = "file:${file.absolutePath}@$px"

        cancel(view)

        cache.get(key)?.let { cached ->
            view.setImageBitmap(cached)
            return
        }

        view.setImageBitmap(null)
        val signal = CancellationSignal()
        val task = PendingTask(key, signal)
        view.setTag(TAG_TASK, task)

        pool.execute(PrioritizedRunnable(PRIO_THUMB, seqGen.incrementAndGet()) {
            if (task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            val bmp = TrashStore.decodeFileThumb(file, isVideo, px, signal)
            if (bmp == null || task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            cache.put(key, bmp)
            mainHandler.post {
                val active = view.getTag(TAG_TASK) as? PendingTask
                if (active === task && !task.cancelled) {
                    view.setImageBitmap(bmp)
                    view.setTag(TAG_TASK, null)
                }
            }
        })
    }

    fun loadFull(view: ImageView, item: MediaItem, maxDimPx: Int) {
        val isGif = item.mimeType.equals("image/gif", ignoreCase = true)
        cancel(view)

        if (isGif) {
            val signal = CancellationSignal()
            val task = PendingTask("${item.uri}@gif", signal)
            view.setTag(TAG_TASK, task)
            pool.execute(PrioritizedRunnable(PRIO_FULL, seqGen.incrementAndGet()) {
                if (task.cancelled || signal.isCanceled) return@PrioritizedRunnable
                val drawable: Drawable? = try {
                    val src = ImageDecoder.createSource(resolver, item.uri)
                    ImageDecoder.decodeDrawable(src)
                } catch (_: Throwable) {
                    null
                }
                if (drawable == null || task.cancelled || signal.isCanceled) return@PrioritizedRunnable
                mainHandler.post {
                    val active = view.getTag(TAG_TASK) as? PendingTask
                    if (active === task && !task.cancelled) {
                        stopDrawableIfAnimated(view.drawable)
                        view.setImageDrawable(drawable)
                        if (drawable is AnimatedImageDrawable) {
                            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.start()
                        }
                        view.setTag(TAG_TASK, null)
                    } else {
                        stopDrawableIfAnimated(drawable)
                    }
                }
            })
            return
        }

        val key = "${item.uri}@full$maxDimPx"

        cache.get(key)?.let { cached ->
            stopDrawableIfAnimated(view.drawable)
            view.setImageBitmap(cached)
            return
        }

        // O(1) lookup for cached smaller thumb as instant preview
        val cachedThumb = latestThumbKeyByUri[item.uri.toString()]?.let { cache.get(it) }
        stopDrawableIfAnimated(view.drawable)
        view.setImageBitmap(cachedThumb)

        val signal = CancellationSignal()
        val task = PendingTask(key, signal)
        view.setTag(TAG_TASK, task)

        pool.execute(PrioritizedRunnable(PRIO_FULL, seqGen.incrementAndGet()) {
            if (task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            val bmp = decodeFull(item, maxDimPx, signal)
            if (bmp == null || task.cancelled || signal.isCanceled) return@PrioritizedRunnable
            cache.put(key, bmp)
            mainHandler.post {
                val active = view.getTag(TAG_TASK) as? PendingTask
                if (active === task && !task.cancelled) {
                    if (view is ZoomableImageView) {
                        view.setImageBitmapUpgrade(bmp)
                    } else {
                        view.setImageBitmap(bmp)
                    }
                    view.setTag(TAG_TASK, null)
                }
            }
        })
    }

    fun preloadFull(item: MediaItem, maxDimPx: Int) {
        if (item.mimeType.equals("image/gif", ignoreCase = true)) return
        val key = "${item.uri}@full$maxDimPx"
        if (cache.get(key) != null) return
        if (!inFlightPreloads.add(key)) return

        pool.execute(PrioritizedRunnable(PRIO_PRELOAD, seqGen.incrementAndGet()) {
            try {
                if (cache.get(key) != null) return@PrioritizedRunnable
                val bmp = decodeFull(item, maxDimPx, CancellationSignal())
                if (bmp != null) {
                    cache.put(key, bmp)
                }
            } finally {
                inFlightPreloads.remove(key)
            }
        })
    }

    private fun decodeFull(item: MediaItem, maxDimPx: Int, signal: CancellationSignal): Bitmap? {
        return try {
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
    }

    fun cancel(view: ImageView) {
        val old = view.getTag(TAG_TASK) as? PendingTask
        old?.cancel()
        view.setTag(TAG_TASK, null)
        stopDrawableIfAnimated(view.drawable)
    }

    private fun stopDrawableIfAnimated(drawable: Drawable?) {
        if (drawable is AnimatedImageDrawable && drawable.isRunning) {
            try { drawable.stop() } catch (_: Throwable) {}
        }
    }

    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                cache.evictAll()
                latestThumbKeyByUri.clear()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                cache.trimToSize(cache.maxSize() / 3)
            }
        }
    }

    fun clear() {
        cache.evictAll()
        latestThumbKeyByUri.clear()
    }

    companion object {
        private const val TAG_TASK = -0x545048
        private const val PRIO_FULL = 2
        private const val PRIO_THUMB = 1
        private const val PRIO_PRELOAD = 0

        @Volatile
        private var instance: ThumbLoader? = null

        fun get(context: Context): ThumbLoader {
            return instance ?: synchronized(this) {
                instance ?: ThumbLoader(context.applicationContext.contentResolver).also {
                    instance = it
                }
            }
        }
    }
}
