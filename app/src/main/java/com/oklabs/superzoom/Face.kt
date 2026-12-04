package com.oklabs.superzoom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Face box in source-bitmap pixels. kp = 6 keypoints (x,y) x6: r-eye, l-eye, nose, mouth, r-ear, l-ear. */
class FaceBox(val score: Float, val cx: Float, val cy: Float, val w: Float, val h: Float, val kp: FloatArray)

object FaceDetector {
    private class Cfg(val asset: String, val size: Int, val fm: IntArray, val per: IntArray)

    private val short = Cfg("blaze_face_short_range.tflite", 128, intArrayOf(16, 8), intArrayOf(2, 6))
    private val full = Cfg("blaze_face_full_range.tflite", 192, intArrayOf(48), intArrayOf(1))

    private fun anchors(c: Cfg): FloatArray {
        val list = ArrayList<Float>()
        for (l in c.fm.indices) {
            val f = c.fm[l]
            for (y in 0 until f) for (x in 0 until f) for (a in 0 until c.per[l]) {
                list.add((x + 0.5f) / f); list.add((y + 0.5f) / f)
            }
        }
        return list.toFloatArray()
    }

    private fun sigmoid(v: Float): Float { val c = v.coerceIn(-50f, 50f); return 1f / (1f + exp(-c)) }

    private fun detectWith(ctx: Context, src: Bitmap, c: Cfg, minScore: Float): FaceBox? {
        val it: Interpreter = Tfl.load(ctx, c.asset)
        try {
            val s = c.size
            val sc = s.toFloat() / max(src.width, src.height)
            val dw = (src.width * sc).toInt().coerceAtLeast(1)
            val dh = (src.height * sc).toInt().coerceAtLeast(1)
            val padX = (s - dw) / 2f
            val padY = (s - dh) / 2f
            val sq = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val cv = Canvas(sq)
            cv.drawColor(0xFF000000.toInt())
            cv.drawBitmap(Bitmap.createScaledBitmap(src, dw, dh, true), padX, padY, Paint(Paint.FILTER_BITMAP_FLAG))
            val px = IntArray(s * s)
            sq.getPixels(px, 0, s, 0, 0, s, s)
            val inB = ByteBuffer.allocateDirect(s * s * 3 * 4).order(ByteOrder.nativeOrder())
            for (p in px) {
                inB.putFloat(((p shr 16) and 255) / 127.5f - 1f)
                inB.putFloat(((p shr 8) and 255) / 127.5f - 1f)
                inB.putFloat((p and 255) / 127.5f - 1f)
            }
            inB.rewind()
            val an = anchors(c)
            val n = an.size / 2
            var regIdx = -1
            var scoreIdx = -1
            for (i in 0 until it.outputTensorCount) {
                val sh = it.getOutputTensor(i).shape()
                if (sh.size == 3 && sh[1] == n && sh[2] == 16) regIdx = i
                if (sh.size == 3 && sh[1] == n && sh[2] == 1) scoreIdx = i
            }
            if (regIdx < 0 || scoreIdx < 0) return null
            val regs = Array(1) { Array(n) { FloatArray(16) } }
            val scs = Array(1) { Array(n) { FloatArray(1) } }
            val outs = HashMap<Int, Any>()
            outs[regIdx] = regs
            outs[scoreIdx] = scs
            it.runForMultipleInputsOutputs(arrayOf<Any>(inB), outs)
            var best = -1
            var bs = minScore
            for (i in 0 until n) { val v = sigmoid(scs[0][i][0]); if (v > bs) { bs = v; best = i } }
            if (best < 0) return null
            val r = regs[0][best]
            val ax = an[best * 2]
            val ay = an[best * 2 + 1]
            fun toX(nx: Float) = (nx * s - padX) / sc
            fun toY(ny: Float) = (ny * s - padY) / sc
            val cx = toX(r[0] / s + ax)
            val cy = toY(r[1] / s + ay)
            val w = r[2] / sc
            val h = r[3] / sc
            val kp = FloatArray(12)
            for (k in 0 until 6) { kp[k * 2] = toX(r[4 + k * 2] / s + ax); kp[k * 2 + 1] = toY(r[5 + k * 2] / s + ay) }
            return FaceBox(bs, cx, cy, w, h, kp)
        } finally { it.close() }
    }

