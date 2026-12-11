# AGENTS

## Infrastructure secrets: never commit

- This repository is public. Never write into tracked files, print into tracked files, or commit the VPS public IP, the crash-report port, the shared token, or the full endpoint URL.
- Those values belong only in gitignored files: `local.properties` (keys `crash.endpoint`, `crash.token`) and `crash-server/config.local.json` (`port`, `token`).
- Application and server code must read them from those files or from environment variables (`PORT`, `CRASH_TOKEN`). Never hardcode them in source.
- When adding anything that talks to the crash endpoint, keep the same indirection; do not inline the values.
