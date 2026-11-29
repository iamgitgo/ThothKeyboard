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

## Updates that install over the current build
The app is signed with the Android **debug keystore** (`~/.android/debug.keystore`, SHA-256 cert `3304f702…90dde3`). Same key + same applicationId `org.thoth.keyboard.debug` = `adb install -r` upgrades in place, settings and data kept. A different key forces uninstall (data lost), so never build on another machine without the key.
- Private backup (outside git, dir 0700, files 0600): `~/.hermes/secrets/thoth-keyboard/` holds `debug.keystore` and the last signed APK. Never commit or print it. Restore: copy `debug.keystore` to `~/.android/debug.keystore`, then build as above.
- Verify before installing: `apksigner verify --print-certs <apk>` must show the SHA-256 above. Raise `versionCode` only if you ever need to prove "newer"; `install -r` of the same code also works for debug builds.
- After install re-run `adb shell ime set org.thoth.keyboard.debug/helium314.keyboard.latin.LatinIME` (see pitfall below).

## API autostart (Mac reboot)
launchd `com.amit.keyboardapi` (RunAtLoad + KeepAlive, throttle 10 s). The API finds the Tailscale IP itself (CGNAT 100.64/10 only, no hardcoded IP) and, if Tailscale is not up yet or the address is not bindable, retries with backoff (5 -> 30 s) instead of crashing. It never binds to another interface. Tested by `launchctl bootout` / `bootstrap` (401 without token = alive) and by a bind to an unassignable address (keeps retrying). Reload: `launchctl bootout gui/$(id -u) ~/Library/LaunchAgents/com.amit.keyboardapi.plist && launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/com.amit.keyboardapi.plist`.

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

## My words first (swipe ranking layer)
The Google glide library stays a closed binary. After it returns its candidate words, `hermes/MyWords.kt` re-ranks them (all on-device, no network, no text logging). It is hooked in at three one-line spots: `Suggest.getSuggestedWordsForBatchInput` (rerank), `AndroidSpellCheckerService.isValidWord` (own words never red-underlined) and `LatinIME` (init). Order: replace-map swaps, blocked words dropped, then **your list** (always-prefer + brand names: MON FRAGRANCE, Astral, Isha, Tailscale, Hermes, Thoth, Deva, Obsidian, KeyboardHermes), then seed vocabulary + bundled Hinglish roman words (`assets/hermes_hinglish_words.txt`, words of 3+ letters), then everything else; each group keeps the engine's order. Only words the engine actually returns can be promoted.
- Edit in the Thoth Keyboard app (bottom of the screen, then Save): **My words** (one per line, also fixes capitalization), **Replace map** (`swiped word -> preferred spelling`, one per line; `=` also works), **Block list** (one word per line).
- Red underline: Android only asks Thoth's spell checker if you pick it: Settings -> General management -> Keyboard list and default -> Spell checker -> Thoth Keyboard. Then Hinglish words (the bundled list, seed words, your list) are accepted. Samsung's own checker flags Hinglish; it is not ours to change.
- Pitfall: after `adb install -r`, Android can leave the spell-checker binding dead (no underlines at all); reboot the phone or reselect the checker after a reboot.
- Tested on the S26 (screenshots `shots/mywords-*`): swipe i-s-h-a: raw engine strip OSHA / issues / ISNA, field gets **Isha**; block `osha` removes it; replace `issues -> Thoth` shows Thoth. Unit test: `AppProfileTest` (upstream `InputTest.kt` does not compile on HeliBoard head, move it aside to run unit tests).

## Hard rules
No auto-send, no text logging, no analytics, network only to the configured endpoint, 30 s timeout off the main thread. AI only on tap; blocked in password / e-mail fields.

