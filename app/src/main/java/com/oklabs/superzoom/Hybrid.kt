package com.oklabs.superzoom

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Hybrid zoom fusion. A second shot taken at a higher zoom (ratio r) of the same still scene covers only
 * the central 1/r of the base frame. If that shot carries REAL extra detail (telephoto lens or full-res
 * sensor crop) it is aligned and blended into the AI result. If it is only a digital crop of the same
 * pixels (single lens), the gain test fails and nothing is changed -- the log says so.
 */
object Hybrid {
    private fun energy(l: FloatArray, w: Int, h: Int): Double {
        var s = 0.0
        var n = 0
        var y = 2
        while (y < h - 2) {
            var x = 2
            while (x < w - 2) {
                s += abs(4 * l[y * w + x] - l[y * w + x - 1] - l[y * w + x + 1] - l[(y - 1) * w + x] - l[(y + 1) * w + x])
                n++
                x += 2
            }
            y += 2
        }
        return s / max(n, 1)
    }

    private fun smooth(t: Float) = t * t * (3 - 2 * t)

    private fun down4(l: FloatArray, w: Int, h: Int): FloatArray {
        val w4 = w / 4
        val h4 = h / 4
        val o = FloatArray(w4 * h4)
        for (y in 0 until h4) for (x in 0 until w4) {
            var a = 0f
            for (j in 0 until 4) for (i in 0 until 4) a += l[(y * 4 + j) * w + x * 4 + i]
            o[y * w4 + x] = a / 16f
        }
        return o
    }

    /** out(p) = src(c + (p - c) * s), bilinear, clamped. s > 1 means the shot is zoomed MORE than assumed. */
    private fun warpLuma(src: FloatArray, w: Int, h: Int, s: Float, th: Float): FloatArray {
        val cs = kotlin.math.cos(th)
        val sn = kotlin.math.sin(th)
        val o = FloatArray(w * h)
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        for (y in 0 until h) for (x in 0 until w) {
            val ox = x - cx
            val oy = y - cy
            val sx = (cx + (ox * cs - oy * sn) * s).coerceIn(0f, w - 1.001f)
            val sy = (cy + (ox * sn + oy * cs) * s).coerceIn(0f, h - 1.001f)
            val x0 = sx.toInt(); val y0 = sy.toInt(); val fx = sx - x0; val fy = sy - y0
            o[y * w + x] = (src[y0 * w + x0] * (1 - fx) + src[y0 * w + x0 + 1] * fx) * (1 - fy) +
                (src[(y0 + 1) * w + x0] * (1 - fx) + src[(y0 + 1) * w + x0 + 1] * fx) * fy
        }
        return o
    }

    private fun warpRgb(src: IntArray, w: Int, h: Int, s: Float, th: Float): IntArray {
        if (abs(s - 1f) < 1e-3f && abs(th) < 1e-5f) return src
        val cs = kotlin.math.cos(th)
        val sn = kotlin.math.sin(th)
        val o = IntArray(w * h)
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        for (y in 0 until h) for (x in 0 until w) {
            val ox = x - cx
            val oy = y - cy
            val sx = (cx + (ox * cs - oy * sn) * s).coerceIn(0f, w - 1.001f)
            val sy = (cy + (ox * sn + oy * cs) * s).coerceIn(0f, h - 1.001f)
            val x0 = sx.toInt(); val y0 = sy.toInt(); val fx = sx - x0; val fy = sy - y0
            var rgb = 0
            for (sh in intArrayOf(16, 8, 0)) {
                fun c(xx: Int, yy: Int) = ((src[yy * w + xx] shr sh) and 255).toFloat()
                val v = (c(x0, y0) * (1 - fx) + c(x0 + 1, y0) * fx) * (1 - fy) + (c(x0, y0 + 1) * (1 - fx) + c(x0 + 1, y0 + 1) * fx) * fy
                rgb = rgb or ((v + 0.5f).toInt().coerceIn(0, 255) shl sh)
            }
            o[y * w + x] = (255 shl 24) or rgb
        }
        return o
    }

    private fun sadLow(ref: FloatArray, cur: FloatArray, w: Int, h: Int, dx: Int, dy: Int): Double {
        var s = 0.0
        var n = 0
        for (y in 8 until h - 8) for (x in 8 until w - 8) {
            val sx = x + dx
            val sy = y + dy
            if (sx in 0 until w && sy in 0 until h) { s += abs(ref[y * w + x] - cur[sy * w + sx]); n++ }
        }
        return if (n == 0) 1e9 else s / n
    }

