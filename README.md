# OKLabs AI Super Zoom (test build 1.3)

Status: STATUS.md dekho (kya hua / kya baqi).


Camera2 + burst merge + on-device AI cascade (FFDNet denoise -> tiled SR -> Fidelity Guard).

## GitHub par push (ek hi baar)
1. GitHub par naya khali repo banao.
2. Is zip ko khol kar andar ka saara kaam (app/, .github/, build.gradle.kts, settings.gradle.kts ...) repo ki root mein daalo.
3. Push karo. `.github/workflows/build.yml` khud APK banayega.
4. Repo -> Actions -> "Build APK" -> run -> neeche Artifacts -> `superzoom-debug-apk` download -> unzip -> APK install.

Agar build fail ho: Actions ka error text (red wala hissa) bhej do.

## Test kaise karein
- "CLICK + AI": burst leta hai, original save, phir AI. Result par left/right slider aata hai.
- "HYBRID SHOT": burst + ek zyada-zoom shot; agar tele lens ho to asli detail fuse hota hai, warna log mein likhta hai ke gain nahi.
- "BENCHMARK": ek baar dabao, phir Model = Auto sahi model chunega.
- "SAVE FACE REF": consent switch ON, chehra close le kar reference save; phir "Portrait reference" ON.
- "STEADY CLICK": dabao, phir phone ko still rakho; khud click hoga.
- "A/B TEST": ek hi photo do models se, slider se compare.
- "SHARE LOG": log WhatsApp/Telegram par bhej do.
- "DATA CAPTURE": ek jodi (kam zoom + 4x), baad mein custom model training ke liye.
- "MULTI-ZOOM SET": 1x,2x,3x,5x,... har zoom par ek photo (camera ko still rakho). Is se pata chalega ke phone mein tele lens hai ya nahi.
- Models: Pictures/OKLabsSuperZoom mein SZ_*_ORIGINAL.jpg aur SZ_*_AI_*.jpg dekho.
- Screen ke neeche log aata hai (har stage ka time, guard %). Test ke baad woh log bhej do.

## Models (app/src/main/assets/models)
real_esrgan_general_x4v3, SPAN, ClearReality, RealPLKSR, SwinIR-S x3, FFDNet. (Real-ESRGAN x4plus 67MB zip mein alag hai, optional.)

## Audit
AUDIT_MAP.md dekho: har feature ka code, status aur phone par verify karne ka tareeqa.
## Drop-in models
x4plus ya naya model bina rebuild: phone ke Android/data/com.oklabs.superzoom/files/models/ mein rakho.
