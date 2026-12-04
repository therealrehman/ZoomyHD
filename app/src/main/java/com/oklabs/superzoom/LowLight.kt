package com.oklabs.superzoom

import android.graphics.Bitmap
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/** Classic low-light lift (gamma only, no AI). Returns null when the frame is not dark. */
object LowLight {
    fun lift(src: Bitmap, log: (String) -> Unit): Bitmap? {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var sum = 0.0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            sum += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            i += 7
        }
        val mean = (sum / (px.size / 7 + 1)) / 255.0
        if (mean >= 0.30) { log("low-light: frame brightness ${"%.2f".format(mean)} is fine, no lift"); return null }
        val gamma = max(0.55, ln(0.40) / ln(max(mean, 0.02)))
        val lut = IntArray(256) { (255.0 * (it / 255.0).pow(gamma) + 0.5).toInt().coerceIn(0, 255) }
        for (k in px.indices) {
            val p = px[k]
            px[k] = (255 shl 24) or (lut[(p shr 16) and 255] shl 16) or (lut[(p shr 8) and 255] shl 8) or lut[p and 255]
        }
        log("low-light lift: brightness ${"%.2f".format(mean)} -> gamma ${"%.2f".format(gamma)} (noise is amplified; denoise forced on)")
        val o = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        o.setPixels(px, 0, w, 0, 0, w, h)
        return o
    }
}