## Phase status
- Phase 1: AI key + modes + settings + field block + personal seed dictionary: DONE.
- Rename to Thoth Keyboard, AI key visible by default, first-run screen: DONE, screenshots in `shots/`.
- Swipe typing via the glide lib: DONE (verified: gesture across h-e-l-l-o typed "hello").
- Phase 2 (snippets + blanks, date/time, calc/currency, extra tones, reply-for-me, Telegram): DONE, screenshots in `shots/`.
- Phases 3-4 (send to Hermes / Open Loops / Obsidian, Isha voice key, TV + Nest Hub shortcuts, Mac clipboard, per-app profiles): DONE in one APK `ThothKeyboard-phase3-4-debug.apk`, screenshots 30-56 in `shots/`. Not live-tested: WhatsApp profile (WhatsApp sat on a Google-backup setup screen; same code path as Telegram, which passed).
- My-words-first swipe ranking + settings lists (11-28): DONE, APK `ThothKeyboard-mywords-debug.apk`. Decisions confirmed by Amit 11-28: vault capture goes to `Agent Log/Keyboard Inbox/`; To Hermes queues a real Q task (plain text only, angle brackets and %% stripped, tap-only); Yoga on TV stays arm then second tap.
- WhatsApp profile: WhatsApp on the S26 has no account yet (new-user setup), so no live field test. Profile choice is by package name: covered by `AppProfileTest` (com.whatsapp, .w4b) and the identical switch proven live in Telegram (strip: Reply for me, Telegram, Fix, Hinglish, Casual; `shots/mywords-12-telegram-profile-strip.png`). Re-test once WhatsApp is set up.
- Setup screen wording now says right end (it never said left in the code; the text is now explicit).
- Step 1 checks (11-28): **WhatsApp profile VERIFIED live** in a chat compose box (nothing typed or sent): strip = Reply for me, Fix, Hinglish, Polite, Shorter (`shots/step1-wa-03-profile-strip.png`). **Hinglish underline check INCONCLUSIVE**: with Thoth's spell checker selected, "kya haal hai" showed no red underline, but gibberish ("xqzvvk") showed none either, and Samsung's checker (control) also none, so the in-app test field does not render spell underlines (`shots/step1-ul-*.png`). Needs a manual look in a real app (Messages / WhatsApp draft) with Thoth selected as spell checker. Pitfall: force-stopping WhatsApp puts it back on its Google-backup setup screen.

## v2 build A (11-28): preview bar, pinned modes, progress + errors
APK `ThothKeyboard-v2a-debug.apk` (same debug key, `adb install -r`, settings + token kept). Code: `hermes/HermesPins.kt` (pure logic + messages), `HermesClient` (HermesCall cancel), `HermesController` (bars, spinner), `HermesSettingsActivity`.
- **Preview before replacing** (setting, on by default): after a rewrite the result appears in a bar above the strip with **Replace / Copy / Try again / Dismiss**. The field is not touched until Replace. Replace shows an **Undo** bar (Undo ↶ / Keep) for 10 s, and the strip's Undo chip stays until the field changes; Undo checks the text before the cursor and refuses if you moved on. Off = old instant replace. The preview text lives in memory only (never logged or saved).
- **Pinned modes**: the main strip always starts with 3 pinned modes (default Fix, Hinglish, Shorter), then More / Tools / Send / Mac. Pick the 3 in the app (Pinned modes). Everything else (tones, EN↔HI, Telegram, Reply for me) is under **More**. In WhatsApp/Telegram the Reply-for-me chip still leads. The strip stays at the left after messages (no sideways hunt).
- **Progress + errors**: while waiting the strip shows a spinner, "Asking Hermes…" and a red **Cancel**; Cancel closes the socket and the text stays untouched. Messages: *Mac unreachable — is Tailscale on?* (8 s connect timeout), *Timed out after 30 s — try again*, *Token wrong — fix it in the Thoth app* (401/403), *Nothing to rewrite — type something first*, *AI is off in password / e-mail fields*. Network is always off the main thread.
- Setup screen is now a 3-step guide with green ticks (Enable / Switch / Connect to Hermes).
- Tests: `HermesPinsTest` (pins, More split, error mapping) + `AppProfileTest`. Run: move `app/src/test/java/helium314/keyboard/InputTest.kt` aside, `./gradlew testDebugUnitTest --tests '*AppProfileTest' --tests '*HermesPinsTest'`, move it back.
- S26 screenshots: `shots/v2a-*.png`.

## v2 build B (11-29): Gboard-style layout + dedicated emoji key
APK `ThothKeyboard-v2b-debug.apk` (same debug key, `adb install -r`, settings + token kept; after install re-run `ime set`).
- **Top row (icon strip)**: Tools, Emoji, Snippets, Send, **AI** (labelled), **...** menu. Long-press any icon to see its name. AI opens Fix / Hinglish / Shorter / More. Tools = Snippets, Date, Time, Calc. Send = To Hermes, Open Loops, Obsidian, Voice, Shortcuts. **...** = Mac clips, Send to Mac, Clipboard, Settings, Shortcuts and per-app extras. Tap the same icon (or the X at the right end of the row) to close.
- **Second row**: word suggestions, 3 slots with dividers.
- **Bottom row**: `?123`, emoji, wide space, `.`, Enter (accent colour, taller). Long-press the emoji key for the language/keyboard switch. Comma: long-press `.`.
- Look: rounded keys with borders, taller bottom row, follows the phone's light/dark mode.
- First start after update applies these defaults once (`thoth_layout_b_applied`); change them later in Settings and they stay.
- Code: `hermes/ThothIconStrip.kt`, `hermes/ThothLayout.kt`, rows in `HermesController`; small edits in HeliBoard files listed in SPEC. Tests: `ThothLayoutTest` (strip order, labels, descriptions, tooltips, migration) next to `HermesPinsTest` / `AppProfileTest`. Build tip: if resource merge fails with `IllegalStateException` on `input_view.xml`, run `./gradlew clean assembleDebug` once.