    /** Best face by score, trying both detectors (short-range for large faces, full-range for small/far ones). */
    fun detect(ctx: Context, src: Bitmap, log: (String) -> Unit): FaceBox? {
        var best: FaceBox? = null
        for (c in listOf(short, full)) {
            try {
                val f = detectWith(ctx, src, c, 0.55f)
                if (f != null && (best == null || f.score > best.score)) best = f
            } catch (e: Throwable) { log("face detector ${c.asset} failed: ${e.message}") }
        }
        return best
    }
}

class FaceRefData(val bmp: Bitmap, val kp: FloatArray, val faceW: Float)

/** Private storage for the user's saved reference close-up (needs explicit consent switch in the UI). */
object FaceRef {
    private fun dir(ctx: Context): File { val d = File(ctx.filesDir, "refs"); d.mkdirs(); return d }

    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }

    fun has(ctx: Context): Boolean = File(dir(ctx), "ref.png").exists()

    fun save(ctx: Context, src: Bitmap, f: FaceBox): Boolean {
        val half = max(f.w, f.h) * 0.8f
        val x0 = (f.cx - half).toInt().coerceIn(0, src.width - 2)
        val y0 = (f.cy - half).toInt().coerceIn(0, src.height - 2)
        val x1 = (f.cx + half).toInt().coerceIn(x0 + 1, src.width)
        val y1 = (f.cy + half).toInt().coerceIn(y0 + 1, src.height)
        val crop = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0)
        clear(ctx)
        File(dir(ctx), "ref.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val sb = StringBuilder()
        for (k in 0 until 6) sb.append(f.kp[k * 2] - x0).append(',').append(f.kp[k * 2 + 1] - y0).append(';')
        sb.append("|").append(f.w)
        File(dir(ctx), "ref.txt").writeText(sb.toString())
        return true
    }

    fun load(ctx: Context): FaceRefData? {
        val pf = File(dir(ctx), "ref.png")
        val tf = File(dir(ctx), "ref.txt")
        if (!pf.exists() || !tf.exists()) return null
        val bmp = android.graphics.BitmapFactory.decodeFile(pf.absolutePath) ?: return null
        val parts = tf.readText().split("|")
        val kp = FloatArray(12)
        val pts = parts[0].split(";").filter { it.isNotEmpty() }
        for (k in 0 until min(6, pts.size)) {
            val xy = pts[k].split(",")
            kp[k * 2] = xy[0].toFloat(); kp[k * 2 + 1] = xy[1].toFloat()
        }
        return FaceRefData(bmp, kp, parts[1].toFloat())
    }
}

/**
 * EXPERIMENTAL reference-assisted detail transfer. The reference face is warped onto the target face
 * (affine from eyes+mouth), and only the high-frequency detail is blended in when the low-frequency
 * structure of both agrees (pose/lighting similar). Otherwise nothing is changed.
 */
