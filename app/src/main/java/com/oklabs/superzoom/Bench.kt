package com.oklabs.superzoom

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/** Times one tile per model on this phone and picks the strongest model that fits a time budget. */
object Bench {
    // assumed quality order (strongest first) -- verify with the Compare screen on real photos
    private val rank = listOf(
        "c2d_purephoto_realplksr_x4_128.tflite",
        "real_esrgan_general_x4v3.tflite",
        "c2c_clearreality_x4_128.tflite",
        "c2b_purephoto_span_x4_128.tflite"
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bench", Context.MODE_PRIVATE)

    fun saved(ctx: Context): Map<String, Long> {
        val m = HashMap<String, Long>()
        for (a in rank) { val v = prefs(ctx).getLong(a, -1L); if (v > 0) m[a] = v }
        return m
    }

    fun run(ctx: Context, log: (String) -> Unit): Map<String, Long> {
        val res = HashMap<String, Long>()
        for (a in rank) {
            try {
                val it = Tfl.load(ctx, a)
                val ins = it.getInputTensor(0).shape()
                val outs = it.getOutputTensor(0).shape()
                val inB = ByteBuffer.allocateDirect(ins[1] * ins[2] * 3 * 4).order(ByteOrder.nativeOrder())
                val outB = ByteBuffer.allocateDirect(outs[1] * outs[2] * 3 * 4).order(ByteOrder.nativeOrder())
                for (i in 0 until ins[1] * ins[2] * 3) inB.putFloat(0.5f)
                inB.rewind(); outB.rewind(); it.run(inB, outB)        // warm-up
                inB.rewind(); outB.rewind()
                val t0 = System.nanoTime()
                it.run(inB, outB)
                val ms = (System.nanoTime() - t0) / 1_000_000
                it.close()
                res[a] = ms
                prefs(ctx).edit().putLong(a, ms).apply()
                log("bench $a: $ms ms per tile")
            } catch (e: Throwable) { log("bench $a failed: ${e.message}") }
        }
        return res
    }

    fun estimateSeconds(msPerTile: Long, w: Int, h: Int, tile: Int = 128): Double {
        val core = tile - 2 * (tile / 16)
        val tiles = ceil(w / core.toDouble()) * ceil(h / core.toDouble())
        return tiles * msPerTile / 1000.0
    }

    /** returns (primary, partner-or-null). budgetSec is the allowed SR time for the whole image. */
    fun pickAuto(ctx: Context, w: Int, h: Int, budgetSec: Double, wantEnsemble: Boolean): Pair<SrSpec, SrSpec?> {
        val b = saved(ctx)
        val specs = Models.sr
        fun spec(a: String) = specs.first { it.asset == a }
        var primary: String? = null
        for (a in rank) {
            val ms = b[a] ?: continue
            if (estimateSeconds(ms, w, h) <= budgetSec) { primary = a; break }
        }
        val p = primary ?: rank.last()
        var partner: String? = null
        if (wantEnsemble) {
            val pms = b[p] ?: 0L
            for (a in rank.reversed()) {
                if (a == p) continue
                val ms = b[a] ?: continue
                if (estimateSeconds(pms + ms, w, h) <= budgetSec * 1.5) { partner = a; break }
            }
        }
        return Pair(spec(p), partner?.let { spec(it) })
    }
}
