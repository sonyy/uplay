# AGENTS

## Infrastructure secrets: never commit

- This repository is public. Never write into tracked files, print into tracked files, or commit the VPS public IP, the crash-report port, the shared token, or the full endpoint URL.
- Those values belong only in gitignored files: `local.properties` (keys `crash.endpoint`, `crash.token`) and `crash-server/config.local.json` (`port`, `token`).
- Application and server code must read them from those files or from environment variables (`PORT`, `CRASH_TOKEN`). Never hardcode them in source.
- When adding anything that talks to the crash endpoint, keep the same indirection; do not inline the values.

## ⚡ Android APK Build & Push Rule (HARD)

After every code change to the Android app (`uplay/app/`), you MUST:

1. **Build** the debug APK:
   ```bash
   export ANDROID_HOME=/home/ubuntu/android-sdk
   export PATH="$HOME/.gradle/wrapper/dists/gradle-8.7-bin/gradle-8.7/bin:$PATH"
   cd /home/ubuntu/uplay && gradle assembleDebug --no-daemon
   ```
2. **Copy APK** to home directory (already done automatically by `copyDebugApkToHome` task):
   ```bash
   cp app/build/outputs/apk/debug/app-debug.apk /home/ubuntu/Uplay-debug.apk
   ```
3. **Commit & push** to GitHub:
   ```bash
   git add Uplay-debug.apk && git commit -m "chore: update APK" && git push origin main
   ```

Never leave an APK build uncommitted or unpushed after touching Android code. If build fails, report the error before pushing anything else.
