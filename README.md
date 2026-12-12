# agogoTTS Android

Native Java/XML Android client for agogoTTS — Mawu a Chichewa.

## Implemented in this build

- Native Java/XML interface with the paper-first theme, companion dark theme, and existing bumblebee PNG artwork.
- Studio, Library, and Settings navigation.
- Graphite orb state changes for generation and playback.
- Online inference through the Render API with FP32 and INT8 selection.
- Online PCM streaming playback through Android AudioTrack.
- WAV generation and persistent recordings; Library playback with seek, foreground media notification, lock-screen controls, MediaStore save, and Android share sheet.
- Offline INT8 inference using the Chichewa G2P and VITS ONNX models.
- Build-time packaging of the verified offline INT8 VITS, neural G2P, and VITS JSON configuration into APK assets; first offline use copies them to app-private storage without network access.
- ONNX Runtime sessions are reused for subsequent local generations.
- GitHub Actions debug APK build for ARMv7 and ARM64.

## Offline model setup

The APK build downloads and SHA-256-verifies these release assets before packaging them:
- `acoustic_g2p.onnx` (808,335 bytes)
- `vits_chichewa_int8.onnx` (38,063,398 bytes)
- `vits_chichewa_int8.onnx.json` (1,223 bytes)

On first launch, the app copies the bundled ONNX assets into app-private storage in the background for ONNX Runtime. Offline speech does not require an internet connection after installation. Per-model bundle markers preserve unchanged model files across app updates and trigger replacement only when the bundled model version changes.

## Build

Requires JDK 17 and Gradle 8.7:

```bash
gradle --no-daemon :app:assembleDebug
```

GitHub Actions builds the debug APK and uploads it as `agogoTTS-debug-apk`.

## Validation status

A successful GitHub Actions build confirms compilation and APK packaging. It does not, by itself, verify live Render availability, model download from every network, audio quality, or inference performance on a physical Android device. Those still require runtime testing.
