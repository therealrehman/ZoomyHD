package com.oklabs.superzoom

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.max

/** Decode burst JPEGs at working size, align by translation, merge with ghost rejection. */
object BurstMerge {
    fun decode(bytes: ByteArray, longSide: Int): Bitmap {
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= longSide) s *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = s
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2) ?: throw IllegalStateException("decode failed")
        val orient = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
        val deg = when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val sc = longSide.toFloat() / max(b.width, b.height)
        val m = Matrix()
        m.postScale(sc, sc)
        m.postRotate(deg)
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    internal fun luma(px: IntArray): FloatArray {
        val l = FloatArray(px.size)
        for (i in px.indices) {
            val p = px[i]
            l[i] = 0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
        }
        return l
    }

    private fun sharpness(l: FloatArray, w: Int, h: Int): Double {
        var s = 0.0
        var n = 0
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val v = 4 * l[y * w + x] - l[y * w + x - 1] - l[y * w + x + 1] - l[(y - 1) * w + x] - l[(y + 1) * w + x]
                s += v * v; n++
                x += 2
            }
            y += 2
        }
        return s / max(n, 1)
    }

    private fun down4(l: FloatArray, w: Int, h: Int): Triple<FloatArray, Int, Int> {
        val w4 = w / 4
        val h4 = h / 4
        val o = FloatArray(w4 * h4)
        for (y in 0 until h4) for (x in 0 until w4) {
            var a = 0f
            for (j in 0 until 4) for (i in 0 until 4) a += l[(y * 4 + j) * w + x * 4 + i]
            o[y * w4 + x] = a / 16f
        }
        return Triple(o, w4, h4)
    }

    private fun sad(ref: FloatArray, cur: FloatArray, w: Int, h: Int, dx: Int, dy: Int, margin: Int, step: Int): Double {
        var s = 0.0
        var n = 0
        var y = margin
        while (y < h - margin) {
            var x = margin
            while (x < w - margin) {
                val sx = x + dx
                val sy = y + dy
                if (sx in 0 until w && sy in 0 until h) { s += abs(ref[y * w + x] - cur[sy * w + sx]); n++ }
                x += step
            }
            y += step
        }
        return if (n == 0) 1e9 else s / n
    }

    /** returns Triple(dx, dy, error) so that cur(x+dx, y+dy) ~ ref(x, y) */
    internal fun align(ref: FloatArray, cur: FloatArray, w: Int, h: Int): Triple<Int, Int, Double> {
        val (r4, w4, h4) = down4(ref, w, h)
        val (c4, _, _) = down4(cur, w, h)
        var bx = 0; var by = 0; var best = Double.MAX_VALUE
        for (dy in -6..6) for (dx in -6..6) {
            val e = sad(r4, c4, w4, h4, dx, dy, 8, 1)
            if (e < best) { best = e; bx = dx; by = dy }
        }
        var fx = bx * 4; var fy = by * 4; var fb = Double.MAX_VALUE
        for (dy in (by * 4 - 3)..(by * 4 + 3)) for (dx in (bx * 4 - 3)..(bx * 4 + 3)) {
            val e = sad(ref, cur, w, h, dx, dy, 32, 2)
            if (e < fb) { fb = e; fx = dx; fy = dy }
        }
        return Triple(fx, fy, fb)
    }

    fun merge(frames: List<Bitmap>, log: (String) -> Unit): Bitmap {
        if (frames.size == 1) return frames[0]
        val w = frames[0].width
        val h = frames[0].height
        val pxs = frames.map { f -> IntArray(w * h).also { f.getPixels(it, 0, w, 0, 0, w, h) } }
        val lum = pxs.map { luma(it) }
        val sh = lum.map { sharpness(it, w, h) }
        var refIdx = 0
        for (i in sh.indices) if (sh[i] > sh[refIdx]) refIdx = i
        log("burst: ${frames.size} frames, reference #$refIdx (sharpest)")
        val sr = FloatArray(w * h); val sg = FloatArray(w * h); val sb = FloatArray(w * h); val cnt = FloatArray(w * h)
        val rp = pxs[refIdx]
        for (i in 0 until w * h) {
            val p = rp[i]
            sr[i] = ((p shr 16) and 255).toFloat(); sg[i] = ((p shr 8) and 255).toFloat(); sb[i] = (p and 255).toFloat(); cnt[i] = 1f
        }
        var used = 1
        for (f in frames.indices) {
            if (f == refIdx) continue
            val (dx, dy, err) = align(lum[refIdx], lum[f], w, h)
            if (err > 18.0) { log("frame $f skipped (alignment error ${"%.1f".format(err)})"); continue }
            used++
            val p = pxs[f]
            val lf = lum[f]
            val lr = lum[refIdx]
            for (y in 0 until h) {
                val syy = (y + dy).coerceIn(0, h - 1)
                for (x in 0 until w) {
                    val sxx = (x + dx).coerceIn(0, w - 1)
                    val j = syy * w + sxx
                    val i = y * w + x
                    if (abs(lf[j] - lr[i]) < 24f) {
                        val q = p[j]
                        sr[i] += ((q shr 16) and 255).toFloat(); sg[i] += ((q shr 8) and 255).toFloat(); sb[i] += (q and 255).toFloat(); cnt[i] += 1f
                    }
                }
            }
            log("frame $f aligned shift=($dx,$dy) err=${"%.1f".format(err)}")
        }
        log("merged $used/${frames.size} frames")
        val out = IntArray(w * h)
        for (i in 0 until w * h) {
            val c = cnt[i]
            val r = (sr[i] / c).toInt().coerceIn(0, 255)
            val g = (sg[i] / c).toInt().coerceIn(0, 255)
            val b = (sb[i] / c).toInt().coerceIn(0, 255)
            out[i] = (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, w, 0, 0, w, h)
        return bmp
    }
}
