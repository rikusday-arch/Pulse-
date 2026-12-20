# Pulse tools

Everything Claude needs to keep working on Pulse in a fresh workspace: the Android build toolchain and the promo-video engine. Not part of the app.

**Setup (one command, after cloning this repo):**
```
bash pulse-tools/setup.sh
```

Then:
- **Build:** `cd /home/claude/AuraGlass && ./build.sh` produces `AuraGlass.apk`.
  - Set the version in `build.sh` (`--version-code N --version-name X`) and `app/build.gradle.kts`.
  - The APK is signed with uber-apk-signer 1.3.0's built-in debug key, so it installs over every existing Pulse.
- **Video:** `cd /home/claude/ad50`.
  - `engine.py`: phone, island, springs, type. `s45.py`: shared helpers.
  - Films: `scenes.py` (5.0) and `s55.py` (5.5).
  - New film: copy `s55.py` to `sNN.py` with new scenes, and `render55.py` to `renderNN.py` (change the import).
  - Run `python3 renderNN.py stills 2.0 5.0` to check frames.
  - Then `python3 renderNN.py scene i` per scene; concat the parts and add `track.m4a`.
  - Shorts safe area: nothing below y≈1300, nothing at x>915 from y≈880 down.

**Publishing:** see `Pulse-Project-Brief.md` in the user's project files.
