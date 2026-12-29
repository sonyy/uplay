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

## UI/UIX Testing (APK)

Tools yang dipakai (sudah terpasang di environment ini):
- **Maestro**: `~/.maestro/bin/maestro` (declarative UI smoke test)
- **scrcpy**: `~/.local/bin/scrcpy` (live screen mirror / manual UIX check)
- **ADB**: `$ANDROID_HOME/platform-tools/adb`

Smoke flow: `/home/ubuntu/maestro/uplay-smoke.yaml`

Jalankan saat ada device/emulator Android yang terhubung:
```bash
export ANDROID_HOME=/home/ubuntu/android-sdk
export PATH="$PATH:$HOME/.maestro/bin:$HOME/.local/bin:$ANDROID_HOME/platform-tools"
adb devices
adb install -r /home/ubuntu/Uplay-debug.apk
MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true MAESTRO_CLI_NO_ANALYTICS=1 \
  maestro test /home/ubuntu/maestro/uplay-smoke.yaml --format NOOP
# opsional: mirror manual
scrcpy --serial <device-id>
```

Catatan: di VPS tanpa KVM/device USB, emulator x86_64 tidak bisa boot; catat blocker dan jangan klaim test UI pass.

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

## Build Desktop Windows 11 (EXE / MSI)

Build installer desktop **harus dijalankan di Windows** (tool `jpackage` tidak mendukung cross-compile). Konfigurasi packaging ada di `desktop/build.gradle.kts` (`TargetFormat.Msi`, `TargetFormat.Exe`, package `Uplay`).

### Prasyarat
1. **Windows 11 x64** (Windows 10 juga bisa, langkah sama).
2. **JDK 17+** (yang menyertakan `jpackage`), contoh: Eclipse Temurin 17.
   - Set environment variable `JAVA_HOME` ke folder JDK (contoh: `C:\Program Files\Eclipse Adoptium\jdk-17...`).
   - Tambahkan `%JAVA_HOME%\bin` ke `PATH`.
   - Verifikasi:
     ```powershell
     java -version
     jpackage --version
     ```
3. **WiX Toolset v3.x** (dibutuhkan untuk packaging Windows `.exe`/`.msi`).
   - Install WiX 3.11 (atau 3.x).
   - Tambahkan folder `bin` WiX ke `PATH` (contoh: `C:\Program Files (x86)\WiX Toolset v3.11\bin`).
   - Verifikasi:
     ```powershell
     candle.exe -?
     light.exe -?
     ```
4. **Gradle 8.7** (repo ini memakai Gradle 8.7; wrapper properties ada, tapi `gradlew.bat` tidak disertakan).
   - Install Gradle 8.7 dan pastikan `gradle -v` menampilkan Gradle 8.7, atau gunakan Gradle yang sudah terpasang.
   - Verifikasi:
     ```powershell
     gradle -v
     ```
5. **Git** (untuk clone repo).

> Runtime app desktop (bukan build): playback memakai **VLC/libVLC** (via VLCJ) dan konversi audio memakai **ffmpeg** di `PATH`. Install VLC dan ffmpeg di mesin Windows target jika fitur tersebut dipakai.

### Langkah Build
1. Clone repo dan masuk ke folder project:
   ```powershell
   git clone <repo-url>
   cd uplay
   ```
2. (Opsional, cek app jalan) Jalankan desktop app dari source:
   ```powershell
   gradle :desktop:run --no-daemon --console=plain
   ```
3. Build installer `.exe`:
   ```powershell
   gradle :desktop:packageExe --no-daemon --console=plain
   ```
4. Build installer `.msi`:
   ```powershell
   gradle :desktop:packageMsi --no-daemon --console=plain
   ```

### Output
- EXE: `desktop\build\compose\binaries\main\exe\Uplay-1.0.0.exe` (nama file bisa sedikit berbeda sesuai versi/format)
- MSI: `desktop\build\compose\binaries\main\msi\Uplay-1.0.0.msi`

Folder output utama: `desktop\build\compose\binaries\main\`

### Catatan
- Jalankan command di **PowerShell** / Command Prompt biasa (bukan WSL) pada host Windows.
- Jika build gagal karena tool WiX/JDK tidak ditemukan, pastikan `JAVA_HOME`, `PATH` (JDK bin + WiX bin) sudah benar, lalu buka terminal baru.
- Build `packageExe`/`packageMsi` di Linux akan di-*skip* oleh plugin (bukan error) karena butuh host Windows.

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
