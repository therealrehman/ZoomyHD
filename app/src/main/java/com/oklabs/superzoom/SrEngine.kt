package com.oklabs.superzoom

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Tiled super-resolution with a Fidelity Guard and optional 2-model ensemble.
 * Guard 1: SR tile box-downsampled back to LR must agree with the real LR pixels.
 * Guard 2 (ensemble): where the two models disagree, detail is not trusted.
 * Blocks that fail either test are blended toward plain bilinear upscaling (no invented detail).
 */
class SrEngine(ctx: Context, val spec: SrSpec, val specB: SrSpec? = null) {
    private val interp: Interpreter = Tfl.load(ctx, spec.asset)
    private val interpB: Interpreter? = if (specB != null) Tfl.load(ctx, specB.asset) else null
    private val tile: Int
    val scale: Int

    init {
        val ins = interp.getInputTensor(0).shape()
        val outs = interp.getOutputTensor(0).shape()
        tile = ins[1]
        scale = outs[1] / tile
        val b = interpB
        if (b != null) {
            val tb = b.getInputTensor(0).shape()[1]
            val sb = b.getOutputTensor(0).shape()[1] / tb
            require(tb == tile && sb == scale) { "ensemble partner must have same tile and scale" }
        }
    }

    fun close() { interp.close(); interpB?.close() }

    fun run(lr: Bitmap, strength: Float, log: (String) -> Unit, face: FaceBox? = null, faceCap: Float = 0.55f): Bitmap {
        fun faceFactor(lx: Float, ly: Float): Float {
            val f = face ?: return 1f
            val rx = f.w * 0.7f + 1f
            val ry = f.h * 0.8f + 1f
            val dx = (lx - f.cx) / rx
            val dy = (ly - f.cy) / ry
            val d2 = dx * dx + dy * dy
            if (d2 >= 1f) return 1f
            return 1f - (1f - faceCap) * (1f - d2)
        }
        var baseline = -1f
        val w = lr.width
        val h = lr.height
        val s = scale
        val t = tile
        val px = IntArray(w * h)
        lr.getPixels(px, 0, w, 0, 0, w, h)
        val pad = t * 3 / 32
        val core = t - 2 * pad
        val ts = t * s
        val out = Bitmap.createBitmap(w * s, h * s, Bitmap.Config.ARGB_8888)
        val inBuf = ByteBuffer.allocateDirect(t * t * 3 * 4).order(ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocateDirect(ts * ts * 3 * 4).order(ByteOrder.nativeOrder())
        val outBufB = if (interpB != null) ByteBuffer.allocateDirect(ts * ts * 3 * 4).order(ByteOrder.nativeOrder()) else null
        val lrT = FloatArray(t * t * 3)
        val srT = FloatArray(ts * ts * 3)
        val srB = if (interpB != null) FloatArray(ts * ts * 3) else null
        val nb = t / 8
        val alpha = FloatArray(nb * nb)
        val blockErr = FloatArray(nb * nb)
        val blockDis = FloatArray(nb * nb)
        val coreOut = IntArray(core * s * core * s)
        var guardedBlocks = 0L
        var disagreeBlocks = 0L
        var totalBlocks = 0L
        val tilesX = (w + core - 1) / core
        val tilesY = (h + core - 1) / core
        var done = 0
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
                        val r = ((p shr 16) and 255) / 255f
                        val g = ((p shr 8) and 255) / 255f
                        val b = (p and 255) / 255f
                        val k = (ty * t + tx) * 3
                        lrT[k] = r; lrT[k + 1] = g; lrT[k + 2] = b
                        inBuf.putFloat(r); inBuf.putFloat(g); inBuf.putFloat(b)
                    }
                }
                inBuf.rewind(); outBuf.rewind()
                interp.run(inBuf, outBuf)
                outBuf.rewind()
                outBuf.asFloatBuffer().get(srT)
                if (interpB != null && outBufB != null && srB != null) {
                    inBuf.rewind(); outBufB.rewind()
                    interpB.run(inBuf, outBufB)
                    outBufB.rewind()
                    outBufB.asFloatBuffer().get(srB)
                }

