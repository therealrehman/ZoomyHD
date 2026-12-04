package com.oklabs.superzoom

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max

/** Classic mild deblur: unsharp mask with a noise threshold (no AI). Runs before SR, as in the cascade design. */
object Deblur {
    fun run(src: Bitmap, amount: Float, log: (String) -> Unit): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val ch = Array(3) { FloatArray(w * h) }
        for (i in px.indices) {
            ch[0][i] = ((px[i] shr 16) and 255).toFloat(); ch[1][i] = ((px[i] shr 8) and 255).toFloat(); ch[2][i] = (px[i] and 255).toFloat()
        }
        val r = max(1, minOf(w, h) / 400)
        val out = IntArray(w * h)
        val blurred = Array(3) { c -> blur(ch[c], w, h, r) }
        for (i in px.indices) {
            var rgb = 0
            for (c in 0 until 3) {
                val d = ch[c][i] - blurred[c][i]
                val e = if (abs(d) < 3f) 0f else d          // do not boost noise
                val v = (ch[c][i] + amount * e + 0.5f).toInt().coerceIn(0, 255)
                rgb = (rgb shl 8) or v
            }
            out[i] = (255 shl 24) or rgb
        }
        log("deblur (classic unsharp): radius $r px, amount ${"%.1f".format(amount)}")
        val o = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        o.setPixels(out, 0, w, 0, 0, w, h)
        return o
    }

    private fun blur(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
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
}
