package com.oklabs.superzoom

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/** Classic dark-channel-prior dehaze (no AI). Mild by design; may add halos near strong edges. */
object Dehaze {
    private fun minFilter(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var m = 1f
            for (k in max(0, x - r)..min(w - 1, x + r)) m = min(m, a[y * w + k])
            tmp[y * w + x] = m
        }
        for (y in 0 until h) for (x in 0 until w) {
            var m = 1f
            for (k in max(0, y - r)..min(h - 1, y + r)) m = min(m, tmp[k * w + x])
            out[y * w + x] = m
        }
        return out
    }

    private fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            var sum = 0f
            for (x in -r..r) sum += a[y * w + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[y * w + x] = sum / (2 * r + 1)
                sum += a[y * w + (x + r + 1).coerceIn(0, w - 1)] - a[y * w + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (y in -r..r) sum += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / (2 * r + 1)
                sum += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
        return out
    }

    fun run(src: Bitmap, amount: Float, log: (String) -> Unit): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        val mn = FloatArray(w * h)
        for (i in px.indices) {
            r[i] = ((px[i] shr 16) and 255) / 255f; g[i] = ((px[i] shr 8) and 255) / 255f; b[i] = (px[i] and 255) / 255f
            mn[i] = min(r[i], min(g[i], b[i]))
        }
        val rad = max(3, min(w, h) / 80)
        val dark = minFilter(mn, w, h, rad)
        // atmospheric light: brightest pixel among the top 0.1% dark-channel pixels
        val sorted = dark.copyOf(); java.util.Arrays.sort(sorted)
        val thr = sorted[(sorted.size * 0.999f).toInt().coerceIn(0, sorted.size - 1)]
        var bi = 0; var bv = -1f
        for (i in dark.indices) if (dark[i] >= thr) { val v = r[i] + g[i] + b[i]; if (v > bv) { bv = v; bi = i } }
        val ar = max(0.5f, r[bi]); val ag = max(0.5f, g[bi]); val ab = max(0.5f, b[bi])
        val norm = FloatArray(w * h)
        for (i in px.indices) norm[i] = min(r[i] / ar, min(g[i] / ag, b[i] / ab))
        val dn = minFilter(norm, w, h, rad)
        val t0 = FloatArray(w * h) { 1f - 0.85f * dn[it] }
        val t = boxBlur(t0, w, h, max(4, rad * 2))
        val out = IntArray(w * h)
        var meanT = 0.0
        for (i in px.indices) {
            val tt = max(0.25f, t[i])
            meanT += tt
            val jr = ((r[i] - ar) / tt + ar).coerceIn(0f, 1f)
            val jg = ((g[i] - ag) / tt + ag).coerceIn(0f, 1f)
            val jb = ((b[i] - ab) / tt + ab).coerceIn(0f, 1f)
            val rr = ((r[i] + amount * (jr - r[i])) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gg = ((g[i] + amount * (jg - g[i])) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bb = ((b[i] + amount * (jb - b[i])) * 255f + 0.5f).toInt().coerceIn(0, 255)
            out[i] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        log("dehaze: airlight=(${"%.2f".format(ar)},${"%.2f".format(ag)},${"%.2f".format(ab)}) mean transmission=${"%.2f".format(meanT / px.size)} amount=${"%.1f".format(amount)}")
        val o = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        o.setPixels(out, 0, w, 0, 0, w, h)
        return o
    }
}
