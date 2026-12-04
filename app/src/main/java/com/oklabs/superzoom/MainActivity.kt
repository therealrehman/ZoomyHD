package com.oklabs.superzoom

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/** Everything the user has chosen on screen, read at the moment of the click. */
class UiCfg(
    val auto: Boolean, val modelIdx: Int, val ensemble: Boolean, val denoise: Boolean, val sigma: Float,
    val strength: Float, val workSize: Int, val portrait: Boolean, val dehaze: Boolean,
    val frames: Int, val hybridRatio: Float, val multi: Boolean, val smartFaces: Boolean, val lowlight: Boolean, val deblur: Boolean
)

class MainActivity : ComponentActivity() {
    private lateinit var cam: CameraController
    private lateinit var steady: Steady
    private var tv: TextureView? = null
    private val avail by lazy { Models.available(this) }
    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }

    private var busy by mutableStateOf(false)
    private val logLines = mutableStateListOf<String>()
    private val fullLog = ArrayList<String>()
    private var result by mutableStateOf<EnhanceResult?>(null)
    private var hasRef by mutableStateOf(false)

    // live AI view
    private var liveEnabled by mutableStateOf(false)
    private var liveBmp by mutableStateOf<Bitmap?>(null)
    private var live: LiveAi? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var liveBusy = false
    @Volatile private var liveRunning = false
    private val liveTick = object : Runnable {
        override fun run() {
            if (!liveRunning) return
            val t = tv
            if (t != null && t.isAvailable && t.width > 0 && !liveBusy) {
                val full = t.getBitmap(384, (384f * t.height / t.width).toInt().coerceAtLeast(128))
                if (full != null && full.width >= 128 && full.height >= 128) {
                    val crop = Bitmap.createBitmap(full, (full.width - 128) / 2, (full.height - 128) / 2, 128, 128)
                    liveBusy = true
                    Thread {
                        try {
                            val eng = live ?: LiveAi(this@MainActivity).also { live = it }
                            liveBmp = eng.enhance(crop)
                        } catch (e: Throwable) {
                            addLog("live AI error: ${e.message}")
                            liveRunning = false
                        } finally { liveBusy = false }
                    }.start()
                }
            }
            mainHandler.postDelayed(this, 700)
        }
    }

    private fun startLive() { if (!liveRunning) { liveRunning = true; mainHandler.post(liveTick) } }
    private fun stopLive() { liveRunning = false; mainHandler.removeCallbacks(liveTick) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cam = CameraController(this)
        steady = Steady(this)
        hasRef = FaceRef.has(this)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Root() } }
    }

    override fun onPause() { super.onPause(); stopLive(); steady.stop(); cam.close() }

    override fun onResume() {
        super.onResume()
        steady.start()
        val t = tv
        if (t != null && t.isAvailable && hasCam()) cam.open(t)
        if (liveEnabled) startLive()
    }

    private fun hasCam() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun addLog(s: String) {
        synchronized(fullLog) { fullLog.add(s); while (fullLog.size > 400) fullLog.removeAt(0) }
        runOnUiThread {
            logLines.add(s)
            while (logLines.size > 60) logLines.removeAt(0)
        }
    }

    private fun shareLog() {
        val sb = StringBuilder()
        sb.append("OKLabs SuperZoom v1.3 | ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.SDK_INT}\n")
        sb.append(cam.info).append("\n")
        sb.append("benchmark ms/tile: ").append(Bench.saved(this)).append("\n\n")
        synchronized(fullLog) { for (l in fullLog) sb.append(l).append("\n") }
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, sb.toString())
        startActivity(Intent.createChooser(i, "Share log"))
    }

    @Composable
    private fun Root() {
        val r = result
        if (r != null) CompareScreen(r) { result = null } else CameraScreen()
    }

    @Composable
    private fun CameraScreen() {
        var granted by remember { mutableStateOf(hasCam()) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
        LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
        LaunchedEffect(granted) { val t = tv; if (granted && t != null && t.isAvailable) cam.open(t) }

        var auto by remember { mutableStateOf(prefs.getBoolean("auto", true)) }
        var ensemble by remember { mutableStateOf(prefs.getBoolean("ensemble", false)) }
        var hybridRatio by remember { mutableFloatStateOf(prefs.getFloat("hybridRatio", 4f)) }
        var multi by remember { mutableStateOf(prefs.getBoolean("multi", false)) }
        var portrait by remember { mutableStateOf(prefs.getBoolean("portrait", false)) }
        var consent by remember { mutableStateOf(false) }
        var dehaze by remember { mutableStateOf(prefs.getBoolean("dehaze", false)) }
        var deblur by remember { mutableStateOf(prefs.getBoolean("deblur", false)) }
        var smartFaces by remember { mutableStateOf(prefs.getBoolean("smartFaces", true)) }
        var lowlight by remember { mutableStateOf(prefs.getBoolean("lowlight", false)) }
        var modelIdx by remember { mutableIntStateOf(prefs.getInt("modelIdx", 0)) }
        var menu by remember { mutableStateOf(false) }
        var denoise by remember { mutableStateOf(prefs.getBoolean("denoise", false)) }
        var sigma by remember { mutableFloatStateOf(prefs.getFloat("sigma", 10f)) }
        var strength by remember { mutableFloatStateOf(prefs.getFloat("strength", 1f)) }
        var frames by remember { mutableFloatStateOf(prefs.getFloat("frames", 5f)) }
        var workSize by remember { mutableFloatStateOf(prefs.getFloat("workSize", 1024f)) }
        val cfg = { UiCfg(auto, modelIdx, ensemble, denoise, sigma / 255f, strength, workSize.toInt(), portrait, dehaze, frames.toInt(), hybridRatio, multi, smartFaces, lowlight, deblur) }

        Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
            if (!granted) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("Camera permission chahiye", color = Color.White)
                }
                return@Column
            }
            val ps = cam.previewSize
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                AndroidView(
                    modifier = Modifier.aspectRatio(ps.height.toFloat() / ps.width),
                    factory = { c ->
                        TextureView(c).also { v ->
                            tv = v
                            v.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { if (hasCam()) cam.open(v) }
                                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
                                override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { cam.close(); return true }
                                override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
                            }
                        }
                    }
                )
                Text("${"%.1f".format(cam.zoom)}x", color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(8.dp))
                if (steady.available) {
                    val ok = steady.motion < Steady.THRESH
                    Text(if (ok) "STEADY" else "hold still", color = if (ok) Color.Green else Color.Yellow,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp))
                }
                val lb = liveBmp
                if (liveEnabled && lb != null) {
                    Image(bitmap = lb.asImageBitmap(), contentDescription = "live AI view",
                        modifier = Modifier.align(Alignment.BottomEnd).size(150.dp).padding(4.dp))
                }
            }
            Column(Modifier.fillMaxWidth().height(320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
                Text(cam.info, color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                if (cam.status.isNotEmpty()) Text(cam.status, color = Color.Yellow, style = MaterialTheme.typography.labelMedium)
                if (cam.zoomMax > cam.zoomMin)
                    Slider(value = cam.zoom, onValueChange = { cam.zoomTo(it) }, valueRange = cam.zoomMin..cam.zoomMax)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    listOf(1f, 2f, 5f, 10f, cam.zoomMax).distinct().filter { it in cam.zoomMin..cam.zoomMax }.forEach { z ->
                        OutlinedButton(onClick = { cam.zoomTo(z) }) { Text("${"%.0f".format(z)}x") }
                    }
                }
                Box {
                    OutlinedButton(onClick = { menu = true }) { Text("Model: ${if (auto) "Auto (needs BENCHMARK once)" else avail[modelIdx.coerceIn(0, avail.size - 1)].label}") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Auto (best for this phone)") }, onClick = { auto = true; menu = false })
                        avail.forEachIndexed { i, m ->
                            DropdownMenuItem(text = { Text(m.label) }, onClick = { modelIdx = i; auto = false; menu = false })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = liveEnabled, onCheckedChange = { liveEnabled = it; if (it) startLive() else { stopLive(); liveBmp = null } })
                    Text("  Live AI view (center x2)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = smartFaces, onCheckedChange = { smartFaces = it })
                    Text("  Smart scene (chehre par AI kam)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = lowlight, onCheckedChange = { lowlight = it })
                    Text("  Low-light lift (classic)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = deblur, onCheckedChange = { deblur = it })
                    Text("  Deblur (classic sharpen)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = dehaze, onCheckedChange = { dehaze = it })
                    Text("  Dehaze (classic, mild)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = denoise, onCheckedChange = { denoise = it })
                    Text("  Denoise (FFDNet)  sigma ${sigma.toInt()}", color = Color.White)
                }
                if (denoise) Slider(value = sigma, onValueChange = { sigma = it }, valueRange = 3f..40f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = ensemble, onCheckedChange = { ensemble = it })
                    Text("  Ensemble (2 models, disagreement guard)", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = portrait, onCheckedChange = { portrait = it })
                    Text("  Portrait reference (${if (hasRef) "saved" else "none"}) - experimental", color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = consent, onCheckedChange = { consent = it })
                    Text("  Is person ki consent hai (reference save ke liye)", color = Color.White)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(enabled = !busy && cam.ready && consent, onClick = { saveFaceRef(consent) }) { Text("SAVE FACE REF") }
                    OutlinedButton(enabled = !busy && hasRef, onClick = { FaceRef.clear(this@MainActivity); hasRef = false; addLog("face reference deleted") }) { Text("DELETE REF") }
                }
                Text("AI strength ${(strength * 100).toInt()}%", color = Color.White)
                Slider(value = strength, onValueChange = { strength = it }, valueRange = 0f..1f)
                Text("Burst frames ${frames.toInt()}  |  AI input size ${workSize.toInt()}px", color = Color.White)
                Slider(value = frames, onValueChange = { frames = it }, valueRange = 1f..8f, steps = 6)
                Slider(value = workSize, onValueChange = { workSize = it }, valueRange = 512f..1536f, steps = 3)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = multi, onCheckedChange = { multi = it })
                    Text("  Hybrid multi-level (2x, 4x, 8x)", color = Color.White)
                }
                if (!multi) {
                    Text("Hybrid ratio ${"%.1f".format(hybridRatio)}x (higher-zoom shot)", color = Color.White)
                    Slider(value = hybridRatio, onValueChange = { hybridRatio = it }, valueRange = 2f..8f)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Button(enabled = !busy && cam.ready, onClick = { startEnhance(cfg(), false) }) { Text("CLICK + AI") }
                    Button(enabled = !busy && cam.ready, onClick = { startEnhance(cfg(), true) }) { Text("HYBRID SHOT") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(enabled = !busy && cam.ready, onClick = {
                        if (!steady.available) addLog("gyroscope nahi mila")
                        else { addLog("STEADY CLICK armed: phone ko stable rakho..."); steady.armed = { runOnUiThread { startEnhance(cfg(), false) } } }
                    }) { Text("STEADY CLICK") }
                    OutlinedButton(enabled = !busy && cam.ready, onClick = { startAB(cfg()) }) { Text("A/B TEST") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(enabled = !busy && cam.ready, onClick = { startZoomSet() }) { Text("MULTI-ZOOM SET") }
                    OutlinedButton(enabled = !busy, onClick = { startBench() }) { Text("BENCHMARK") }
                    OutlinedButton(onClick = { shareLog() }) { Text("SHARE LOG") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(enabled = !busy && cam.ready, onClick = { startDataCapture() }) { Text("DATA CAPTURE (training pair)") }
                }
                if (busy) Text("Working... (photo save ho rahi hai)", color = Color.Cyan)
                logLines.takeLast(14).forEach { Text(it, color = Color.Gray, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }

    private fun isX4(sp: SrSpec) = !sp.asset.contains("swinir")

    private fun resolve(c: UiCfg, forceEnsemble: Boolean): Settings {
        var spec = avail[c.modelIdx.coerceIn(0, avail.size - 1)]
        var partner: SrSpec? = null
        val wantEns = c.ensemble || forceEnsemble
        if (c.auto) {
            if (Bench.saved(this).isEmpty()) {
                addLog("Auto: benchmark abhi nahi hua -> Real-ESRGAN General (BENCHMARK dabao ek baar)")
                spec = avail[0]
                if (wantEns) partner = avail.firstOrNull { it.asset.contains("span") }
            } else {
                val pr = Bench.pickAuto(this, c.workSize, c.workSize * 3 / 4, 25.0, wantEns)
                spec = pr.first; partner = pr.second
                addLog("Auto picked: ${spec.label}" + (if (partner != null) " + ${partner.label}" else ""))
            }
        } else if (wantEns) {
            if (!isX4(spec)) addLog("ensemble/AB sirf x4 models ke saath (SwinIR x3 ke saath nahi)")
            else partner = avail.firstOrNull { it.asset != spec.asset && isX4(it) && it.asset.contains("span") }
                ?: avail.firstOrNull { it.asset != spec.asset && isX4(it) }
        }
        return Settings(spec, partner, c.denoise, c.sigma, c.strength, c.workSize, c.portrait, c.dehaze, c.smartFaces, c.lowlight, c.deblur)
    }

    private fun savePrefs(c: UiCfg) {
        prefs.edit()
            .putBoolean("auto", c.auto).putInt("modelIdx", c.modelIdx).putBoolean("ensemble", c.ensemble)
            .putBoolean("denoise", c.denoise).putFloat("sigma", c.sigma * 255f).putFloat("strength", c.strength)
            .putFloat("workSize", c.workSize.toFloat()).putBoolean("portrait", c.portrait).putBoolean("dehaze", c.dehaze)
            .putFloat("frames", c.frames.toFloat()).putFloat("hybridRatio", c.hybridRatio).putBoolean("multi", c.multi)
            .putBoolean("smartFaces", c.smartFaces).putBoolean("lowlight", c.lowlight).putBoolean("deblur", c.deblur)
            .apply()
    }

    private fun startEnhance(c: UiCfg, hybrid: Boolean) {
        savePrefs(c)
        busy = true
        val st = resolve(c, false)
        val z = cam.zoom
        addLog("--- capture burst x${c.frames} at ${"%.1f".format(z)}x" + (if (hybrid) " + hybrid" else "") + " ---")
        if (hybrid) {
            val ratios = if (c.multi) listOf(2f, 4f, 8f) else listOf(c.hybridRatio)
            cam.captureHybridMulti(c.frames, ratios) { base, hzs -> process(base, hzs, st) }
        } else {
            cam.captureBurst(c.frames) { base -> process(base, emptyList(), st) }
        }
    }

    private fun process(jpegs: List<ByteArray>, hzs: List<Pair<ByteArray, Float>>, st: Settings) {
        val stamp = System.currentTimeMillis()
        Thread {
            try {
                if (jpegs.isEmpty()) { addLog("no frames captured"); return@Thread }
                val okOrig = Media.saveJpeg(this, jpegs[0], "SZ_${stamp}_ORIGINAL.jpg")
                addLog(if (okOrig) "original saved (SZ_${stamp}_ORIGINAL.jpg)" else "ORIGINAL SAVE FAILED")
                for (hz in hzs) {
                    Media.saveJpeg(this, hz.first, "SZ_${stamp}_HZ_${"%.1f".format(hz.second)}x.jpg")
                    addLog("higher-zoom shot saved (${"%.1f".format(hz.second)}x)")
                }
                val res = Pipeline.enhance(this, jpegs, hzs, st, stamp) { addLog(it) }
                runOnUiThread { result = res }
            } catch (e: Throwable) {
                addLog("ERROR: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runOnUiThread { busy = false }
            }
        }.start()
    }

    private fun startAB(c: UiCfg) {
        savePrefs(c)
        val st = resolve(c, true)
        val partner = st.specB
        if (partner == null) { addLog("A/B ke liye 2 x4 models chahiye (BENCHMARK karo ya x4 model chuno)"); return }
        busy = true
        addLog("--- A/B: ${st.spec.label}  vs  ${partner.label} ---")
        cam.captureBurst(c.frames) { base ->
            val stamp = System.currentTimeMillis()
            Thread {
                try {
                    if (base.isEmpty()) { addLog("no frames captured"); return@Thread }
                    Media.saveJpeg(this, base[0], "SZ_${stamp}_ORIGINAL.jpg")
                    val res = Pipeline.enhanceAB(this, base, st.spec, partner, c.ensemble, st, stamp) { addLog(it) }
                    runOnUiThread { result = res }
                } catch (e: Throwable) {
                    addLog("ERROR: ${e.javaClass.simpleName}: ${e.message}")
                } finally {
                    runOnUiThread { busy = false }
                }
            }.start()
        }
    }

    private fun startDataCapture() {
        busy = true
        val stamp = System.currentTimeMillis()
        val z0 = cam.zoom
        addLog("--- data capture: ek jodi (kam zoom + 4x zyada zoom), camera still rakho ---")
        cam.captureHybridMulti(1, listOf(4f)) { base, hzs ->
            Thread {
                try {
                    if (base.isNotEmpty()) Media.saveJpeg(this, base[0], "SZ_DATA_${stamp}_z${"%.1f".format(z0)}x.jpg")
                    for (hz in hzs) Media.saveJpeg(this, hz.first, "SZ_DATA_${stamp}_z${"%.1f".format(z0 * hz.second)}x.jpg")
                    addLog("data pair saved (${1 + hzs.size} files). Sirf tele lens wale phone par asli training value hai.")
                } catch (e: Throwable) {
                    addLog("data capture error: ${e.message}")
                } finally {
                    runOnUiThread { busy = false }
                }
            }.start()
        }
    }

    private fun startBench() {
        busy = true
        addLog("--- benchmark (har model ka ek tile) ---")
        Thread {
            try { Bench.run(this) { addLog(it) } } catch (e: Throwable) { addLog("bench error: ${e.message}") }
            runOnUiThread { busy = false }
        }.start()
    }

    private fun saveFaceRef(consent: Boolean) {
        if (!consent) { addLog("pehle consent switch ON karo"); return }
        busy = true
        addLog("--- face reference: chehra close aur saaf rakho ---")
        cam.captureBurst(1) { list ->
            Thread {
                try {
                    if (list.isEmpty()) { addLog("no frame"); return@Thread }
                    val bmp = BurstMerge.decode(list[0], 1536)
                    val f = FaceDetector.detect(this, bmp) { addLog(it) }
                    if (f == null) addLog("chehra nahi mila: aur close aur roshni mein try karo")
                    else {
                        FaceRef.save(this, bmp, f)
                        runOnUiThread { hasRef = true }
                        addLog("face reference saved (sirf app ke andar, private). face ${f.w.toInt()}px wide")
                    }
                } catch (e: Throwable) {
                    addLog("ref error: ${e.message}")
                } finally {
                    runOnUiThread { busy = false }
                }
            }.start()
        }
    }

    private fun startZoomSet() {
        busy = true
        val stamp = System.currentTimeMillis()
        val zs = listOf(1f, 2f, 3f, 5f, 8f, 10f, 20f).filter { it >= cam.zoomMin && it <= cam.zoomMax }
        addLog("--- multi-zoom set: ${zs.joinToString { "%.0fx".format(it) }} ---")
        cam.captureZoomSet(zs, { z, bytes ->
            val ok = Media.saveJpeg(this, bytes, "SZ_SET_${stamp}_z${"%.0f".format(z)}x.jpg")
            addLog((if (ok) "saved " else "FAILED ") + "zoom ${"%.0f".format(z)}x (${bytes.size / 1024} KB)")
        }, {
            addLog("multi-zoom set done")
            runOnUiThread { busy = false }
        })
    }

    @Composable
    private fun CompareScreen(r: EnhanceResult, onClose: () -> Unit) {
        var split by remember { mutableFloatStateOf(0.5f) }
        var oneToOne by remember { mutableStateOf(false) }
        val scale = max(1, r.ai.width / r.lr.width)
        val dispW = 1080
        val pair = remember(oneToOne) {
            val alt = r.alt
            if (!oneToOne) {
                val dh = (dispW.toFloat() * r.ai.height / r.ai.width).toInt()
                val leftSrc = alt ?: r.lr
                Pair(Bitmap.createScaledBitmap(leftSrc, dispW, dh, true), Bitmap.createScaledBitmap(r.ai, dispW, dh, true))
            } else {
                val cw = min(dispW, r.ai.width)
                val chh = min(dispW, r.ai.height)
                val x0 = (r.ai.width - cw) / 2
                val y0 = (r.ai.height - chh) / 2
                val right = Bitmap.createBitmap(r.ai, x0, y0, cw, chh)
                if (alt != null) {
                    Pair(Bitmap.createBitmap(alt, x0, y0, cw, chh), right)
                } else {
                    val sub = Bitmap.createBitmap(r.lr, x0 / scale, y0 / scale, max(1, cw / scale), max(1, chh / scale))
                    Pair(Bitmap.createScaledBitmap(sub, cw, chh, true), right)
                }
            }
        }
        val left = remember(pair) { pair.first.asImageBitmap() }
        val right = remember(pair) { pair.second.asImageBitmap() }
        Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().verticalScroll(rememberScrollState())) {
            Text("LEFT: ${r.labelL}   |   RIGHT: ${r.labelR}", color = Color.White, modifier = Modifier.padding(8.dp))
            Canvas(
                Modifier.fillMaxWidth().aspectRatio(pair.first.width.toFloat() / pair.first.height)
                    .pointerInput(Unit) {
                        detectDragGestures { change, _ -> split = (change.position.x / size.width).coerceIn(0f, 1f) }
                    }
            ) {
                val dst = IntSize(size.width.toInt(), size.height.toInt())
                drawImage(left, dstSize = dst)
                clipRect(left = size.width * split) { drawImage(right, dstSize = dst) }
                drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), 3f)
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { oneToOne = !oneToOne }) { Text(if (oneToOne) "Fit" else "1:1 center crop") }
                OutlinedButton(onClick = { shareLog() }) { Text("SHARE LOG") }
                Button(onClick = onClose) { Text("Close") }
            }
            Text("Saved: ${r.name}  (${r.ai.width}x${r.ai.height}). AI-reconstructed detail is not optical detail.",
                color = Color.LightGray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp))
            logLines.takeLast(12).forEach { Text(it, color = Color.Gray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp)) }
        }
    }
}
