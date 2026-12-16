# HeliBoard core files edited by Thoth

HeliBoard is **frozen** as the base (Amit, 11-29): no routine upstream merges. Only security fixes, Android-compat fixes and the
future open glide library are taken, each tested in a scratch copy first. The read-only remote `upstream`
(HeliBorg/HeliBoard) exists for looking, never for `git merge`. Base commit: `1063863` (Thoth is ~28 commits ahead).

Rule for new work: put logic in `app/src/main/java/helium314/keyboard/hermes/` and keep a core hook to a few lines that call into
one Thoth class. Every core file touched has one line here. Everything below `hermes/` is Thoth-only code and not listed.

## Core files (one line each: why)

| File | Why |
|---|---|
| `keyboard/Key.java` | Bottom mic key (`HERMES_MIC`) gets the long-press flag so its hold menu can open. |
| `keyboard/KeyboardActionListenerImpl.kt` | Routes the Thoth key codes (AI, mic, Tools, Snippets, Send, overflow, slot) to HermesController / ThothVoice. |
| `keyboard/KeyboardSwitcher.kt` | Keeps emoji/clipboard panels clear of the nav bar; tells Thoth when the ?123 page opens (stamp chip row). |
| `keyboard/KeyboardTheme.kt` | Gboard-style dark/light palettes. |
| `keyboard/KeyboardView.java` | Draws the red active mic key and the optional hold hint dot. **12-16:** two reads of `mKeyboardHeightScale` (key text scale, icon scale) go through `ThothAppRows.effectiveScale(...)` so row apps use their own remembered height (key-height bar). |
| `keyboard/MainKeyboardView.java` | Mic key redraw hook; always shows English/Hinglish on the space bar. |
| `keyboard/PointerTracker.java` | Space-bar hold menu hooks, space-slide dead zone, mic hold time, and the **letter holds** hooks (below). |
| `keyboard/clipboard/ClipboardHistoryView.kt` | ABC back button at the top-left of the clipboard header. |
| `keyboard/emoji/EmojiPalettesView.java` | Nav-bar guard so the ABC key is not under Samsung's switcher icon. |
| `keyboard/internal/KeyboardIconsSet.kt` | Thoth key icons. |
| `keyboard/internal/keyboard_parser/floris/KeyCode.kt` | New `HERMES_*` key codes. |
| `latin/App.kt` | One-time Gboard-style toolbar defaults migration. |
| `latin/ClipboardHistoryManager.kt` | Sensitive-clip auto-clear (60 s) and sweep before the list shows. |
| `latin/InputAttributes.java` | Exposes the EditorInfo (hint, label, package; never content) for the privacy gate. |
| `latin/LatinIME.java` | Per-field init (HermesController.bind, hold switches, **letter holds refresh**, My Words, language, typing), back key, ?123 page callback. |
| `latin/database/ClipboardDao.kt` | Removes one unpinned clip (auto-clear). |
| `latin/inputlogic/InputLogic.java` | Shortcut expansion and smart-date hooks at the separator. |
| `latin/settings/Defaults.kt` | Thoth defaults (toolbar mode, key style, bottom row). |
| `latin/spellcheck/AndroidSpellCheckerService.java` | My Words: own words are never underlined. |
| `latin/suggestions/Suggest.kt` | My Words re-ranks glide candidates. |
| `latin/suggestions/SuggestionStripView.kt` | Two-row icon strip, AI pill, mic dim. |
| `latin/utils/ToolbarUtils.kt` | Pinned toolbar defaults. |
| Resources / manifest / assets | Layout (`functional_keys.json`), drawables, strings, activities, Hinglish word lists. |

## Letter holds hook (this change): `PointerTracker.java` only

All logic lives in `hermes/ThothLetterLogic.kt` (pure, tested), `hermes/ThothLetterHold.kt` (the one class that talks to the
tracker: own timers, cue, popup) and `hermes/ThothLetterActivity.kt` (settings). The tracker has these lines and nothing else:

