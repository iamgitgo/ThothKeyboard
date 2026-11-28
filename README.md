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

## Phases 3-4 (every action is on explicit tap; blocked in password / e-mail fields)
Main strip now ends with **Send ▸** and **Mac ▸** pages (profile chips lead the strip, see below).
- **Send ▸**: *To Hermes* (adds a `- [ ] Q From keyboard <time>: <text>` line to `Bot Notes/Hermes/Queue.md`, the watcher runs it), *Open Loops* (adds a line under a `## 📥 Keyboard intake (unsorted)` section placed above QUEUED in `Open Loops.md`), *Obsidian* (new note in `Agent Log/Keyboard Inbox/`, `status: inbox`), **🎤 Voice (Isha)** (opens the Isha app; the keyboard records nothing), **Shortcuts ▸**.
- **Shortcuts**: *Yoga on TV* (VLC yoga video on the living-room TV via adb, 192.168.2.15:5555), *Pause TV*, *Nest Hub* (re-casts the Hub Display page, DashCast). First tap arms the chip (**Tap again: ...**), only the second tap fires.
- **Mac ▸**: *Send to Mac* (selected / field / copied text -> Mac clipboard + Mac-side history), *Mac clips ▸* (fetches the Mac's current clipboard + the last items you sent; tap one to insert it). History lives in Mac memory only (max 20, lost on API restart); the Mac clipboard is read only when you tap.
- Text for Send / Send to Mac = selection, else whole field, else the phone clipboard.
- **Per-app profiles** (by foreground app package): WhatsApp (`com.whatsapp`, `.w4b`): Reply, Fix, Hinglish, Polite, Shorter. Telegram: Reply, Telegram, Fix, Hinglish, Casual. Browsers (Chrome, Samsung Internet, Firefox, Brave, Edge, Opera, DDG, Kiwi): Fix, EN<->HI, Shorter + quick Obsidian / To Hermes. Other apps: the default 4. Status line shows the profile name.
- Mac routes (same token + Tailscale-only bind, `api/mac_routes.py`): `POST /v1/send {target: hermes|loop|vault, text}`, `POST /v1/action {name: yoga_tv|tv_pause|nest_hub}`, `POST/GET /v1/clip`. Logs only route + target/name + status, never text. Tests: `/usr/bin/python3 api/test_mac_routes.py`.
- TV adb runs on its own adb server (port 5039) so it never fights the default one. Nest Hub cast = `api/cast_hub.py` (uses Hub Display's `keepalive.py`; needs `/usr/bin/python3` with pychromecast).
- Pitfall: `adb install -r` or `am force-stop org.thoth.keyboard.debug` makes Android fall back to the Samsung keyboard; re-run `adb shell ime set org.thoth.keyboard.debug/helium314.keyboard.latin.LatinIME`.

## Swipe typing (personal use only)
Settings -> Advanced -> Load gesture typing library -> pick `libjni_latinimegoogle.so` (arm64). The lib is Google's closed-source glide library; it is **not in this repo** (`gboard-lib-private/` and `*.so` are git-ignored; never redistribute). Current Gboard (18.x) no longer ships that file (glide is merged into a 34 MB `libintegrated_shared_object.so` with no HeliBoard-compatible symbols), so the lib used is the same `swypelibs` build that HeliBoard's README points to.

## Hard rules
No auto-send, no text logging, no analytics, network only to the configured endpoint, 30 s timeout off the main thread. AI only on tap; blocked in password / e-mail fields.

## Phase status
- Phase 1: AI key + modes + settings + field block + personal seed dictionary: DONE.
- Rename to Thoth Keyboard, AI key visible by default, first-run screen: DONE, screenshots in `shots/`.
- Swipe typing via the glide lib: DONE (verified: gesture across h-e-l-l-o typed "hello").
- Phase 2 (snippets + blanks, date/time, calc/currency, extra tones, reply-for-me, Telegram): DONE, screenshots in `shots/`.
- Phases 3-4 (send to Hermes / Open Loops / Obsidian, Isha voice key, TV + Nest Hub shortcuts, Mac clipboard, per-app profiles): DONE in one APK `ThothKeyboard-phase3-4-debug.apk`, screenshots 30-56 in `shots/`. Not live-tested: WhatsApp profile (WhatsApp sat on a Google-backup setup screen; same code path as Telegram, which passed).
- Setup screen wording now says right end (it never said left in the code; the text is now explicit).
