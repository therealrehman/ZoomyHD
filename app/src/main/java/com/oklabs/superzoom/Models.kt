package com.oklabs.superzoom

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class SrSpec(val label: String, val asset: String)

object Models {
    /** Built-in slots (files are inside the APK). */
    val sr = listOf(
        SrSpec("Real-ESRGAN General x4v3 (balanced)", "real_esrgan_general_x4v3.tflite"),
        SrSpec("SPAN x4 (fastest)", "c2b_purephoto_span_x4_128.tflite"),
        SrSpec("ClearReality x4 (fast)", "c2c_clearreality_x4_128.tflite"),
        SrSpec("RealPLKSR x4 (heavy, slow)", "c2d_purephoto_realplksr_x4_128.tflite"),
        SrSpec("SwinIR-S x3 (fidelity)", "c3_swinir_s_x3_64.tflite")
    )

    /** Optional drop-in slots: copy the file into <phone>/Android/data/com.oklabs.superzoom/files/models/ (no rebuild). */
    val optional = listOf(
        SrSpec("Real-ESRGAN x4plus (heaviest, drop-in file)", "real_esrgan_x4plus.tflite"),
        SrSpec("CUSTOM model (drop-in custom_x4_128.tflite)", "custom_x4_128.tflite")
    )

    const val DENOISE = "c4_ffdnet_color_256.tflite"

    fun externalDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models")

    fun existsAnywhere(ctx: Context, asset: String): Boolean {
        if (File(externalDir(ctx), asset).exists()) return true
        return try { ctx.assets.list("models")?.contains(asset) == true } catch (e: Exception) { false }
    }

    /** Built-in models + any drop-in model that is actually present. */
    fun available(ctx: Context): List<SrSpec> {
        try { externalDir(ctx).mkdirs() } catch (e: Exception) { }
        return sr + optional.filter { existsAnywhere(ctx, it.asset) }
    }
}

object Tfl {
    fun load(ctx: Context, asset: String): Interpreter {
        val ext = File(Models.externalDir(ctx), asset)
        val bytes = if (ext.exists()) ext.readBytes() else ctx.assets.open("models/$asset").use { it.readBytes() }
        val bb = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        bb.put(bytes)
        bb.rewind()
        val opt = Interpreter.Options()
        opt.setNumThreads(4)
        return Interpreter(bb, opt)
    }
}
