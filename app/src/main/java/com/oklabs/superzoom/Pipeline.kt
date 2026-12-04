package com.oklabs.superzoom

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager

class EnhanceResult(
    val lr: Bitmap, val ai: Bitmap, val name: String,
    val alt: Bitmap? = null,
    val labelL: String = "plain digital zoom (burst-merged)",
    val labelR: String = "AI enhanced"
)

class Settings(
    val spec: SrSpec,
    val specB: SrSpec?,
    val denoise: Boolean,
    val sigma: Float,
    val strength: Float,
    val longSide: Int,
    val portrait: Boolean,
    val dehaze: Boolean,
    val smartFaces: Boolean,
    val lowlight: Boolean,
    val deblur: Boolean
)

/**
 * Burst merge -> (dehaze) -> (denoise) -> tiled SR (+ensemble, Fidelity Guard) -> hybrid-zoom fusion -> portrait reference -> save.
 * Originals are saved by the caller first.
 */
object Pipeline {
    private fun hot(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    private fun prepare(ctx: Context, frames: List<ByteArray>, st: Settings, longSide: Int, log: (String) -> Unit): Bitmap {
        val decoded = ArrayList<Bitmap>()
        for (b in frames) {
            try { decoded.add(BurstMerge.decode(b, longSide)) } catch (e: Exception) { log("decode failed: ${e.message}") }
        }
        if (decoded.isEmpty()) throw IllegalStateException("no frames decoded")
        log("decoded ${decoded.size} frames at ${decoded[0].width}x${decoded[0].height}")
        var lr = BurstMerge.merge(decoded, log)
        var lifted = false
        if (st.lowlight) {
            try { val l = LowLight.lift(lr, log); if (l != null) { lr = l; lifted = true } } catch (e: Throwable) { log("low-light failed, skipped: ${e.message}") }
        }
        if (st.dehaze) {
            try { lr = Dehaze.run(lr, 0.7f, log) } catch (e: Throwable) { log("dehaze failed, skipped: ${e.message}") }
        }
        if (st.denoise || lifted) {
            val d = Denoiser(ctx)
            val sg = if (lifted) maxOf(st.sigma, 12f / 255f) else st.sigma
            try { lr = d.run(lr, sg, log) } catch (e: Throwable) { log("denoise failed, skipped: ${e.message}") } finally { d.close() }
        }
        if (st.deblur) {
            try { lr = Deblur.run(lr, 0.6f, log) } catch (e: Throwable) { log("deblur failed, skipped: ${e.message}") }
        }
        return lr
    }

    fun enhance(
        ctx: Context, frames: List<ByteArray>, hzs: List<Pair<ByteArray, Float>>,
        st: Settings, stamp: Long, log: (String) -> Unit
    ): EnhanceResult {
        var longSide = st.longSide
        var partner = st.specB
        if (hot(ctx)) {
            log("PHONE IS HOT: ensemble off, smaller AI size")
            partner = null
            longSide = minOf(longSide, 768)
        }
        try {
            return enhanceOnce(ctx, frames, hzs, st, partner, longSide, stamp, log)
        } catch (e: OutOfMemoryError) {
            log("out of memory -> retrying smaller (640px, no ensemble)")
            System.gc()
            return enhanceOnce(ctx, frames, hzs, st, null, 640, stamp, log)
        }
    }

    private fun enhanceOnce(
        ctx: Context, frames: List<ByteArray>, hzs: List<Pair<ByteArray, Float>>,
        st: Settings, partner: SrSpec?, longSide: Int, stamp: Long, log: (String) -> Unit
    ): EnhanceResult {
        val t0 = System.currentTimeMillis()
        val lr = prepare(ctx, frames, st, longSide, log)
        var face: FaceBox? = null
        if (st.smartFaces || st.portrait) {
            try { face = FaceDetector.detect(ctx, lr, log) } catch (e: Throwable) { log("face detect failed: ${e.message}") }
            if (face != null && st.smartFaces) log("smart scene: face found, AI strength capped to 55% on the face (less invented detail)")
        }
        var eng: SrEngine
        try {
            eng = SrEngine(ctx, st.spec, partner)
        } catch (e: Throwable) {
            log("ensemble setup failed (${e.message}); using single model")
            eng = SrEngine(ctx, st.spec, null)
        }
        val ai: Bitmap
        val scale: Int
        try {
            ai = eng.run(lr, st.strength, log, if (st.smartFaces) face else null, 0.55f)
            scale = eng.scale
        } finally { eng.close() }

        var hybridDone = false
        for (hz in hzs.sortedBy { it.second }) {
            if (hz.second > 1.1f) {
                try { if (Hybrid.fuse(ai, lr, hz.first, hz.second, log)) hybridDone = true } catch (e: Throwable) { log("hybrid failed: ${e.message}") }
            }
        }
        if (st.portrait && !hybridDone) {
            try {
                val ref = FaceRef.load(ctx)
                val f = face
                if (ref == null) log("portrait: no saved reference (skipped)")
                else if (f == null) log("portrait: no face found in this shot")
                else {
                    log("portrait: face found (score ${"%.2f".format(f.score)}, ${f.w.toInt()}px wide in working frame)")
                    FaceTransfer.apply(ai, scale, f, ref, log)
                }
            } catch (e: Throwable) { log("portrait failed: ${e.message}") }
        }
        val tag = st.spec.asset.substringBefore(".tflite").take(18)
        val name = "SZ_${stamp}_AI_$tag.jpg"
        val ok = Media.saveBitmap(ctx, ai, name, 95)
        log((if (ok) "saved $name " else "SAVE FAILED ") + "${ai.width}x${ai.height}, total ${(System.currentTimeMillis() - t0) / 1000}s")
        return EnhanceResult(lr, ai, name)
    }

    /** Same merged frame through two setups side by side: model A vs model B, or (ensembleMode) A alone vs A+B ensemble. */
    fun enhanceAB(
        ctx: Context, frames: List<ByteArray>, a: SrSpec, b: SrSpec, ensembleMode: Boolean,
        st: Settings, stamp: Long, log: (String) -> Unit
    ): EnhanceResult {
        val t0 = System.currentTimeMillis()
        val longSide = if (hot(ctx)) minOf(st.longSide, 768) else st.longSide
        val lr = prepare(ctx, frames, st, longSide, log)
        var face: FaceBox? = null
        if (st.smartFaces) { try { face = FaceDetector.detect(ctx, lr, log) } catch (e: Throwable) { log("face detect failed: ${e.message}") } }
        val ea = SrEngine(ctx, a, null)
        val aiA: Bitmap
        try { aiA = ea.run(lr, st.strength, log, face, 0.55f) } finally { ea.close() }
        val eb = if (ensembleMode) SrEngine(ctx, a, b) else SrEngine(ctx, b, null)
        val aiB: Bitmap
        try { aiB = eb.run(lr, st.strength, log, face, 0.55f) } finally { eb.close() }
        val na = "SZ_${stamp}_AB_A_${a.asset.substringBefore(".tflite").take(14)}.jpg"
        val nb = "SZ_${stamp}_AB_B_${(if (ensembleMode) "ens_" else "") + b.asset.substringBefore(".tflite").take(14)}.jpg"
        Media.saveBitmap(ctx, aiA, na, 95)
        Media.saveBitmap(ctx, aiB, nb, 95)
        log("A/B saved: $na | $nb  (total ${(System.currentTimeMillis() - t0) / 1000}s)")
        val labelB = if (ensembleMode) "B: ensemble ${a.label} + ${b.label}" else "B: ${b.label}"
        val labelA = if (ensembleMode) "A: single ${a.label}" else "A: ${a.label}"
        return EnhanceResult(lr, aiB, nb, aiA, labelA, labelB)
    }
}
