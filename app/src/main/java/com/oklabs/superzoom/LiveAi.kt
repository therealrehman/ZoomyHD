package com.oklabs.superzoom

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Live view helper: FSRCNN x2 on the luma of a 128x128 centre crop of the preview (chroma stays bilinear). */
class LiveAi(ctx: Context) {
    private val interp: Interpreter = Tfl.load(ctx, "c1_fsrcnn_x2_y128.tflite")
    private val inBuf = ByteBuffer.allocateDirect(128 * 128 * 4).order(ByteOrder.nativeOrder())
    private val outBuf = ByteBuffer.allocateDirect(256 * 256 * 4).order(ByteOrder.nativeOrder())
    private val y = FloatArray(256 * 256)

    fun enhance(src: Bitmap): Bitmap {
        val px = IntArray(128 * 128)
        src.getPixels(px, 0, 128, 0, 0, 128, 128)
        inBuf.rewind()
        for (p in px) {
            val l = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            inBuf.putFloat(l)
        }
        inBuf.rewind(); outBuf.rewind()
        interp.run(inBuf, outBuf)
        outBuf.rewind()
        outBuf.asFloatBuffer().get(y)
        val big = Bitmap.createScaledBitmap(src, 256, 256, true)
        val bp = IntArray(256 * 256)
        big.getPixels(bp, 0, 256, 0, 0, 256, 256)
        val out = IntArray(256 * 256)
        for (i in bp.indices) {
            val r = ((bp[i] shr 16) and 255).toFloat()
            val g = ((bp[i] shr 8) and 255).toFloat()
            val b = (bp[i] and 255).toFloat()
            val cb = -0.168736f * r - 0.331264f * g + 0.5f * b
            val cr = 0.5f * r - 0.418688f * g - 0.081312f * b
            val yy = y[i].coerceIn(0f, 1f) * 255f
            val rr = (yy + 1.402f * cr).toInt().coerceIn(0, 255)
            val gg = (yy - 0.344136f * cb - 0.714136f * cr).toInt().coerceIn(0, 255)
            val bb = (yy + 1.772f * cb).toInt().coerceIn(0, 255)
            out[i] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        val o = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        o.setPixels(out, 0, 256, 0, 0, 256, 256)
        return o
    }
}