1. `mThothLetterHost` + `thothLetterAccept()`: asked when the hold time is up; says no if a glide, popup panel or other key is active.
2. `thothLetterCtx()`: true only on the main alphabet keyboard (no popup panel, no running glide).
3. `onDownEventInternal`: `ThothLetterHold.onDown(...)` after the key is pressed (every key, so the fast-typing guard sees them all).
4. `onMoveEvent`: `if (ThothLetterHold.onMove(...)) return;` while the menu is open the menu owns the finger and the original key stays current.
5. `onUpEventInternal`: `ThothLetterHold.onUp(...)`; true = an item ran (clean release, no letter). False = the normal path types the letter.
6. `onCancelEventInternal`: `ThothLetterHold.cancel()`.
7. `startLongPressTimer`: `if (ThothLetterHold.owns(...)) return;` HeliBoard's own long-press (accent popup) does not start on a letter that belongs to the feature menu.

Other edits for this change: `LatinIME.java` (one line: `ThothLetterHold.refresh(this)`), `AndroidManifest.xml` (one activity).
With the master switch off (default on the first build) `owns()` is false and `onDown/onMove/onUp` return at once: HeliBoard behaves as before.

To remove the feature: delete those seven tracker lines + the LatinIME line; nothing else depends on them.

## Number row quick switch hook (11-30, branch `number-row`): `PointerTracker.java` only (+ one string of Thoth glue)

HeliBoard's own **Show number row** preference (`show_number_row`) is the only setting. Logic lives in `hermes/ThothNumberRow.kt`
(pure: shared pref access, wording, hold-vs-slide rule; glue `ThothNumberRowGlue` flips the pref and calls
`KeyboardSwitcher.reloadKeyboard()`, no app restart). Doors: ?123 hold (below), the Number row chip (`HermesController` Page.SYMBOLS),
the Command layer N tile (`ThothCommand` item `number_row`). No new core files; `PointerTracker.java` gets four small spots:

1. field `mThothQ123`: true only when THIS press of ?123 switched letters -> symbols (HeliBoard switches on press) and the finger has not slid.
2. `onDownEventInternal`: reset the flag, set it from the layout-change result of the press (the one `if` is split into a `final boolean`).
3. `onMoveEvent`: a move beyond the Thoth slop clears the flag (a slide to a symbol key stays 100% stock).
4. `startLongPressTimer` + `onLongPressed`: own hold time (1.5x) for ?123 while the flag is set; the existing hold-menu `if` also accepts ?123 when the finger is still.
HeliBoard's "long press ?123 for numpad" option, when on, wins (our hold does not start). With the Hold actions switch `?123 key (number row)` off, nothing changes.

## Idea capture + locked-device guard (11-30, branch `idea-capture`): three small core spots

New Thoth files only otherwise (`ThothIdea*.kt`, `ThothLockGuard.kt`). Core files touched:

1. `AndroidManifest.xml`: three activities/aliases (`ThothIdeaActivity` with showWhenLocked + share filter, launcher alias `Thoth Idea`, `ThothIdeaSyncService` job service) and `ACCESS_NETWORK_STATE` for the retry job.
2. `latin/LatinIME.java` `tryShowClipboardSuggestion()`: first line returns false when `ThothLockGuard.locked(this)` (no clipboard suggestion over a lock screen).
3. `keyboard/KeyboardActionListenerImpl.kt` `onCodeInput`: right after HeliBoard's own `mIsLocked && isIsBlockedWhenLocked` check, the same codes (Settings, Clipboard, Clipboard paste, floating window) are also refused when `ThothLockGuard.locked(latinIME)` is true. HeliBoard's flag is `isDeviceLocked` read once per settings load; ours also checks `isKeyguardLocked` and asks on every key.

Thoth-side guard points (not core): `HermesController.open()` (every panel except the ?123 chip row and the idea confirm row), `commandRun()` (every Command layer item), `holdSelect()` (every hold-menu item), `sendCode()` (clipboard). To remove: delete the two core lines above; the Thoth ones are in `ThothLockGuard` calls.

