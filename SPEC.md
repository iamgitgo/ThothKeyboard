# Thoth Keyboard: HeliBoard fork with "Send to Hermes" toolbar key (v0)

Goal: on S26 Ultra, one tap in the keyboard toolbar rewrites the text in the field via Hermes/local AI, then replaces it. Opt-in per tap only.

## Base
Fork github.com/Helium314/HeliBoard (Kotlin, GPL-3). Fork to iamgitgo/ThothKeyboard. Distinct applicationId (e.g. org.thoth.keyboard) so it installs beside stock. Keep diff small; rebase on upstream occasionally.

## v0 features (thin)
1. One toolbar key "AI" (uses HeliBoard's existing toolbar-key mechanism).
2. Tap opens a small strip of 4 modes: Fix, Shorter, Hinglish-simple, Translate EN<->HI(roman).
3. Takes selected text, else the whole field text. Sends to Hermes endpoint, shows result, replaces on tap (Undo available).
4. Settings page: endpoint URL, token, default mode. Token stored in Android Keystore/EncryptedSharedPreferences.

## Hard rules
- Never send anything automatically. Only after tap.
- Disabled in password / numeric-password / email-address-type fields (check InputType + EditorInfo flags). Show disabled state.
- No logging of typed or returned text. No analytics. Network only to the configured endpoint (Tailscale).
- Network call off the main thread, timeout 15s, clear error on failure; keyboard must never freeze.

## Decisions (Amit, 11-28)
- Endpoint: NEW tiny Hermes API route, token-locked, Tailscale only. APPROVED.
- 4 modes (Fix, Shorter, Hinglish-simple, Translate EN<->HI roman) APPROVED. Extra tones (Polite/Firm/Casual/Expand) in a 'more' row.
- Amit approved building ALL features below, phased. Priority: ahead of Film Lab queue.

## Build/test
Mac has NO JDK or Android SDK yet: install JDK 17 + cmdline-tools via brew first (state it, no surprises). Build debug APK, install via ~/bin/s26 wireless ADB (never ask for port; see skill known-abilities). Verify on phone: toolbar key appears, rewrite works, password field blocked, offline fails gracefully.

## Out of scope v0
QS tile, Glance widget, voice, clipboard history changes, Play Store.

## Full feature list (phased; each phase ships a working APK)
Phase 1 (v0): AI key + 4 modes + settings + password-field block. Swipe typing (see below). Personal word learning.
Phase 2: Saved snippets + fill-in snippets ([name] blanks, tap through); date/time stamps; quick calculator/currency (type '5000 INR to USD' -> insert answer); extra tones; Reply-for-me; Telegram-length (1-3 lines).
Phase 3: Send-to-Hermes key (text -> Hermes inbox / bot queue / Open Loops); Capture-to-Obsidian; voice key (to Isha/Hermes); shortcut keys (yoga cast LR TV, Nest Hub cast, open chats) via existing s26/Tailscale hooks.  [DONE 11-28, see README]
Phase 4: Clipboard history synced with Mac + send-to-Mac key; per-app toolbar profiles (WhatsApp/Telegram/browser).  [DONE 11-28, see README]

## Swipe typing
HeliBoard supports glide typing, but needs Google's closed glide library (libjni_latinimegoogle.so), which is NOT bundled. Options: (a) user-supplied lib extracted from own Gboard (HeliBoard's documented way; personal use only), (b) open-source glide engine. Deva: try (a) first, report whether it works on S26; do not redistribute the lib.

## Swipe: my words first (DONE 11-28)
Closed glide lib untouched; one class `hermes/MyWords.kt` re-ranks its candidates: replace map, block list, own words (always-prefer + brand names) first, then seed + Hinglish roman words. User-editable lists live in the Thoth Keyboard settings app. Hinglish/own words are accepted by the Thoth spell checker (no red underline). On-device, no logging, no network. Diff kept small: 3 one-line hooks in HeliBoard files (Suggest.kt, AndroidSpellCheckerService.java, LatinIME.java) + settings fields. Rebase note: re-apply those 3 lines if upstream moves them.

## Decisions (Amit, 11-28, later)
- Obsidian capture -> Agent Log/Keyboard Inbox/ (separate from MainSync). To Hermes queues a real Q task, plain text only (no angle brackets), tap-only. Yoga on TV = arm, then second tap.

