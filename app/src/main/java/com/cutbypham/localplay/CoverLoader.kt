package com.cutbypham.localplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object CoverLoader {
    private val maxCacheBytes: Int = run {
        val maxMem = Runtime.getRuntime().maxMemory().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        (maxMem / 6).coerceIn(8 * 1024 * 1024, 32 * 1024 * 1024)
    }

    private val cache = object : LruCache<Long, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    private val noArt = ConcurrentHashMap.newKeySet<Long>()
    private val inFlight = ConcurrentHashMap<Long, MutableList<Pair<ImageView, Long>>>()
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(context: Context, trackId: Long, uri: Uri, target: ImageView, targetPx: Int = 96) {
        target.tag = trackId

        if (trackId <= 0L) {
            applyPlaceholder(target)
            return
        }

        val cached = cache.get(trackId)
        if (cached != null && !cached.isRecycled) {
            applyArt(target, cached)
            return
        }

        if (noArt.contains(trackId)) {
            applyPlaceholder(target)
            return
        }

        applyPlaceholder(target)

        // Coalesce duplicate loads for the same trackId while scrolling fast
        val waiters = inFlight[trackId]
        if (waiters != null) {
            synchronized(waiters) {
                waiters.add(target to trackId)
            }
            return
        }

        val newWaiters = mutableListOf(target to trackId)
        if (inFlight.putIfAbsent(trackId, newWaiters) != null) {
            inFlight[trackId]?.let { existing ->
                synchronized(existing) { existing.add(target to trackId) }
            }
            return
        }

        val appCtx = context.applicationContext
        executor.execute {
            val bmp = loadFromDisk(appCtx, trackId)
                ?: extractAndSave(appCtx, trackId, uri, targetPx)

            val doneWaiters = inFlight.remove(trackId) ?: newWaiters

            if (bmp == null) {
                noArt.add(trackId)
                return@execute
            }

            cache.put(trackId, bmp)
            mainHandler.post {
                val snapshot = synchronized(doneWaiters) { doneWaiters.toList() }
                for ((view, id) in snapshot) {
                    if (view.tag == id) {
                        applyArt(view, bmp)
                    }
                }
            }
        }
    }

    fun getCachedOrLoadSync(context: Context, trackId: Long, uri: Uri, targetPx: Int = 256): Bitmap? {
        if (trackId <= 0L) return null
        cache.get(trackId)?.takeIf { !it.isRecycled }?.let { return it }
        if (noArt.contains(trackId)) return null

        val appCtx = context.applicationContext
        val bmp = loadFromDisk(appCtx, trackId)
            ?: extractAndSave(appCtx, trackId, uri, targetPx)

        if (bmp == null) {
            noArt.add(trackId)
        } else {
            cache.put(trackId, bmp)
        }
        return bmp
    }

    private fun diskFile(context: Context, trackId: Long): File {
        val dir = File(context.cacheDir, "covers")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$trackId.jpg")
    }

    private fun loadFromDisk(context: Context, trackId: Long): Bitmap? {
        val file = diskFile(context, trackId)
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractAndSave(context: Context, trackId: Long, uri: Uri, targetPx: Int): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            val bytes = mmr.embeddedPicture ?: return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > targetPx * 2) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null

            // Scale down to exact compact thumbnail size so RAM & disk cache hold hundreds/thousands
            val w = decoded.width
            val h = decoded.height
            val longest = maxOf(w, h)
            val finalBmp = if (longest > targetPx) {
                val scale = targetPx.toFloat() / longest.toFloat()
                val nw = (w * scale).toInt().coerceAtLeast(1)
                val nh = (h * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, nw, nh, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            try {
                FileOutputStream(diskFile(context, trackId)).use { out ->
                    finalBmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
            } catch (_: Throwable) {
            }

            finalBmp
        } catch (_: Throwable) {
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun applyArt(view: ImageView, bitmap: Bitmap) {
        view.setPadding(0, 0, 0, 0)
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(bitmap)
    }

    private fun applyPlaceholder(view: ImageView) {
        val pad = (view.resources.displayMetrics.density * 10).toInt()
        view.setPadding(pad, pad, pad, pad)
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.setImageResource(R.drawable.ic_note)
    }
}
