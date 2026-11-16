# CLAUDE.md

@AGENTS.md

Project rules, commands and constraints are in AGENTS.md (imported above). The architecture and rationale are in docs/DESIGN.md; the Bluetooth wire format is the firmware repo's PROTOCOL.md (`../camper-firmware/PROTOCOL.md`).

Notes specific to Claude Code:
- Prefer the Edit tool for small changes and keep diffs minimal.
- After editing the app, run `./gradlew assembleDebug` to confirm it compiles before reporting done. If Gradle or the Android SDK is unavailable, say so rather than claiming it builds.
- No phone or controller is available to you. Say what is untested rather than claiming it works.
- Never edit `PROTOCOL.md` here; copy it from `../camper-firmware/PROTOCOL.md`.