## Idea System Phase 3: Idea Bar + Ideas list (branch idea-bar)
New Thoth files only: `hermes/ThothIdeaBar.kt` (pure logic), `hermes/ThothIdeaPanel.kt` (Android glue).
Touched Thoth-owned files (no HeliBoard core file touched): `HermesController.kt` (Page.IDEABAR, overflow chip, onFieldChanged wipe), `ThothHold.kt` / `ThothHoldMenu.kt` (HoldKey.IDEA: Idea Bar first, field-text save second, Idea Bar hidden while locked), `ThothLockGuard.kt`, `ThothIconStrip.kt` (bulb hold menu; tap unchanged), `ThothCommand.kt` (tile I > Idea Bar), `ThothPanels.kt` (Back closes the list), `ThothPrivacy.kt` (idea_bar counter).

Follow-up 12-01 (t_0427d066): still no HeliBoard core file touched. Changed Thoth-owned `ThothIdeaPanel.kt` only: a busy bar with Cancel for the model actions (`assistToken` drops a cancelled or superseded answer) and readable accent chips in light mode (falls back to the key text colour when the Enter-icon colour has contrast below 3:1 on the accent).

## Idea System Phase 4: Obsidian row, templates, pin note (12-01, branch idea-obsidian-row)
New Thoth files only otherwise: `ThothObsidianEdit.kt` (pure edit logic), `ThothObsidian.kt` (InputConnection glue), `ThothTemplates.kt`, `ThothTemplatesGlue.kt`, `ThothPinNote.kt`, `ThothObsidianActivity.kt`. Touched Thoth-owned files: `HermesController.kt` (Page.OBSIDIAN, template pages, pin flow), `HermesClient.kt` (hidden mode TEMPLATE_BLANKS), `ThothWrite.kt`, `ThothHold.kt` (Templates hold item), `ThothCommand.kt` (T tile), `HermesSettingsActivity.kt`, `ThothIdeas.kt` (two `private` to `internal` for the template store). HeliBoard core: only `AndroidManifest.xml` (one activity, `ThothObsidianActivity`). To remove: delete that manifest block and the Thoth files above.

## App rows (12-02, branch app-rows from idea-obsidian-row)
New Thoth files: `hermes/AppRowProfiles.kt` (pure: package -> profile, buttons, saved choices, hide rules, height rule), `hermes/AppRowView.kt` (the 38 dp row view + `ThothAppRows` glue), `hermes/AppRowSettings.kt` (Settings > App rows). Tests: `AppRowProfilesTest`.
HeliBoard core files touched (one line each, all call `ThothAppRows`):

