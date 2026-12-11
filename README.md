# Uplay (Android)

Aplikasi Android sederhana untuk:
- Search video YouTube
- Menampilkan hasil search (thumbnail, judul, channel, durasi, views)
- Membuka channel dan melihat daftar video channel
- Download video (langsung dari URL stream YouTube)
- Download audio dan convert ke MP3 (konversi lokal di perangkat)

## Catatan teknis
- **Tanpa API key YouTube, tanpa layanan berbayar.**
- Ekstraksi metadata/stream memakai [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (langsung dari YouTube).
- Download video/audio memakai URL stream yang diekstrak secara langsung.
- Convert ke MP3 dilakukan lokal di perangkat:
  - Decode audio sumber (m4a/webm/opus/dll) via Android `MediaCodec`
  - Encode MP3 via `jump3r` (Java LAME port, pure Java) yang dibundel di `app/libs/`
- Tidak memakai API pihak ketiga berbayar.

## Fitur
- Search video YouTube
- Load more hasil search
- Klik channel untuk lihat halaman channel + video-video channel
- Load more video channel
- Pilih kualitas video/audio
- Download video ke `Download/Uplay/`
- Download & convert audio ke MP3 ke `Download/Uplay/`
- Opsi simpan audio file asli (tanpa convert)

## Build
Project ini adalah project Gradle Android (Kotlin).

### Opsi 1: Android Studio (disarankan)
1. Buka folder `uplay-android` di Android Studio.
2. Biarkan Gradle sync.
3. Build APK: `Build > Build Bundle(s) / APK(s) > Build APK(s)`.

### Opsi 2: Command line
Butuh Android SDK + JDK 17.
```bash
./gradlew assembleDebug
```
APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Catatan kompatibilitas
- `minSdk 26`, `targetSdk 34` (dikembangkan untuk Android 14).
- YouTube bisa mengubah sisi internalnya; jika ekstraksi gagal, update versi NewPipeExtractor.
- URL stream YouTube bersifat sementara (expiring URLs) — download dilakukan dari URL yang baru diekstrak.
- Konversi MP3 membutuhkan codec audio yang didukung perangkat untuk decode sumber (umumnya AAC/Opus/WebM didukung di perangkat modern).

## Struktur penting
- `app/src/main/java/com/example/uplay/extractor/Extractor.kt` - wrapper NewPipeExtractor
- `app/src/main/java/com/example/uplay/MainActivity.kt` - search UI
- `app/src/main/java/com/example/uplay/ChannelActivity.kt` - channel + videos
- `app/src/main/java/com/example/uplay/DownloadBottomSheet.kt` - pilih kualitas & download
- `app/src/main/java/com/example/uplay/AudioToMp3Converter.kt` - decode + encode MP3 lokal