## Frequent-words personalization
HeliBoard already learns words you type (on-device). Add: (1) one-time seed of the user dictionary from Amit's own writing (Telegram/Hermes chat text, Hinglish roman words, product/brand names like MON FRAGRANCE, Astral, Isha, Tailscale), built on the Mac, imported as a personal dictionary file; (2) boost recent/frequent words in suggestions; (3) Hinglish roman words suggested without red correction. All on-device after import; no keystroke upload ever.

## v2 build A (Amit approved 11-28, improvements 1-3) - DONE
1. Result preview bar (Replace/Copy/Try again/Dismiss), Undo bar >=10 s after Replace; setting 'Preview before replacing' default ON, off = instant replace.
2. Pinned modes: 3 on the main strip (default Fix, Hinglish, Shorter), configurable in settings; the rest in More. Decision: Reply-for-me stays a lead chip in WhatsApp/Telegram profiles.
3. Spinner + Cancel (real socket abort, text untouched); short messages for unreachable (8 s connect), timeout 30 s, 401, empty input, password field. Setup screen = 3-step guide with ticks.
Rules unchanged: AI only on tap, blocked in password/e-mail fields, no text logging, preview text memory only.
Not done / open: 'until next typing' for the Undo bar is not hooked into key input (keeps HeliBoard diff small): the bar lasts 10 s, the strip Undo chip stays until the field changes and Undo refuses if the text moved. Cancel covers rewrite requests only (Send/Mac tasks are short and not cancellable).

