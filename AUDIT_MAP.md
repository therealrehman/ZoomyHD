# Audit map : feature -> code -> status -> phone par kaise verify karein

Status: BUILT = likha gaya + logic Python mein check hua | UNTESTED-ON-PHONE = phone par chalna baqi | EXPERIMENTAL | NOT BUILT

| # | Feature | Code file | Status | Phone par verify |
|---|---|---|---|---|
| 1 | Live preview + hardware zoom | CameraController | UNTESTED-ON-PHONE | zoom slider chale, preview saaf |
| 2 | Original hamesha pehle save | MainActivity.process | UNTESTED-ON-PHONE | gallery mein SZ_*_ORIGINAL.jpg |
| 3 | Burst capture (1-8 frames) | CameraController.captureBurst | UNTESTED-ON-PHONE | log: "decoded N frames" |
| 4 | Burst align + ghost reject + merge | BurstMerge | BUILT (Python: shifts 4/4, +5.8 dB) | log: "merged k/N frames" |
| 5 | Denoise FFDNet | Denoiser | BUILT (+11.7 dB test) | log: "Denoise done" |
| 6 | Tiled SR, 5 built-in + drop-in models | SrEngine, Models | BUILT (seams tiny) | log: "SR ... tile n/m" |
| 7 | Fidelity Guard (LR-consistency + face cap) | SrEngine | BUILT (LR guard kam trigger hota hai) | log: "Fidelity Guard: x%" |
| 8 | Ensemble (2 models) + adaptive disagreement guard | SrEngine | BUILT (thresholds tuned on 4 images) | Ensemble ON, log "disagreed" 0-12% |
| 9 | Benchmark + Auto model | Bench | UNTESTED-ON-PHONE | BENCHMARK, phir Model=Auto |
| 10 | Thermal guard + OOM retry | Pipeline | UNTESTED-ON-PHONE | garam phone par log "PHONE IS HOT" |
| 11 | Before/after slider, 1:1 crop | MainActivity.CompareScreen | UNTESTED-ON-PHONE | slider drag |
| 12 | A/B (model vs model, single vs ensemble) | Pipeline.enhanceAB | UNTESTED-ON-PHONE | A/B TEST |
| 13 | Hybrid zoom (1 ya 3 shots, scale+rot+shift, gain test) | Hybrid, CameraController | EXPERIMENTAL | log: detailGain, "adds NO real detail" |
| 14 | Portrait Reference (BlazeFace + landmark transfer) | Face | EXPERIMENTAL (decoding verified on real face) | SAVE FACE REF, Portrait ON |
| 15 | Smart scene (face par AI cap) | SrEngine, Pipeline | BUILT | log: "smart scene: face found" |
| 16 | Steady click (gyro) | Steady | UNTESTED-ON-PHONE | STEADY CLICK |
| 17 | Live AI view (FSRCNN) | LiveAi | UNTESTED-ON-PHONE | switch ON, corner window |
| 18 | Classic stages: dehaze, low-light, deblur | Dehaze, LowLight, Deblur | BUILT (visual check baqi) | switches, log lines |
| 19 | Settings yaad rakhna | MainActivity.savePrefs | UNTESTED-ON-PHONE | app band/khol kar switches wahi |
| 20 | Share log | MainActivity.shareLog | UNTESTED-ON-PHONE | SHARE LOG |
| 21 | Data capture (training pair) | MainActivity.startDataCapture | UNTESTED-ON-PHONE | SZ_DATA_* files |
| 22 | Multi-zoom set | CameraController.captureZoomSet | UNTESTED-ON-PHONE | SZ_SET_* files |
| 23 | RAW burst | - | NOT BUILT | - |
| 24 | Custom model training | - | NOT BUILT (DATA CAPTURE data deta hai) | - |
| 25 | License verification | LICENSES.md | NOT DONE | release se pehle |

## Drop-in models (bina rebuild)
Phone ke `Android/data/com.oklabs.superzoom/files/models/` folder mein file rakho:
- `real_esrgan_x4plus.tflite` (tumhari zip mein hai, 67 MB) -> menu mein "Real-ESRGAN x4plus" aayega
- `custom_x4_128.tflite` -> koi bhi naya x4 model (NHWC float RGB 0..1, 128px tile) -> menu mein "CUSTOM"
App dobara kholo.

## Audit ke waqt kya dekhna hai
1. Pehle build + install + BENCHMARK + ek CLICK + AI + SHARE LOG.
2. Har row ko upar wali table se tick karo (kaam kiya / nahi kiya / crash).
3. Jo fail ho, mujhe log bhejo, main us row ko theek karunga.
