# Thoth Keyboard

HeliBoard fork (GPL-3) with an AI toolbar key. Spec: `SPEC.md`. Phase status at the bottom.

## Layout
- `app/` — the fork (git, remote `iamgitgo/ThothKeyboard`, branch `hermes-main`). applicationId `org.thoth.keyboard` (debug build: `org.thoth.keyboard.debug`).
- `api/keyboard_api.py` — token-locked rewrite route, binds ONLY to the Tailscale IP, port 8651, stdlib Python. Runs as launchd `com.amit.keyboardapi`. Token in `api/.token` (chmod 600, git-ignored). Uses local LM Studio (token from `~/.hermes/.env`). Logs only mode + status + ms, never text.
- `tools/build_seed_dictionary.py` — builds the personal seed word list from Amit's own typed messages (vocabulary only). Output `app/app/src/main/assets/hermes_seed_words.tsv` is git-ignored.

## Build / install
```
source ~/.hermes/profiles/deva/cache/scratch/env.sh   # JDK17 + ANDROID_HOME
cd app && ./gradlew assembleDebug
~/bin/s26 && adb -s <ip:port from ~/.s26-adb> install -r app/build/outputs/apk/debug/ThothKeyboard_4.3-beta2-debug.apk
adb shell ime enable org.thoth.keyboard.debug/helium314.keyboard.latin.LatinIME
```
Settings: open the "Thoth Keyboard" app icon -> endpoint `http://100.98.151.80:8651`, token, default mode -> "Save + test connection".

## First run
Open the **Thoth Keyboard** app icon: step 1 "Enable Thoth Keyboard", step 2 "Switch to Thoth Keyboard", step 3 type in the test field. The screen shows live tick marks for Enabled / Active.

## Use
The sparkle **AI key is pinned at the right end of the suggestion strip** (visible by default, no toolbar setup). Tap it -> strip: Fix / Shorter / Hinglish / EN<->HI / **More** / **Tools**.
- More: Polite, Firm, Casual, Expand, Formal, Friendly, Confident, Apologetic, **Reply for me** (uses the field text, or the copied message if the field is empty), **Telegram** (1-3 short lines).
- Tools (local, no AI): **Snippets**, Date, Time, Date+time, **= Calc**.
- Snippets: edit in the app, one per line `name | text`. Blanks are written `{name}`; after inserting, the strip shows **Next blank** which selects each blank in turn so you just type over it. `\n` in a snippet = new line.
- Calc: type `12*5+3` then Calc -> `63`. Type `100 usd to inr` then Calc -> `9,297.61 INR` (rates come via the Hermes route `/v1/fx`, cached 6 h).
- Uses the selected text, else the whole field. Undo chip restores the original. Nothing is sent until you tap a mode. AI is dimmed and refuses in password and e-mail fields (strip says "AI is off in password / e-mail fields").

## Swipe typing (personal use only)
Settings -> Advanced -> Load gesture typing library -> pick `libjni_latinimegoogle.so` (arm64). The lib is Google's closed-source glide library; it is **not in this repo** (`gboard-lib-private/` and `*.so` are git-ignored; never redistribute). Current Gboard (18.x) no longer ships that file (glide is merged into a 34 MB `libintegrated_shared_object.so` with no HeliBoard-compatible symbols), so the lib used is the same `swypelibs` build that HeliBoard's README points to.

## Hard rules
No auto-send, no text logging, no analytics, network only to the configured endpoint, 30 s timeout off the main thread. AI only on tap; blocked in password / e-mail fields.

## Phase status
- Phase 1: AI key + modes + settings + field block + personal seed dictionary: DONE.
- Rename to Thoth Keyboard, AI key visible by default, first-run screen: DONE, screenshots in `shots/`.
- Swipe typing via the glide lib: DONE (verified: gesture across h-e-l-l-o typed "hello").
- Phase 2 (snippets + blanks, date/time, calc/currency, extra tones, reply-for-me, Telegram): DONE, screenshots in `shots/`.
- Phases 3-4: not started.