object FaceTransfer {
    private fun solveAffine(src: FloatArray, dst: FloatArray): FloatArray? {
        val x0 = src[0]; val y0 = src[1]; val x1 = src[2]; val y1 = src[3]; val x2 = src[4]; val y2 = src[5]
        val det = x0 * (y1 - y2) - y0 * (x1 - x2) + (x1 * y2 - x2 * y1)
        if (abs(det) < 1e-3f) return null
        fun sol(v0: Float, v1: Float, v2: Float): FloatArray {
            val a = (v0 * (y1 - y2) - y0 * (v1 - v2) + (v1 * y2 - v2 * y1)) / det
            val b = (x0 * (v1 - v2) - v0 * (x1 - x2) + (x1 * v2 - x2 * v1)) / det
            val c = (x0 * (y1 * v2 - y2 * v1) - y0 * (x1 * v2 - x2 * v1) + v0 * (x1 * y2 - x2 * y1)) / det
            return floatArrayOf(a, b, c)
        }
        val r1 = sol(dst[0], dst[2], dst[4])
        val r2 = sol(dst[1], dst[3], dst[5])
        return floatArrayOf(r1[0], r1[1], r1[2], r2[0], r2[1], r2[2])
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

    fun apply(ai: Bitmap, scale: Int, face: FaceBox, ref: FaceRefData, log: (String) -> Unit): Boolean {
        val half = max(face.w, face.h) * scale * 0.75f
        val rx0 = (face.cx * scale - half).toInt().coerceIn(0, ai.width - 8)
        val ry0 = (face.cy * scale - half).toInt().coerceIn(0, ai.height - 8)
        val rx1 = (face.cx * scale + half).toInt().coerceIn(rx0 + 8, ai.width)
        val ry1 = (face.cy * scale + half).toInt().coerceIn(ry0 + 8, ai.height)
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        if (rw * rh > 4_000_000) { log("portrait: face region too large, skipped"); return false }
        val f = min(1f, (face.w * scale) / ref.faceW)
        val shrink = f < 0.98f
        val refB = if (shrink) Bitmap.createScaledBitmap(ref.bmp, max(8, (ref.bmp.width * f).toInt()), max(8, (ref.bmp.height * f).toInt()), true) else ref.bmp
        val kpR = FloatArray(12) { ref.kp[it] * (if (shrink) f else 1f) }
        val pairs = intArrayOf(0, 1, 3)
        val s3 = FloatArray(6)
        val d3 = FloatArray(6)
        for (i in 0 until 3) {
            s3[i * 2] = kpR[pairs[i] * 2]; s3[i * 2 + 1] = kpR[pairs[i] * 2 + 1]
            d3[i * 2] = face.kp[pairs[i] * 2] * scale - rx0; d3[i * 2 + 1] = face.kp[pairs[i] * 2 + 1] * scale - ry0
        }
        val m = solveAffine(d3, s3)
        if (m == null) { log("portrait: degenerate landmarks, skipped"); return false }
        val rp = IntArray(refB.width * refB.height)
        refB.getPixels(rp, 0, refB.width, 0, 0, refB.width, refB.height)
        val tp = IntArray(rw * rh)
        ai.getPixels(tp, 0, rw, rx0, ry0, rw, rh)
        val tl = FloatArray(rw * rh)
        val rl = FloatArray(rw * rh)
        val valid = BooleanArray(rw * rh)
        val refW = refB.width
        fun lum(xx: Int, yy: Int): Float {
            val q = rp[yy * refW + xx]
            return 0.299f * ((q shr 16) and 255) + 0.587f * ((q shr 8) and 255) + 0.114f * (q and 255)
        }
        for (y in 0 until rh) for (x in 0 until rw) {
            val sx = m[0] * x + m[1] * y + m[2]
            val sy = m[3] * x + m[4] * y + m[5]
            val i = y * rw + x
            val p = tp[i]
            tl[i] = 0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
            if (sx >= 0 && sy >= 0 && sx < refB.width - 1 && sy < refB.height - 1) {
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val fx = sx - x0
                val fy = sy - y0
                rl[i] = (lum(x0, y0) * (1 - fx) + lum(x0 + 1, y0) * fx) * (1 - fy) + (lum(x0, y0 + 1) * (1 - fx) + lum(x0 + 1, y0 + 1) * fx) * fy
                valid[i] = true
            }
        }
        val rad = max(2, min(rw, rh) / 24)
        val tLow = boxBlur(tl, rw, rh, rad)
        val rLow = boxBlur(rl, rw, rh, rad)
        var n = 0
        var mt = 0.0
        var mr = 0.0
        for (i in tl.indices) if (valid[i]) { mt += tLow[i]; mr += rLow[i]; n++ }
        if (n < 500) { log("portrait: reference covers too little of the face, skipped"); return false }
        mt /= n; mr /= n
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for (i in tl.indices) if (valid[i]) {
            val a = tLow[i] - mt
            val b = rLow[i] - mr
            sxy += a * b; sxx += a * a; syy += b * b
        }
        val ncc = sxy / sqrt(sxx * syy + 1e-9)
        if (ncc < 0.70) { log("portrait: pose/lighting differs too much (NCC ${"%.2f".format(ncc)}), skipped to avoid wrong detail"); return false }
        val cxm = rw / 2f
        val cym = rh / 2f
        val out = tp.copyOf()
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x
            if (!valid[i]) continue
            val dx = (x - cxm) / (rw / 2f)
            val dy = (y - cym) / (rh / 2f)
            val d2 = dx * dx + dy * dy
            if (d2 >= 1f) continue
            val mask = (1f - d2).coerceIn(0f, 1f) * 0.35f
            val delta = mask * ((rl[i] - rLow[i]) - (tl[i] - tLow[i]))
            val p = tp[i]
            val r = (((p shr 16) and 255) + delta).toInt().coerceIn(0, 255)
            val g = (((p shr 8) and 255) + delta).toInt().coerceIn(0, 255)
            val b = ((p and 255) + delta).toInt().coerceIn(0, 255)
            out[i] = (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        ai.setPixels(out, 0, rw, rx0, ry0, rw, rh)
        log("portrait: reference-assisted detail applied (NCC ${"%.2f".format(ncc)}, strength 35%) -- EXPERIMENTAL")
        return true
    }
}
