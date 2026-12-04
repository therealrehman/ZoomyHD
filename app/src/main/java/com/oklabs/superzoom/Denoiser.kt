package com.oklabs.superzoom

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/** FFDNet colour denoiser, 256px tiles with overlap. sigma is on the 0..1 scale (e.g. 15/255). */
class Denoiser(ctx: Context) {
    private val interp: Interpreter = Tfl.load(ctx, Models.DENOISE)
    private var imgIdx = 0
    private var sigIdx = 1
    private val tile: Int

    init {
        for (i in 0 until interp.inputTensorCount) {
            val sh = interp.getInputTensor(i).shape()
            if (sh.size == 4 && sh[1] > 1) imgIdx = i else sigIdx = i
        }
        tile = interp.getInputTensor(imgIdx).shape()[1]
    }

    fun close() { interp.close() }

    fun run(src: Bitmap, sigma: Float, log: (String) -> Unit): Bitmap {
        val w = src.width
        val h = src.height
        val t = tile
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val outPx = IntArray(w * h)
        val pad = 16
        val core = t - 2 * pad
        val inBuf = ByteBuffer.allocateDirect(t * t * 3 * 4).order(ByteOrder.nativeOrder())
        val sigBuf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocateDirect(t * t * 3 * 4).order(ByteOrder.nativeOrder())
        val res = FloatArray(t * t * 3)
        val t0 = System.currentTimeMillis()
        var cy = 0
        while (cy < h) {
            var cx = 0
            while (cx < w) {
                inBuf.rewind()
                for (ty in 0 until t) {
                    val sy = (cy - pad + ty).coerceIn(0, h - 1)
                    for (tx in 0 until t) {
                        val sx = (cx - pad + tx).coerceIn(0, w - 1)
                        val p = px[sy * w + sx]
                        inBuf.putFloat(((p shr 16) and 255) / 255f)
                        inBuf.putFloat(((p shr 8) and 255) / 255f)
                        inBuf.putFloat((p and 255) / 255f)
                    }
                }
                sigBuf.rewind(); sigBuf.putFloat(sigma)
                inBuf.rewind(); sigBuf.rewind(); outBuf.rewind()
                val inputs = arrayOfNulls<Any>(2)
                inputs[imgIdx] = inBuf
                inputs[sigIdx] = sigBuf
                val outputs = HashMap<Int, Any>()
                outputs[0] = outBuf
                interp.runForMultipleInputsOutputs(inputs, outputs)
                outBuf.rewind()
                outBuf.asFloatBuffer().get(res)
                val cw = min(core, w - cx)
                val ch = min(core, h - cy)
                for (y in 0 until ch) for (x in 0 until cw) {
                    val k = ((pad + y) * t + (pad + x)) * 3
                    val r = (res[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                    val g = (res[k + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                    val b = (res[k + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                    outPx[(cy + y) * w + cx + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                }
                cx += core
            }
            cy += core
        }
        log("Denoise (FFDNet) done in ${(System.currentTimeMillis() - t0) / 1000}s")
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }
}
