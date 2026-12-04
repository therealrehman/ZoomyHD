# OKLabs AI Super Zoom v1.3-test : kya hua, kya baqi hai

## DONE
Phase 1  Camera2 preview, hardware zoom, burst capture, original pehle save, multi-zoom set
Phase 2  Burst merge, FFDNet denoise, 5 SR models (tiling), Fidelity Guard, Ensemble (2 models +
         disagreement guard), Benchmark + Auto model, thermal guard, OOM retry, before/after slider
Phase 3  Portrait Reference (BlazeFace, consent, private, landmark alignment, detail transfer) EXPERIMENTAL
Phase 4  Hybrid zoom (1 ya 3 zyada-zoom shots, scale+shift alignment, real-detail gain test, feathered blend)
Phase 5  STEADY CLICK, LIVE AI VIEW, A/B TEST, DEHAZE, SHARE LOG
Phase 7  DROP-IN MODELS (x4plus/custom bina rebuild), CLASSIC DEBLUR, Hybrid rotation refine, settings yaad rakhna, AUDIT_MAP.md
Phase 6  SMART SCENE (chehre par AI strength 55% tak), LOW-LIGHT LIFT (classic + denoise force),
         A/B mein "single vs ensemble" mode (Ensemble switch ON ho to), DATA CAPTURE (training pair),
         Hybrid scale refine, LICENSES.md

## TESTED (Python mein, asli models par, Kotlin logic ka port)
- SR tiling + stitching: seams tiny; overlap 8 -> 12 px kiya
- Ensemble disagreement guard: pehle 50%+ blocks galat flag karta tha -> adaptive banaya (ab 0-12%)
- Burst alignment + merge: asli shifts 4 mein se 4 sahi mile; noise 25.7 -> 31.5 dB (5 frames)
- BlazeFace decoding: asli chehre par sahi
- ONNX/Torch se TFLite conversion: har model ka output original se match

## NAHI HUA (baqi)
- RAW burst (device-specific)
- Portrait ka asli reference-SR model (abhi heuristic)
- Custom model training (DATA CAPTURE sirf data jama karta hai)
- Licenses ki asli verification

## RISKS
- MainActivity (Compose) aur Gradle build compile nahi hue (Android SDK nahi); baqi 14 Kotlin files compile-check pass.
- Kotlin code phone par chala nahi; logic Python port se check hua.
- Thresholds (guard, portrait NCC, hybrid gain 1.25) real photos par tune honge.