## v2 build B: Gboard-style layout (Amit picked option A, 11-28) - code DONE
Goal: everything visible, easy to find, like Gboard/Samsung keyboard.
1. **Top icon strip** (own row, default on fresh install and after update, no toolbar setup): Tools, Emoji, Snippets, Send, then a labelled **AI** pill (sparkle + text), then a **...** overflow menu. Every icon has a content description and a long-press tooltip with its name. AI opens the mode row: pinned modes first (Fix, Hinglish, Shorter), More after. Tools/Snippets/Send/... open their own row over the strip (Back/Close + a close X pinned at the right). Overflow = Mac clips, Send to Mac, Clipboard, Settings, Shortcuts, plus the per-app extras (Obsidian / To Hermes in browsers).
2. **Suggestions** have their own row under the icon strip: 3 slots with dividers (HeliBoard's strip in suggestion-only mode, nothing pinned beside it).
3. **Bottom row** = ?123, emoji, space (wide), period, Enter. Emoji key uses HeliBoard's own emoji panel; long-press on it offers the language/keyboard switch. The toolbar emoji icon sends the same code, so both open the same panel. Comma key removed (comma is a long-press on period, like Gboard); in e-mail / URL fields the @ or / key still takes its place.
4. **Look**: Rounded key style with key borders, bottom row 20% taller (bigger space bar and Enter), Enter in the accent colour, light/dark follows the system (HeliBoard day/night theme, Gboard-like colours). Number row setting untouched.
5. Everything from build A and before keeps working (preview + Undo bar, spinner/Cancel, errors, password-field block, snippets, tools, send, swipe + my words, per-app profiles).
Isolated diff for HeliBoard rebases: `hermes/ThothIconStrip.kt` + `hermes/ThothLayout.kt` (new), `HermesController` (rows), plus small edits: `suggestions_strip.xml` + `strip_container.xml` (two-row strip), `functional_keys.json` (bottom row), `Defaults.kt` (emoji key, toolbar mode, rounded keys + borders, bottom row 1.2), `ToolbarUtils.kt` (nothing pinned), `KeyCode.kt` + `KeyboardActionListenerImpl.kt` (4 codes), `SuggestionStripView.kt` (anchor + dim), `App.kt` (one-time migration). Migration: once per install/update (`thoth_layout_b_applied`) sets toolbar mode to suggestion strip, clears pinned keys, turns the emoji key on; token and every other setting are untouched. Defaults for theme/bottom row apply to anyone who never changed them.
Decisions: AI/Tools/Snippets/Send rows are blocked in password and e-mail fields like before (icons dim); Emoji works everywhere. Landscape and tablet keep the same two-row strip (not tuned).

## v2 build C (11-29): Enter size, emoji/nav-bar overlap, dictation mic, closer Gboard look - code DONE, phone test PENDING
Amit's feedback on the installed v2b build:
1. **Bottom row / Enter**: `?123 (0.15)  ,  emoji  space (fills, about 0.41)  .  Enter (0.14)`; comma, emoji and period are 0.10 = one letter key, Enter 1.4x a letter key. Row height = letter rows (bottom row scale back to 1.0). Enter and the other function keys are flat rounded rectangles with an 8dp radius (the old drawable used a 500dp radius = pill/circle). The Enter fill is the only accent block (dark #8ab4f8, light #1a73e8).
2. **Nav-bar overlap**: three layers. (a) `ThothNavGuard` compares the bottom edge of the emoji / clipboard panel with the top of the navigation bar (window insets, after every layout) and turns any overlap into bottom padding; nothing is added when the system already keeps the panel clear. (b) A second **ABC** key sits at the START of the emoji and clipboard header strip (top-left, next to the category tabs), never near the switcher icon. (c) The system **Back** gesture/key closes the voice bar, a Thoth row, or the emoji/clipboard panel first (LatinIME.onKeyDown/onKeyUp -> `ThothPanels`), and only hides the keyboard when nothing is open. Tools / Snippets / Send / overflow are popup rows over the strip (not at the bottom), so they cannot sit under the switcher.
3. **Dictation mic**: icon in the top strip right after Emoji (`hermes/ThothVoice.kt`). Approach evaluated in order: (a) Android `SpeechRecognizer` in the keyboard (implemented, RECORD_AUDIO runtime permission with an explanation screen, `en-IN` default, `hi-IN` by the EN/HI chip in the listening bar, partial result shown in the bar, final text typed at the cursor via the normal text-input path, auto-stop after 2.5 s silence or 60 s, tap again or Stop = finish, Back = cancel, off in password fields, cancelled when the field changes); (b) if `SpeechRecognizer.isRecognitionAvailable` is false it falls back to HeliBoard's own voice key, which switches to the system voice-typing keyboard; (c) record-and-send to the Mac faster-whisper is NOT built: only needed if (a) and (b) both fail on the S26 (to be reported after the phone test). Mic is strip-only: the bottom row already carries ?123, comma, emoji, period and Enter; a sixth key would squeeze the space bar below Gboard's proportion. No audio or text is stored or logged by Thoth; Google's recogniser service does the recognition.
   The Hermes voice assistant key is renamed **Ask Isha** (sparkle label, overflow menu and Send row); it still just opens the Isha app and records nothing. Mic icon = dictation, Ask Isha = assistant.
4. **Gboard look**: dark bg #202124, keys #3c4043, function keys #2d2f33, text #e8eaed; light bg #eceff1, keys #fff, function keys #d3d6db, text #202124. 8dp key radius, no bevel. Icon strip + suggestion row from v2b unchanged.
5. v2b items still to verify on the phone: overflow menu, Tools/Snippets/Send rows, toolbar emoji icon, close X on the AI row, light mode, Telegram profile, bottom-row close-up.
Isolated diff for HeliBoard rebases: new `hermes/ThothVoice.kt`, `ThothVoiceLogic.kt`, `ThothMicPermissionActivity.kt`, `ThothPanels.kt` (+ `ThothNavGuard`), `thoth_ic_mic.xml`; edits: `ThothLayout.kt`, `ThothIconStrip.kt`, `HermesController.kt` (Ask Isha, anchorView, isOpen), `functional_keys.json`, 4 key drawables (radius, bevel), `KeyboardTheme.kt` (light/dark palettes), `Defaults.kt` (bottom row scale), `KeyCode.kt` + `KeyboardActionListenerImpl.kt` (HERMES_MIC), `AndroidManifest.xml` (RECORD_AUDIO, speech `<queries>`, permission activity), one-line hooks in `LatinIME.java` (Back), `EmojiPalettesView.java` and `ClipboardHistoryView.kt` (ABC key), `KeyboardSwitcher.kt` (NavGuard x2).

## Build D: custom rewrite modes
- Settings > "My rewrite modes": each mode = name (max 24 chars) + instruction (max 500). Add, edit, delete, reorder (up/down), and Pin (takes the last pinned slot; any slot can be changed in the Pinned list, which now lists built-in and custom modes). Max 20. Stored on the phone only (`hermes_ai` prefs, `custom_modes` JSON; pins use tokens `FIX` or `c:<id>`). First run seeds: MON FRAGRANCE ad tone, Supplier message, Short Telegram reply. Deleting all does not re-seed.
- Wire: `POST /v1/rewrite {"text","mode":"custom","custom_instruction":"..."}`. Built-ins unchanged. Server (`api/keyboard_api.py`) caps the instruction at 500 chars, strips control chars and fence markers, puts it inside a fenced "untrusted style guidance" block, rejects empty instruction (400), and the LLM request has no tools/functions, so the instruction can only change tone, not trigger actions. Token lock unchanged.
- Code: `hermes/CustomModes.kt` (new, pure logic), `HermesPins` (+Refs functions), `HermesSettings` (customModes/pinnedRefs), `HermesClient.requestBody`, `HermesController` (strip/More use ModeRef), `HermesSettingsActivity` (editor UI). Tests: `CustomModesTest`, `CustomModesStorageTest` (Robolectric), `api/test_keyboard_api.py`.

## Build D integration (11-29)
All three D tasks (custom modes, privacy panel + kill switch, language key + Hinglish suggestions) are merged on app `hermes-main` and built as `ThothKeyboard-buildD-debug.apk`. Gates: every network call starts with `ThothPrivacy.begin(feature)`; custom modes travel as `ModeRef` through `HermesClient`; space long-press hook lives in `PointerTracker`. Offline switch also greys the AI pill (label "AI off"). Phone verification on the S26 (11-29): see README "Build D" and shots/d-final/ (42 shots).

## v2f (11-29): continuous dictation, roman-only, bottom-right mic - code DONE, phone checked, Amit's voice check PENDING
- Spec: one tap = open session; restart recogniser after every result/no-match/timeout (~150 ms); recreate on BUSY/client/audio/network/server (4 retries); stop = mic tap/Stop button, 20 s without speech, 5 min cap. Append at cursor with one space, capital after `. ? !` and at field start, no invented punctuation. Partials only in the bar (never committed). Notification stream muted only while listening.
- Amit's decisions: no Devanagari ever (en-IN for both toggle states; guard + on-device roman transliteration, else drop); mic key bottom right between period and Enter (letter width, Enter and space bar proportions kept, red active state), top-strip mic kept.
- Code: `hermes/ThothDictation.kt` (state machine), `ThothRoman.kt` (guard), `ThothVoice.kt` (Android glue), `ThothVoiceLogic.kt` (rules), `KeyboardView.drawMicActive`, `functional_keys.json` (key `!icon/voice|!code/-10065`).
- Open: Whisper route (c) only if roman Hinglish quality is poor; nothing else pending.

## v3m (11-29): Hinglish dictation via Mac Whisper - code DONE, phone smoke test done, Amit's real-voice check PENDING
- **Problem** (Amit, 11-29): English dictation works, Hinglish does not (en-IN SpeechRecognizer). **Decision**: approach (c). In the Hinglish toggle state the mic records and the Mac's Whisper writes the text; English state keeps the Android recogniser.
- **Spec (app)**: record-on-tap, `ThothChunker` voice-activity chunking (cut at ~700 ms silence, max 12 s, 200 ms lead-in, blips under 240 ms dropped), each chunk -> `POST /v1/stt` (WAV 16 kHz mono PCM16), text appended at the cursor as each chunk returns, strictly in spoken order. Same listening bar, instant stop (a chunk already out is still typed, 8 s grace), 20 s no-speech and 5 min caps. Mac unreachable = "Hinglish needs your Mac, is Tailscale on?" and the session ends; no fallback to Android recognition. Never Devanagari: app-side guard (`ThothMacDictation.safe`: transliterate via `ThothRoman` or drop; other non-Latin scripts dropped).
- **Spec (Mac)**: `POST /v1/stt` on `keyboard_api.py` (same Bearer + Tailscale-only bind): 401 / 413 (> 1,000,000 bytes, before reading) / 400 (not 16 kHz mono PCM16 WAV, < 0.2 s or > 15 s) / 502. Engine = faster-whisper `medium` int8 in a child process (`stt_worker.py`) started on demand with the Isha venv python, idle exit 30 min, audio only in memory (pipe), nothing logged except `stt 200 <ms>`. Recipe: language `en` + roman Hinglish initial prompt, beam 5, silence/hallucination filters, then `stt_roman.guard` (Devanagari -> casual roman or dropped, other scripts dropped, accents folded).
- **Privacy**: new feature `VOICE_HINGLISH` ("Voice (Hinglish)", id `voice_hi`): every chunk starts with `ThothPrivacy.begin` (kill switch + count), panel row shows the Mac host only, kill switch blocks it, cuts a chunk in flight and stops the mic. The English "Voice" row is unchanged (Google speech service, set by Android).
- **Code**: new `hermes/ThothChunker.kt`, `ThothMacDictation.kt`, `ThothStt.kt`; edits `ThothVoice.kt` (Hinglish branch, `MicRecorder`, route/sink), `ThothPrivacy.kt` (feature), `ThothRoman.kt` (`hasForeignScript`). Mac: `api/stt_route.py`, `stt_worker.py`, `stt_roman.py`, `keyboard_api.py` (route + backend), `api/stt_eval/` (evaluation kit). Tests: see README v3m.
- **Evaluation** (TTS only, 14 sentences x 5 voices, strict spelling): medium + `en` + roman prompt = 66% overall / 84% on the Hindi voice, ahead of turbo (56-64%), small (32%), base (<0%); transliteration route (`hi` then roman) 64% / 81% and depends on spelling rules, so it stays only as the safety net. Numbers are a recipe ranking, not human accuracy.
- **Open**: Amit's own voice check (3 sentences in README); if poor, options are `large-v3` (slower), a tuned prompt with his own vocabulary (My words list as `initial_prompt`), or a spelling-variant map. Not built: partial-text preview while a chunk is out, Opus upload, per-speaker tuning.

## v3s (11-29): Spanish chats - code DONE, phone checked (Chrome, Samsung Notes, Thoth field)
Amit approved: he talks to Spanish-speaking influencers, both directions. (1) ACTION_PROCESS_TEXT activity `ThothTranslateActivity` ("Translate with Thoth"), bottom sheet with English + Copy / Reply draft / flip / Close, read-only (never returns a result, never sends); keyboard "Translate copied" chip. (2) AI row `ES` chip: Spanish preview + `EN:` back-translation, Replace/Copy/Try again/Dismiss, always previewed. (3) Per-app Spanish mode (package names only): AI key opens the ES preview; select-to-translate defaults to English. (4) `/v1/rewrite` modes `translate_es`, `translate_en` with fenced untrusted text, no tools. (5) Tests above. Decisions open for Amit are listed in the task report.

## v3e (11-29): AI writing helpers - code DONE, phone checked (one screenshot per category)
Amit's picks (11-29 list): 1 Chinese for suppliers (+ Chinese to English), 2 summarize, 3 explain simply, 4 ask AI inline, 5 reply in the same language, 8 email draft, 9 continue, 10 formal-to-casual tone slider (5 steps), 11 dictate then auto-clean (mic option). Implemented as new modes on the existing token-locked `/v1/rewrite` route (`api/write_modes.py`): fenced untrusted text, no tools, per-mode input/output/token caps, no logging. App: `ThothWrite.kt` (pure: tone steps, source order selection > clipboard > field, Replace/Insert/Tail apply rules, continuation spacing, Chinese 2-3 call helper, dictation-clean gate), `HermesMode` gets `group` (Write/Translate/Explain) + `hidden` (tone steps, pinyin, dictate_clean), More page has the three group pages, helpers pin like built-ins (`HermesMode.pinnable`), results always in the preview bar. Chinese: Simplified, polite supplier tone, brand names/numbers unchanged, `EN:` back-translation line, pinyin line only with the setting (weak quality). Clean dictation: setting + chip, runs once after a normal mic stop, Replace swaps the dictated tail only if the cursor is still there. Quality notes and the unverified list are in README v3e.

## v3f (11-29): Hermes + Obsidian features (12-18) + build E decisions - code DONE, phone checked
- E decisions: Ask AI Apply.AFTER (answer on a new line after the question, Undo removes it); English to Chinese in the default pins (Shorter to More) + one-time pin migration; Spanish toggle first item of More; Clean dictation default OFF.
- Vault page (Send icon / `...` menu): Capture with #idea #task #buy -> Keyboard Inbox; Remind me (Mac parse -> bar -> Set reminder -> Hermes cron one-shot to Telegram); Project note (list from _Projects.md, arm + confirm, append under `## From keyboard`); Find [[note]] (read-only search, title + path + 1-line snippet); Dates (daily-note links + formats); Photo to text (photo picker -> Mac Apple Vision, ML Kit rejected: closed SDK + telemetry); Voice note (Mac Whisper chunks, no audio kept, save to inbox with tag voice).
- Vault rules enforced in code and tests: new files only in Keyboard Inbox, project pages append-only and only if listed, plain text only (no angle brackets or %%), MainSync never touched, search excludes MainSync/Bot Notes/private notes.
- Pending: Amit's real-voice voice note check, and a first real Project note append.

## v3g (11-29): Typing comfort (items 25-31, 33) - code DONE, phone partly checked
- New: `hermes/ThothTypingLogic.kt` (pure: ThothShortcuts, ThothSnippetText, ThothSmartDates, ThothSlide, ThothClipRules, ThothSelect), `ThothTyping.kt` (switches in prefs `hermes_typing`, ThothDateChips popup, ThothClip glue), `ThothTypingActivity.kt` (Typing page). Small edits in HeliBoard: `InputLogic.handleSeparatorEvent` (shortcut expansion, skipped in blocked input types), `PointerTracker` (space-swipe switch + 16 dp dead zone), `ClipboardHistoryManager` (sensitive hook + sweep), `ClipboardDao.removeUnpinnedById`, `LatinIME.onUpdateSelection` (date chip + selection row).
- Privacy: no network, no text logging; shortcut/date logic reads only the word before the cursor and never in password/e-mail fields; the clip tracker stores ids and due times only.
- Layout unchanged: bottom row, mic, strip icons as in v3f. New chips live only in the existing chip row (`...` menu: Edit, Undo typing, Redo typing, Clear clips).

## v3h (11-29): Privacy extras (items 39, 40) - code DONE, phone checked (Chase / Capital One first screens only)
- New: `hermes/ThothMask.kt` (pure: categories PHONE/CARD(Luhn)/IBAN+account(mod-97 or "account/routing" context)/SSN/OTP(context words)/EMAIL(optional, off), stable placeholders `[PHONE_1]`, `restore()` refuses dropped/altered/invented placeholders, `roundTrip()`), `ThothAppBlock.kt` (pure: default package list, user add/remove, mic override, payment-field hint check), `ThothPrivacy.settings()/addMasked()/maskedToday()` (a number per day), Privacy screen sections.
- Hook: `HermesClient.rewrite()` is the ONE choke point (rewrite, translate ES/EN/ZH + back-translations, summarize, explain, ask, reply, email, tone, dictation clean-up): text is masked before the socket opens, answer restored before the preview bar. Failure = HermesException with a warning, nothing replaced. SUMMARIZE/EXPLAIN/ASK may drop a placeholder (shorter answer) but never alter or invent one. URLs are never masked; order/invoice/tracking numbers, dates, prices, quantities are left alone (tests).
- Server: `SYSTEM` and `ASK_SYSTEM` prompts tell the model to copy protected tokens exactly (api restarted; live ES/ZH/fix/summarize kept all three tokens).
- Block: `HermesController.blockReason()` (password types, listed apps, payment-looking field hints) drives AI row, Send, Vault, selection row, smart dates; `SuggestionStripView.updateAiKey` dims the mic and greys the pill to "AI off"; `ThothVoice.start` refuses with a toast unless the app has a mic override; `ThothTranslateActivity` refuses text selected in a listed app (referrer package). `InputAttributes.getEditorInfo()` and `LatinIME.refreshAiKey()` are the only HeliBoard edits.
- Privacy: the stores hold switches, package names and one count only; no text logged. Masking and the block read nothing but the package name and the field's declared hint/label.

## v3l (11-29): layout tweak - bigger bottom mic, no top mic / bottom emoji key, Top strip slot, Pirate deleted - code DONE, phone checked
- Bottom row `?123 , space . MIC Enter` (0.15 / 0.10 / fill 0.38 / 0.10 / 0.15 / 0.12); mic = 1.5 letter keys, Enter small, no emoji key; emoji panel opens from the top strip.
- Top strip: Tools, Emoji, slot, Snippets, Send, AI, `...`; no mic icon. Slot setting (`strip_slot`): Clipboard (default), Quick capture, Translate copied, Selection row, Remind me; one-time migration flag `thoth_slot_applied` leaves every other strip choice alone.
- Leftover test mode Pirate removed; seeds kept. See README v3l for tests, shots and the unverified list.
