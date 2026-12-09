# agogoTTS Android

Native Android foundation for agogoTTS — Mawu a Chichewa.

## Current milestone
- Java + XML Android application
- Graphite visual theme
- Studio / Library / Settings navigation
- Custom Canvas-rendered graphite orb with adaptive stroke count
- Offline INT8 only; Online FP32/INT8 selector
- GitHub Actions debug APK build
- ARMv7 and ARM64 ABI filters

## Not implemented yet
This is the UI foundation only. TTS inference, Render API requests, audio playback, persistent recording library, WAV/MP3 export, and Android share integration are subsequent milestones. The Generate button is intentionally not connected to a fake inference operation.

## Build
Requires JDK 17 and Gradle 8.7:
```bash
gradle :app:assembleDebug
```
