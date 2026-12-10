# agogoTTS Android

Native Java/XML Android client for agogoTTS — Mawu a Chichewa.

## Implemented in this build

- Java + XML interface with the web dark palette and original bumblebee artwork.
- Studio, Library, and Settings navigation.
- Graphite orb state changes for generation and playback.
- Online inference through the Render API with FP32 and INT8 selection.
- Online PCM streaming playback through Android AudioTrack.
- Complete WAV generation, playback, persistent in-app recordings, search, MediaStore save, and Android share sheet.
- Offline INT8 inference using the Chichewa G2P and VITS ONNX models.
- First-use download of the two offline models from the agogoTTS v1.0 GitHub release; downloaded models are retained in app storage for later offline use.
- ONNX Runtime sessions are reused for subsequent local generations.
- GitHub Actions debug APK build for ARMv7 and ARM64.

## Offline model setup

The first offline generation needs an internet connection to download:
- `acoustic_g2p.onnx` (808,335 bytes)
- `vits_chichewa_int8.onnx` (38,063,398 bytes)

After both files are cached, offline generation uses the on-device INT8 VITS model. FP32 is available only in Online mode.

## Build

Requires JDK 17 and Gradle 8.7:

```bash
gradle --no-daemon :app:assembleDebug
```

GitHub Actions builds the debug APK and uploads it as `agogoTTS-debug-apk`.

## Validation status

A successful GitHub Actions build confirms compilation and APK packaging. It does not, by itself, verify live Render availability, model download from every network, audio quality, or inference performance on a physical Android device. Those still require runtime testing.