                java.util.Arrays.fill(blockErr, 0f)
                java.util.Arrays.fill(blockDis, 0f)
                val inv = 1f / (s * s)
                for (ty in 0 until t) {
                    for (tx in 0 until t) {
                        var e = 0f
                        var dis = 0f
                        for (c in 0 until 3) {
                            var a = 0f
                            for (j in 0 until s) {
                                val rowBase = ((ty * s + j) * ts + tx * s) * 3 + c
                                for (i in 0 until s) {
                                    val va = srT[rowBase + i * 3]
                                    if (srB != null) {
                                        val vb = srB[rowBase + i * 3]
                                        a += 0.5f * (va + vb)
                                        dis += abs(va - vb)
                                    } else a += va
                                }
                            }
                            e += abs(a * inv - lrT[(ty * t + tx) * 3 + c])
                        }
                        val bi = (ty / 8) * nb + (tx / 8)
                        blockErr[bi] += e / 3f
                        blockDis[bi] += dis * inv / 3f
                    }
                }
                var lo = 0.1f
                if (srB != null) {
                    val tmp = FloatArray(nb * nb) { blockDis[it] / 64f }
                    tmp.sort()
                    val med = tmp[tmp.size / 2]
                    baseline = if (baseline < 0f) med else 0.7f * baseline + 0.3f * med
                    lo = (1.4f * baseline).coerceIn(0.04f, 0.12f)   // adaptive: this model pair's normal disagreement
                }
                for (i in 0 until nb * nb) {
                    val err = blockErr[i] / 64f
                    var a = ((err - 0.05f) / 0.07f).coerceIn(0f, 1f)
                    if (srB != null) {
                        val d = blockDis[i] / 64f
                        val ad = ((d - lo) / 0.04f).coerceIn(0f, 1f)
                        if (ad > 0.5f) disagreeBlocks++
                        a = max(a, ad)
                    }
                    alpha[i] = a
                    totalBlocks++
                    if (a > 0.5f) guardedBlocks++
                }

                val cw = min(core, w - cx)
                val ch = min(core, h - cy)
                val ow = cw * s
                val oh = ch * s
                for (oy in 0 until oh) {
                    val tyS = pad * s + oy
                    val fy = (tyS + 0.5f) / s - 0.5f
                    val y0 = floor(fy).toInt()
                    val wy = fy - y0
                    val y0c = y0.coerceIn(0, t - 1)
                    val y1c = (y0 + 1).coerceIn(0, t - 1)
                    for (ox in 0 until ow) {
                        val txS = pad * s + ox
                        val fx = (txS + 0.5f) / s - 0.5f
                        val x0 = floor(fx).toInt()
                        val wx = fx - x0
                        val x0c = x0.coerceIn(0, t - 1)
                        val x1c = (x0 + 1).coerceIn(0, t - 1)
                        val al = alpha[(tyS / s / 8) * nb + (txS / s / 8)]
                        val gain = (1f - al) * strength * faceFactor(cx - pad + (txS + 0.5f) / s, cy - pad + (tyS + 0.5f) / s)
                        var rgb = 0
                        for (c in 0 until 3) {
                            val bil = (lrT[(y0c * t + x0c) * 3 + c] * (1 - wx) + lrT[(y0c * t + x1c) * 3 + c] * wx) * (1 - wy) +
                                (lrT[(y1c * t + x0c) * 3 + c] * (1 - wx) + lrT[(y1c * t + x1c) * 3 + c] * wx) * wy
                            val idx = (tyS * ts + txS) * 3 + c
                            val sr = if (srB != null) 0.5f * (srT[idx] + srB[idx]) else srT[idx]
                            val v = ((bil + (sr - bil) * gain).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                            rgb = (rgb shl 8) or v
                        }
                        coreOut[oy * ow + ox] = (255 shl 24) or rgb
                    }
                }
                out.setPixels(coreOut, 0, ow, cx * s, cy * s, ow, oh)
                done++
                if (done % 10 == 0 || done == tilesX * tilesY) {
                    log("SR ${spec.label}${if (specB != null) " + ${specB.label}" else ""}: tile $done/${tilesX * tilesY} (${(System.currentTimeMillis() - t0) / 1000}s)")
                }
                cx += core
            }
            cy += core
        }
        val pct = if (totalBlocks > 0) 100.0 * guardedBlocks / totalBlocks else 0.0
        log("Fidelity Guard: ${"%.1f".format(pct)}% blocks fell back to plain upscale")
        if (specB != null) log("Ensemble: ${"%.1f".format(100.0 * disagreeBlocks / max(totalBlocks, 1L))}% blocks where the two models disagreed")
        return out
    }
}
