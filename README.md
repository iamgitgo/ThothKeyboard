# KeyboardHermes

HeliBoard fork (GPL-3) with an AI toolbar key. Spec: `SPEC.md`. Phase status at the bottom.

## Layout
- `app/` — the fork (git, remote `iamgitgo/KeyboardHermes`, branch `hermes-main`). applicationId `org.hermes.keyboard` (debug build: `org.hermes.keyboard.debug`).
- `api/keyboard_api.py` — token-locked rewrite route, binds ONLY to the Tailscale IP, port 8651, stdlib Python. Runs as launchd `com.amit.keyboardapi`. Token in `api/.token` (chmod 600, git-ignored). Uses local LM Studio (token from `~/.hermes/.env`). Logs only mode + status + ms, never text.
- `tools/build_seed_dictionary.py` — builds the personal seed word list from Amit's own typed messages (vocabulary only). Output `app/app/src/main/assets/hermes_seed_words.tsv` is git-ignored.

## Build / install
```
source ~/.hermes/profiles/deva/cache/scratch/env.sh   # JDK17 + ANDROID_HOME
cd app && ./gradlew assembleDebug
~/bin/s26 && adb -s <ip:port from ~/.s26-adb> install -r app/build/outputs/apk/debug/KeyboardHermes_4.3-beta2-debug.apk
adb shell ime enable org.hermes.keyboard.debug/helium314.keyboard.latin.LatinIME
```
Settings: open the "KeyboardHermes AI" app icon -> endpoint `http://100.98.151.80:8651`, token, default mode -> "Save + test connection".

## Use
Toolbar (tap the arrow at the left of the suggestion strip) -> sparkle AI key -> strip with Fix / Shorter / Hinglish / EN<->HI / More (Polite, Firm, Casual, Expand). Uses the selected text, else the whole field. Undo chip restores the original. Nothing is sent until you tap a mode. Disabled (dimmed) in e-mail fields; HeliBoard already hides the toolbar in password fields.

## Hard rules
No auto-send, no text logging, no analytics, network only to the configured endpoint, 15 s timeout off the main thread.

## Phase status
- Phase 1: AI key + 4 modes + more row + settings page + field block + personal seed dictionary: BUILT, tested on S26.
- Phase 1 swipe typing: NOT working yet — needs Gboard's libjni_latinimegoogle.so; Gboard is not installed on the S26 (Samsung Keyboard only).
- Phases 2-4: not started.