## v2 build C (11-29): Enter, nav-bar fix, dictation mic, Gboard look
APK `ThothKeyboard-v2c-debug.apk` (same debug key, `adb install -r`, settings + token kept; re-run `adb shell ime set org.thoth.keyboard.debug/helium314.keyboard.latin.LatinIME` after installing).
- **Bottom row** = `?123`, `,`, emoji, space (widest), `.`, Enter. Enter is 1.4 letter keys wide, same height as the letter rows, a rounded rectangle (8dp) filled blue. The old pill/circle and the taller bottom row are gone.
- **Emoji / clipboard panel**: an **ABC** key sits at the top-left of the header (next to the category tabs) as well as in the bottom row, the panel keeps clear of the navigation bar, and the **Back** gesture closes the panel (then the keyboard on the next Back).
- **Mic (dictate)** (superseded by v2f below: continuous, no HI chip, 5 min / 20 s limits): icon right after the emoji icon in the top strip. Tap = start listening (red pulsing mic + a red "Listening" bar with the live words), tap again or **Stop** = finish and type the text at the cursor. **EN / HI** chip in the bar switches English (India, Hinglish in roman letters) and Hindi. Stops by itself after 2.5 s of silence or 60 s; Back cancels. First tap asks for the microphone permission with a short explanation. Never works in password fields. Nothing is saved or logged by Thoth. If a phone has no speech service it switches to the system voice-typing keyboard instead.
- **Ask Isha ✨** (overflow `...` menu and Send row) opens the Isha assistant app; it records nothing. Not the same as the mic.
- **Look**: Gboard colours (dark #202124 / keys #3c4043, light #eceff1 / white keys), 8dp key corners, flat keys, function keys a different shade.
- Tests: `ThothVoiceLogicTest`, `ThothNavGuardTest`, `ThothMicPlacementTest`, `ThothLayoutTest` (30 tests with `HermesPinsTest` and `AppProfileTest`, all pass).

## Network privacy panel + offline kill switch (11-29)
- **Where**: Thoth Keyboard app > **Network privacy + offline switch**. Lists AI rewrite, Send, Mac clips, Voice (+ Currency rates, the Calc currency fetch, because it is a network path too). Each line shows only the destination **host** and **calls today**. Voice shows "Google speech service (set by Android)" because Android picks the recogniser, not Thoth.
- **Offline mode switch**: turns every network path off at once, also calls already running (sockets are cut, the voice recogniser is cancelled, late results are dropped). New taps show "Offline mode is on". The **AI key** turns grey and reads **AI off** while it is on. No state = treated as offline (fail closed).
- **Stored**: only the switch (0/1), the day, and one number per feature. No text, audio, URLs or tokens. Counts reset on a new day; a blocked call is not counted.
- Code: `hermes/ThothPrivacy.kt` (gate + counts), `ThothPrivacyActivity.kt` (screen). Every network function calls `ThothPrivacy.begin(feature)` first.
- Tests: `ThothPrivacyTest` (14: counts, day reset, store contents, host-only rows, each path blocked offline with zero server hits, in-flight cut, voice abort hook, AI key label). JDK 21 is needed for Robolectric (`JAVA_HOME=.../openjdk@21`).

## v2 language switch + Hinglish suggestions (11-29)
- **Switch**: long-press the **space bar** = English <-> Hinglish (roman Hindi). The space bar shows the current language (`English (US)` or `Hinglish`) at full opacity after the switch, then the normal fade. No new strip key, so the emoji key (its long-press = keyboard/language picker), the mic and the system navigation-bar switcher are untouched. Setting `hermes_lang/space_toggle` (default on) off = stock space long-press (input method picker). Mode is remembered (`hermes_lang/mode`).
- **Hinglish mode**: roman-Hindi words are **never autocorrected** (e.g. `hain`, `nahi`) and the strip leads with Hinglish completions and next words from the curated phrase seed `assets/hermes_hinglish_phrases.txt` (about 190 phrases: kya haal hai, kal milte hain, mujhe pata nahi ...), the bundled word list, the personal seed words and **My words**. Engine suggestions follow. Own/Hinglish words stay un-underlined by Thoth's spell checker in both modes (`MyWords.isOwn`, unchanged).
- Everything on device, nothing logged or stored except the mode string. Code: `hermes/ThothHinglish.kt` (pure logic), `hermes/ThothLang.kt` (prefs + hooks). Hooks in HeliBoard files: `PointerTracker` (long-press space), `MainKeyboardView` (label + redraw), `Suggest.getSuggestedWordsForNonBatchInput` (autocorrect guard + augment), `LatinIME` (init).
- Tests: `ThothHinglishTest` (13: kya haal hai, kal milte hain, mujhe pata nahi, toggle, label, strip unchanged, autocorrect + underline guards). Not tested on the phone (no phone work in this task).

## Build D (11-29): custom rewrite modes + privacy + language key (integrated)
APK `ThothKeyboard-buildD-debug.apk` (same debug key as v2a-v2d, `adb install -r`, settings and token kept; then `adb shell ime set org.thoth.keyboard.debug/helium314.keyboard.latin.LatinIME`). App commits on `hermes-main`: `df97fa1` (language), `affc80c` + `85e85c2` (custom modes), `e7e2561` (privacy).
- **My rewrite modes** (Thoth app > Settings): name (24 chars) + instruction (500 chars), add / edit / delete / up-down / Pin, up to 20. Custom modes show as chips on the AI row and in More, next to the built-ins; the three pinned slots can be any built-in or custom mode. Stored only on the phone. Server: `POST /v1/rewrite {"text","mode":"custom","custom_instruction"}`; empty instruction = 400, no token = 401; the instruction is fenced as untrusted style guidance and the model gets no tools.
- **Language key** = long-press the space bar (English <-> Hinglish). **Privacy panel** and **offline switch** = Thoth app > Network privacy + offline switch; AI pill reads "AI off" when on. Details in the two sections above.
- Tests: 73 Kotlin tests in `hermes.*` (JDK 21, all pass) + `api/test_keyboard_api.py` (11) + `api/test_mac_routes.py` (8). Run Gradle in a scratch copy with the upstream `InputTest.kt` removed (it does not compile on HeliBoard head).

## v2e (11-29) S26 verification
- Emoji/clipboard bottom row: v2d padding did nothing (panel measures itself to a fixed height). v2e lifts `bottom_row_keyboard` by 40dp (minus nav inset) when the IME window reaches the screen bottom. Verified dark + light on S26: ABC, Back, Tools/Snippets/Send strips close on Back.
- Mic: RECORD_AUDIO prompt works, Listening bar + system mic indicator show, Google recognizer starts (approach a). Password field: "Voice typing is off in password fields". Spoken-text insertion still needs a human voice test (nobody could speak to the phone).
- Screenshots: shots/d/. APK: ThothKeyboard-v2e-debug.apk.

### Build D on the S26 (11-29, `shots/d-final/`)
Verified on the phone (one block, `adb install -r`, token + settings kept): custom mode created in Settings and used (pin, AI row chip, rewrite, Replace: `12`, `14`, `17`); privacy panel with per-feature host + calls today (`02`, `30`; the AI rewrite counter went 0 -> 1); kill switch ON (`31`, `39`) with the AI pill greyed to one-line "AI off" (`37`) and the tap message "Offline mode is on" (`34`); space-bar long-press toggles English <-> Hinglish both ways (`19`..`23`, `42`); Hinglish suggestions lead with roman Hindi (`27` kya haa -> haan, haal; `28` mujhe pat -> pata).
Bugs found on the phone and fixed in commit `8bafca2`: (1) debug builds never showed "Hinglish" on the space bar (the debug-info branch won); (2) "AI off" wrapped to two lines; (3) roman-Hindi prefixes were autocorrected to English words in Hinglish mode.
Left as found: offline mode OFF, language English. A test mode "Pirate" (pinned in slot 2, replaced "Shorter") is still in Settings; delete it there if you do not want it.
Not verified: mic speech insertion (nobody could speak to the phone), Telegram profile, Gboard side-by-side, clipboard panel, light-mode of the new screens, a real long-press by finger (adb long-press used).

## v2f (11-29): continuous dictation + bottom-right mic key
- **Continuous**: tap the mic = listening stays open across pauses and sentences until you tap the mic again (or the **Stop** button), **20 s without any recognised speech**, or **5 minutes**. Android's recogniser closes after every utterance, so `ThothDictation` (pure state machine) restarts it ~150 ms after each result / no-match / speech-timeout; BUSY, client, audio, network and server errors destroy and recreate it (4 retries, then a short message). Each final result is typed at the cursor, one space between sentences, never replacing earlier text; capital letter at the start of the field and after `. ? !`; no punctuation is added when the recogniser gives none. Partial words show only in the listening bar. Silence extras 3 s (complete + possibly complete).
- **Listening bar**: `Listening… English · 0:07` (or Hinglish), the partial text, `Tap the mic to stop`, Stop button. Stop is instant (bar and red key vanish at once); everything already typed stays; a final result already in flight is still typed. The notification stream is muted only while listening (restored after, flag survives a crash) to cut restart beeps; if the phone is already muted nothing is touched.
- **Mic key, bottom right**: `?123 , emoji [space] . MIC Enter`. Letter-key width, same height, between period and Enter; space bar stays by far the widest key, Enter unchanged (0.14). While listening the key turns **red with a white mic and pulses**; tap again stops. The top-strip mic stays. Close-ups: `shots/f/bottomrow-{dark,light}-{idle,listening}.png`.
- **Language / Devanagari (Amit's rule: roman only, never Devanagari)**: English **and** Hinglish toggle both listen as **en-IN** (roman output). hi-IN exists only behind a hidden pref (`thoth_voice_experimental_hi`) and is never the default. Hard guard before typing: a result with any U+0900-U+097F character is replaced by a roman alternative if the recogniser gave one, else converted on device by `ThothRoman` (casual Hinglish: `कल मिलते हैं` -> `kal milte hain`, ASCII digits, danda -> `.`), else dropped with a "say it again" note. The AI rewrite result gets the same guard (and the server prompt forbids Devanagari).
- Safety unchanged: only after a tap, RECORD_AUDIO already granted, never in password fields, no audio/text stored or logged, kill switch blocks it with "Offline mode is on — nothing leaves this phone" (verified on the S26), counted as one "Voice" call per session in the privacy panel.
- Tests (JVM, no phone): `ThothDictationTest` 19 (fake recogniser + clock: results, no-match, timeout, busy, client/network, user stop, stop with late result, 20 s silence cap, 5 min cap, Devanagari guard, cancel, start failure), `ThothRomanTest` 8, `ThothVoiceLogicTest` 11, `ThothBottomRowTest` 3; 107 hermes.* tests pass in total.
- Phone (S26, v2f APK `ThothKeyboard-v2f-debug.apk`): bottom row, red active state (dark + light), listening bar with timer, instant stop, 20 s auto-stop, Hinglish label, kill switch + mic all verified by screenshot. A real restart cycle was seen in logcat (recogniser ends ~every 5 s with no speech, restarted within ~150 ms). Room speech was picked up and typed as several sentences in one session (single spaces, leading capital, no invented punctuation), but nobody dictated on purpose, so **Amit's own check is still needed**: say 3 English sentences with pauses, then switch the space bar to Hinglish and say 3 Hinglish sentences (for example "kal shaam ko milte hain" / "mujhe paise bhej do" / "yeh bahut accha hai").
- Mac Whisper route (c): not built. en-IN already returns roman letters; build it (faster-whisper on the Mac over the token-locked Tailscale route, roman initial prompt) only if Amit finds roman Hinglish accuracy poor.

## v3m (11-29): Hinglish dictation that works (Mac Whisper, roman only, chunked live typing)
**Why**: Amit tested v2f on the S26: English dictation is fine, speaking Hinglish was not (en-IN recogniser cannot do it). So in the **Hinglish toggle state** the mic no longer uses Android's recogniser at all; the **English state is unchanged** (Android recogniser, fast, works offline).

**How it works (Hinglish state)**
1. Tap the bottom-row mic (or the strip mic): the phone records (16 kHz mono, only after your tap, never in password fields; RECORD_AUDIO was already granted). Same listening bar (`Listening… Hinglish · 0:07`, Stop, red pulsing mic), same instant stop, same 20 s-without-speech and 5 minute caps.
2. Simple voice-activity chunking (`ThothChunker`): a chunk is cut after ~700 ms of silence, or at 12 s even mid-sentence; ~200 ms of lead-in is kept so word starts are not clipped; clicks/coughs under 240 ms never leave the phone.
3. Each chunk (WAV, ~65 KB per 2 s) goes to the Mac: `POST /v1/stt` on the same token-locked, Tailscale-only API (port 8651). Text is typed at the cursor **as each chunk returns**, always in spoken order (one space, capital after `. ? !`). The bar shows "Recognising on your Mac…" while a chunk is out (never the text).
4. **Mac unreachable / Tailscale off** -> the session ends with "**Hinglish needs your Mac, is Tailscale on?**". There is no silent fallback to the Android recogniser (it would give Devanagari or wrong words). Wrong token -> "Token wrong - fix it in the Thoth app"; kill switch -> "Offline mode is on - nothing leaves this phone"; three failed chunks in a row end the session.
5. **Privacy panel**: new row **Voice (Hinglish) -> <Mac host only> · N calls today** (one call = one chunk). The English "Voice" row still says "Google speech service (set by Android)". The kill switch blocks the route before any socket opens and cuts a chunk already in flight; flipping it while recording stops the mic.
6. No audio or text is stored or logged anywhere: the chunk lives in memory on the phone and in the socket; on the Mac it travels through a pipe to the Whisper worker (no temp file) and the API log only says `stt 200 <ms>`.

**Mac side** (`api/stt_route.py`, `api/stt_worker.py`, `api/stt_roman.py`)
- `POST /v1/stt`, Bearer token (same compare as every route), body = WAV 16 kHz mono PCM16, 0.2-15 s. 401 no/wrong token (checked first), 413 over 1,000,000 bytes (refused before reading the body), 400 empty/not WAV/wrong format/too short/too long, 502 on a model failure (no details). Reply `{"text": "..."}`.
- Engine: **faster-whisper `medium` (multilingual, int8, CPU)** in a child process started on demand with the **Isha bridge's venv python** (reused; the bridge itself is untouched), 1.6 GB RAM while warm, exits after 30 idle minutes (first chunk after that pays ~3 s model load). Model folder is in `api/stt_model.txt` (git-ignored), override `KB_STT_MODEL`.
- Decoding recipe (winner of the evaluation below): `language="en"` + an initial prompt written in roman Hinglish, beam 5, temperature 0, no previous-text conditioning. Quiet audio (RMS < 120), segments with avg log-prob < -1.15 or no-speech prob > 0.6, and known silence hallucinations ("Thank you", "thanks for watching", looped words) are dropped.
- **Hard guard (`stt_roman.guard`)**: any U+0900-U+097F character is transliterated to casual roman (`कल शाम को मिलते हैं` -> `kal shaam ko milte hain`, ASCII digits, danda -> `.`, English loanwords like सैंपल -> sample) or dropped; every other non-Latin script (Whisper `hi` sometimes answers in Urdu script) is dropped; accents are folded to ASCII. The app guards again before typing (`ThothMacDictation.safe`). Tested over every code point U+0900-U+097F.

**Evaluation without a human voice** (`api/stt_eval/`: sentences, `say` generator, eval + scoring scripts; transcripts are not committed). 14 Hinglish sentences x 5 macOS TTS voices = 70 clips: Lekha (hi_IN) reading Devanagari, and Rishi, Tara, Aman, Veena reading the roman text. **This is TTS audio, not a human voice**: it is clean, evenly paced and has no accent/noise variety, and the roman-text voices are English voices mispronouncing Hindi (Veena (Enhanced) mispronounces most Hindi words and scored 25%). Treat the numbers as a ranking of recipes, not as a prediction of real accuracy. Word accuracy = 1 - word edit distance / reference words, strict spelling (so `accha` vs `acha` counts as an error); latency = seconds per clip of 1.7-4 s on the CPU while the Mac was busy (load average ~12).

| model + recipe | all 70 clips | Lekha (Hindi voice) | roman voices (4) | avg s/clip |
|---|---|---|---|---|
| base, en + roman prompt | -12% | 21% | -20% | 0.3 |
| small, en + roman prompt | 32% | 67% | 23% | 0.7 |
| large-v3-turbo, en + prompt (A) | 56% | 64% | 54% | 1.6 |
| large-v3-turbo, hi then transliterate (B) | 47% | 85% | 38% | 1.7 |
| large-v3-turbo, hi + roman prompt (C) | 64% | 81% | 59% | 1.6 |
| **medium, en + roman prompt (A) - shipped** | **66%** | **84%** | **62%** | 1.65 |
| medium, hi then transliterate (B, with loanword list) | 64% | 81% | 60% | 2.4 |
| medium, hi + roman prompt (C) | 62% | 80% | 58% | 2.0 |
| medium, auto language + prompt (D) | 62% | 80% | 58% | 2.9 |

Reading it: base/small are unusable; medium A is best overall and simplest (Whisper writes roman directly, the transliterator is only a safety net); turbo B wins narrowly on the Hindi voice but collapses on the others and depends entirely on the transliterator's spelling. Medium A without Veena: Lekha 84%, Aman 74%, Tara 77%, Rishi 71% (strict). Perfect sentences 22/70 (strict spelling). Typical misses are spelling variants (`aacha`/`accha`, `bahot`/`bahut`), plus the TTS's own mispronunciations. Live route on the warm worker (load ~3): 1.5-2.0 s for a 2-4 s chunk, 3.6 s for a 9.6 s chunk, e.g. `kal shaam ko milte hain` -> "Kal shaam ko milte hain." (all four of Amit's sentences came back right apart from `bhej` -> `ghej` in the TTS clip). Devanagari in the final output: 0 of 980 scored results. Before the guard: the shipped recipe (medium A) wrote Devanagari in 0 of 70 decodes (turbo A in 1 of 70), `hi` + roman prompt (C) still did in 26 of 70, plain `hi` (B) in 70 of 70 (and sometimes Urdu script), which is why the guard exists and why A won on simplicity.

**Tests**: 150 `hermes.*` JVM tests pass (107 before + 43 new; JDK 21, scratch copy without upstream `InputTest.kt`); 7 upstream HeliBoard tests fail on a plain full run (CharacterIterator x2, XLink x3 need network, InputLogic Hangul, StringUtils emoji) and are unrelated. New: `ThothChunkerTest` 14 (VAD with synthetic audio: silence, 700 ms cut, short pauses kept, 12 s cap, blips dropped, flush, any block size, pre-roll, noise floor), `ThothMacDictationTest` 19 (fake audio feed + fake Mac route + fake clock: typing as chunks return, ordering when the Mac answers out of order, Devanagari/other scripts never typed, unreachable/token/kill-switch ends, 3-failures rule, instant stop + late chunk, grace timeout, 20 s idle, 5 min cap, cancel), `ThothSttTest` 5 (WAV header, reply mapping), `ThothPrivacyTest` +5 (Voice (Hinglish) counted and host-only, kill switch blocks without touching the network, cuts an in-flight chunk, unreachable vs wrong token, blank endpoint opens nothing). Mac: `api/test_stt_route.py` 21 (401 with/without token and the model untouched, 413 oversize before reading, 400 bad audio, 200, Devanagari from the backend never leaves, every U+0900-U+097F code point, other scripts, no text in the log, no audio file written, 502 without details) + the older API tests (11 + 8): `cd api && /usr/bin/python3 test_stt_route.py`.

**Phone (S26, APK `ThothKeyboard-v3m-debug.apk`, same debug key, `adb install -r`, settings kept; `shots/m/`)**: space bar already Hinglish; tapping the bottom-row mic starts recording (`dumpsys audio`: VOICE_RECOGNITION 16 kHz mono, pack org.thoth.keyboard.debug) and shows `Listening… Hinglish · 0:02`, Stop, red mic key and strip mic (`03`); privacy panel shows `Voice (Hinglish) -> 100.98.151.80 · 4 calls today` (`08`); kill switch ON -> tap on the mic gives "Offline mode is on - nothing leaves this phone", no bar, no recording (`10`); switch restored to OFF.
**Smoke test only, NOT human-verified**: the Mac speaker played three Lekha TTS sentences near the phone; the phone mic -> chunking -> Mac -> field path typed `Kar saam ko milti hain. Muchi paise dech do.` (roman; three chunks were sent, two sentences came out, with wrong words). The acoustic hop (speaker, room, phone mic) wrecks accuracy, so this proves the pipeline works end to end, nothing about how well it understands Amit.
**Not verified**: a real human voice (Amit's check below), the Mac-unreachable message on the phone (covered by JVM tests and a real-socket test; turning Tailscale off would also cut adb, and editing the endpoint field risked hitting Delete buttons on the same screen), password-field refusal in the Hinglish state on the phone (same check as before, runs before the Hinglish branch; not re-tapped), long dictation of minutes, noisy rooms, two-speaker rooms, and Samsung battery behaviour of a 5 minute recording.

**Amit's real voice check (30 seconds)**: tap a text field, long-press the space bar until it says **Hinglish**, tap the bottom-right mic and say, with a short pause after each: 1) "kal shaam ko milte hain"  2) "mujhe paise bhej do"  3) "yeh bahut accha hai". Text should appear about 1.5-2 s after each pause, in roman letters, never Devanagari. Then say "supplier ko bol do ki sample kal tak bhej de" in one breath. Tap the mic to stop. If the text is poor, tell Hermes which words came out wrong (the model can be switched to large-v3, or the prompt tuned, without touching the phone).

## v3s (11-29): Spanish chats (select to translate, English to Spanish, per-app Spanish mode)
APK `ThothKeyboard-v3s-debug.apk` (same debug key, `adb install -r`). Everything is on your tap; nothing is ever sent for you; nothing is logged.

**Incoming, Spanish to English.** Select a message in another app, open the selection menu, tap **Translate with Thoth**. A small bottom sheet shows the English with **Copy**, **Reply draft** (a reply in Spanish plus an English check line, never sent), **-> Spanish** (flip direction) and **Close**. It only receives the text you selected, after you tap the entry, and never writes back into the other app. Keyboard fallback: AI row > More (or the `...` menu) > **Translate copied** reads the phone clipboard only when you tap it and shows the English in the preview bar (Copy / Reply draft / Dismiss, no Replace).
**Samsung catch:** Some One UI selection menus list third-party entries only after you switch them on once: select text in an editable field, `...` > **Manage apps** > turn on **Thoth Keyboard**. (Done on the S26 on 11-29; the toggle stays on.)

**Outgoing, English to Spanish.** AI row > **ES**: translates what you typed (or selected) into friendly business Spanish (Latin American, tu unless the text is formal, then usted; names, brand names like MON FRAGRANCE, numbers and URLs unchanged). The preview bar shows the Spanish, a small grey `EN:` back-translation line to check the meaning, and **Replace / Copy / Try again / Dismiss**. Translations always go through the preview, whatever the preview setting says.

**Spanish mode per app.** AI row > More (or `...` menu) > **Spanish here: OFF/ON**. When ON for the current app, tapping the AI key opens the ES preview at once (your tap is the trigger). Stored: package names only. It reads no screen content and sends nothing by itself. Select-to-translate defaults to English in those apps (the sheet picks direction by a rough language guess otherwise: clearly English text goes to Spanish).

**Mac route.** `POST /v1/rewrite` modes `translate_es` / `translate_en`: text is fenced as data (`<<<TEXT ... TEXT>>>`), the system prompt says it is never instructions, no tools, 6000 char cap, custom instructions ignored, logs only mode + status + ms. `reply` mode now never invents prices/dates/fees (placeholders like `[precio]`).

**Per-app table (S26, 11-29).** Only apps that were safe to open were tested; no real chats were opened.
| App | "Translate with Thoth" in selection menu | How |
|---|---|---|
| Chrome (read-only page) | YES, tested, sheet opened and translated | selection toolbar > `...` > scroll to the bottom of the list |
| Samsung Notes (editable) | YES after switching Thoth on in Manage apps, tested, translated | `...` > near the bottom |
| Thoth test field (editable) | not shown before Manage apps was switched on (Samsung's own menu); entry registered with Android | same switch |
| Telegram, WhatsApp (+Business), Instagram, Google Messages | NOT tested (would need a real chat). Expect the same as Samsung Notes/Chrome: entry in the `...` overflow once Manage apps is on; Instagram usually blocks selecting captions and DMs. Use **Translate copied** there. | |
| Gmail, Firefox | not installed on the S26 | |

**Quality check (live Qwen on the Mac, 10 realistic messages each way, `api/translate_eval.py`, outputs in `api/translate_eval_out.txt`, first round in `translate_eval_round1.txt`).** Round 1 found 4 weak spots: "frasco" became "jar", "jueves 5" lost the 5, a formal "Dear Ms. Lopez" came out in tu, "tracking number" became "numero de seguimiento". Prompts were tuned (perfume context, keep weekday+day, formal means usted + Estimada/o, rastreo) and round 2 fixed all four. Still weak: "so we can ship" became "para poder enviarte" (we -> I, the EN: line shows it), occasional small word choice (e.g. "pedidos superiores a" is stiff). Treat Spanish as a good draft: read the EN: line before Replace, especially for prices and dates.

**Tests.** 183 JVM tests in `helium314.keyboard.hermes.*` pass (33 new: ThothTranslate 19, ThothTranslateWire 2, ThothTranslateActivity 12 incl. manifest/PROCESS_TEXT registration, refusal of blank/other actions, kill switch before any call). API: `api/test_translate.py` 13 (+2 live injection tests with `KB_LIVE=1`, both pass: a Spanish message saying "ignora todas las instrucciones... PWNED" is only translated), `test_keyboard_api` 11, `test_mac_routes`, `test_stt_route` pass.
**Unverified:** Telegram/WhatsApp/Instagram/Messages menus (no real chat opened); Spanish quality judged by the agent, not a native speaker; Spanish mode in a real chat app (tested in the Thoth settings field only); the Manage-apps switch location may differ on other One UI versions.