| File | Why |
|---|---|
| `res/layout/main_keyboard_frame.xml` | The `AppRowView` (38 dp, GONE by default) between the strip container and the keys. |
| `latin/utils/ResourceUtils.java` `getKeyboardHeight` | `return ThothAppRows.keyHeight(res, default, scale)`: with a row the keys are capped at (old 100% height - row), so the row adds no net height. |
| `keyboard/KeyboardSwitcher.kt` | `loadKeyboard`: `ThothAppRows.prepare(...)` first (picks the row from the package before the key height is computed). `updateInsets`: the visible top also moves up by the row height. |
| `latin/settings/Defaults.kt` | `PREF_KEYBOARD_HEIGHT_SCALE` default 0.94 (was 1.0). HeliBoard's own setting, nothing new stored. |
| `AndroidManifest.xml` | One activity `ThothAppRowsActivity`. |
Thoth-owned edits: `HermesController.kt` (`runAppRow`, `reopenObsidianRow`, Obsidian popup now lies over the app row, `bind` calls `prepare`), `HermesSettingsActivity.kt` (button).
Key-height bar (12-16, polish2): hold ?123 > Height, Command layer H > Height, Settings > Typing > Key height. New Thoth files: `hermes/ThothHeight.kt` (pure step/clamp/two-sizes logic + `ThothHeightGlue`), tests `ThothHeightTest`. Two remembered sizes: apps without a row use HeliBoard's own `keyboard_height_scale` pref (no second height system); apps with a row use `rowscale=NN` in the existing `app_rows_cfg` text (absent = same as the plain size). Core files touched this change: `latin/utils/ResourceUtils.java` (no new edit: `ThothAppRows.keyHeight` now applies `effectiveScale`) and `keyboard/KeyboardView.java` (two `effectiveScale` reads, see table above). "Row adds no height" now defaults OFF; a one-time migration (flag `approw_keep_off_migrated` in `hermes_ai` prefs) turns it OFF on existing installs. The setting stays in Settings > App rows. The bar is layout only, so it opens in password fields and while locked.
Row position (12-02, approws4): the row is the FIRST child of `main_keyboard_frame.xml` (above the icon bar; the layout file order changed: row, strip_container, keyboard wrapper). `AppRowView.place(above)` re-parents it under `strip_container` when Settings > App rows > Row position = Below; called from `ThothAppRows.prepare` (next field, no restart). Saved as `pos=above|below` in the existing `app_rows_cfg` text. No new core file; height rule untouched (same total in both positions). The Obsidian chip popup positions itself from the row's window location, so it follows the row in either position.
To remove: master switch in Settings > App rows (row gone, keys exactly the slider height); Row position = Below restores the old order. To remove the code: revert these lines; nothing else depends on them.

## Diary D3: strip Diary icon, chip rows, hold menu, voice, sealed queue, Kotlin rank port (12-03, branch diary from app-rows)
New Thoth files: `hermes/ThothDiaryRank.kt` (pure, port of Mauj `rank.ts`, tested on the SAME fixture `src/test/resources/diary-rank.json`), `ThothDiaryLogic.kt` (pure: voice splitter + matcher, entries, gates, hold helpers), `ThothDiaryQueue.kt` (pure sealed queue, same Storage/Crypto seams as the idea queue), `ThothDiaryCache.kt` (pure: the phone own sealed copy of the Mac log + pin/hide/always), `ThothDiary.kt` (Android glue: storage, the two Mac calls, retry job), `ThothDiaryVoice.kt` (one-shot Say it), `ThothDiaryUi.kt` (chip rows, Undo bar, hold items), `res/drawable/thoth_ic_diary.xml`. Tests: `ThothDiaryRankTest`, `ThothDiaryLogicTest`, `ThothDiaryQueueTest`, `ThothDiaryWiringTest`.
HeliBoard core files touched (one line each):

| File | Why |
|---|---|
| `keyboard/internal/keyboard_parser/floris/KeyCode.kt` | `HERMES_DIARY = -10069` + added to the pass-through list (Diary icon code). |
| `keyboard/KeyboardActionListenerImpl.kt` | `KeyCode.HERMES_DIARY` joins the strip codes routed to `HermesController.onStripKey`. |
| `AndroidManifest.xml` | One job service `ThothDiarySyncService` (retry of queued entries; same pattern as `ThothIdeaSyncService`). |

Thoth-owned edits: `HermesController.kt` (strip door, `dismiss()` and `open()` close the chip rows, hold items, `diaryFieldText()`), `ThothLayout.kt` (strip item `diary`; `AI_PILL_DP` 64 -> 58 so nine icons still fit 384 dp), `ThothIconStrip.kt` (icon, hold menu, AI pill side padding 10/12 -> 8/8 dp), `ThothHold.kt` (`HoldKey.DIARY` + four items), `ThothPrivacy.kt` (`Feature.DIARY`), `ThothPrivacyActivity.kt` (Diary section: switch, waiting count, Reset chip learning). Mac side: `api/diary_routes.py`, `api/keyboard_api.py` (`POST /v1/diary`, `GET /v1/diary/history`).
To remove: delete the three core lines above and the Thoth files; the Mac routes are independent.