    /** ai is modified in place (must be mutable). lr is the merged low-res base (same scene, before SR). */
    fun fuse(ai: Bitmap, lr: Bitmap, hzBytes: ByteArray, ratio: Float, log: (String) -> Unit): Boolean {
        val rw = (ai.width / ratio).toInt()
        val rh = (ai.height / ratio).toInt()
        if (rw < 64 || rh < 64 || rw.toLong() * rh > 3_000_000L) { log("hybrid: region size $rw x $rh not supported, skipped"); return false }
        val x0 = (ai.width - rw) / 2
        val y0 = (ai.height - rh) / 2
        val hzDec = BurstMerge.decode(hzBytes, max(rw, rh))
        val hz = Bitmap.createScaledBitmap(hzDec, rw, rh, true)
        // plain (bilinear) version of the same region from the merged LR frame: what we already knew
        val lw = (lr.width / ratio).toInt().coerceAtLeast(8)
        val lh = (lr.height / ratio).toInt().coerceAtLeast(8)
        val lx = (lr.width - lw) / 2
        val ly = (lr.height - lh) / 2
        val plain = Bitmap.createScaledBitmap(Bitmap.createBitmap(lr, lx, ly, lw, lh), rw, rh, true)
        val hp0 = IntArray(rw * rh); hz.getPixels(hp0, 0, rw, 0, 0, rw, rh)
        val pp = IntArray(rw * rh); plain.getPixels(pp, 0, rw, 0, 0, rw, rh)
        val lh0 = BurstMerge.luma(hp0)
        val lp1 = BurstMerge.luma(pp)
        // 0) scale refine: the real zoom of the shot can differ a little from the requested ratio
        val lp4 = down4(lp1, rw, rh)
        val lh4 = down4(lh0, rw, rh)
        val w4 = rw / 4
        val h4 = rh / 4
        var bestS = 1f
        var bestT = 0f
        var bestE = Double.MAX_VALUE
        for (sc in floatArrayOf(0.96f, 0.98f, 1f, 1.02f, 1.04f)) {
            for (deg in floatArrayOf(-1f, -0.5f, 0f, 0.5f, 1f)) {
                val th = deg * 0.0174533f
                val wl = warpLuma(lh4, w4, h4, sc, th)
                for (ddy in -3..3) for (ddx in -3..3) {
                    val e = sadLow(lp4, wl, w4, h4, ddx, ddy)
                    if (e < bestE) { bestE = e; bestS = sc; bestT = th }
                }
            }
        }
        val hp = warpRgb(hp0, rw, rh, bestS, bestT)
        val lh1 = if (abs(bestS - 1f) < 1e-3f && abs(bestT) < 1e-5f) lh0 else BurstMerge.luma(hp)
        // 1) fine alignment of HZ onto the plain region
        val (dx, dy, err) = BurstMerge.align(lp1, lh1, rw, rh)
        // 2) gain test: does the HZ shot contain more real detail than the base?
        val eH = energy(lh1, rw, rh)
        val eP = energy(lp1, rw, rh)
        val gain = eH / max(eP, 1e-6)
        // 3) structure agreement (low-pass correlation after alignment)
        var n = 0; var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0
        var y = 8
        while (y < rh - 8) {
            var x = 8
            while (x < rw - 8) {
                val a = lp1[y * rw + x].toDouble()
                val b = lh1[(y + dy).coerceIn(0, rh - 1) * rw + (x + dx).coerceIn(0, rw - 1)].toDouble()
                sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b; n++
                x += 4
            }
            y += 4
        }
        val cov = sab / n - (sa / n) * (sb / n)
        val ncc = cov / sqrt((saa / n - (sa / n) * (sa / n)) * (sbb / n - (sb / n) * (sb / n)) + 1e-9)
        log("hybrid: ratio ${"%.1f".format(ratio)}x scaleRefine=${"%.2f".format(bestS)} rot=${"%.1f".format(bestT / 0.0174533f)}deg shift=($dx,$dy) alignErr=${"%.1f".format(err)} detailGain=${"%.2f".format(gain)} NCC=${"%.2f".format(ncc)}")
        if (ncc < 0.80 || err > 25.0) { log("hybrid: shots do not line up (scene moved or zoom ratio off), skipped"); return false }
        if (gain < 1.25) {
            log("hybrid: higher-zoom shot adds NO real detail (looks like a digital crop of the same lens). Skipped. Telephoto lens or full-res sensor mode needed.")
            return false
        }
        // 4) exposure match, then feathered blend with per-block motion gate
        var mp = 0.0; var mh = 0.0
        for (i in lp1.indices step 7) { mp += lp1[i]; mh += lh1[i] }
        val expo = (mp / max(mh, 1.0)).toFloat().coerceIn(0.8f, 1.25f)
        val ai0 = IntArray(rw * rh); ai.getPixels(ai0, 0, rw, x0, y0, rw, rh)
        val out = ai0.copyOf()
        val feather = (min(rw, rh) * 0.12f).coerceAtLeast(8f)
        var used = 0L
        for (yy in 0 until rh) {
            for (xx in 0 until rw) {
                val ex = min(min(xx, rw - 1 - xx), 1000000).toFloat()
                val ey = min(min(yy, rh - 1 - yy), 1000000).toFloat()
                val wgt = smooth((min(ex, ey) / feather).coerceIn(0f, 1f)) * 0.9f
                if (wgt <= 0f) continue
                val sx = (xx + dx).coerceIn(0, rw - 1)
                val sy = (yy + dy).coerceIn(0, rh - 1)
                val q = hp[sy * rw + sx]
                // motion gate: local brightness must agree with the base
                val dl = abs(lh1[sy * rw + sx] * expo - lp1[yy * rw + xx])
                if (dl > 40f) continue
                val p = ai0[yy * rw + xx]
                val r = (((p shr 16) and 255) + wgt * (((q shr 16) and 255) * expo - ((p shr 16) and 255))).toInt().coerceIn(0, 255)
                val g = (((p shr 8) and 255) + wgt * ((((q shr 8) and 255)) * expo - ((p shr 8) and 255))).toInt().coerceIn(0, 255)
                val b = ((p and 255) + wgt * ((q and 255) * expo - (p and 255))).toInt().coerceIn(0, 255)
                out[yy * rw + xx] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                used++
            }
        }
        ai.setPixels(out, 0, rw, x0, y0, rw, rh)
        log("hybrid: real detail from the ${"%.1f".format(ratio)}x shot blended into the centre (${100L * used / (rw.toLong() * rh)}% of region)")
        return true
    }
}
