# Plan: chat images, keyboard, callsign suggestions and map tracking

**Architect: APPROVED** (2027-01-01).

Final plan, with the architect's decisions worked in. Requirements are in `request.md`. S1 to S8 are requirements too; S9 to S11 are out of scope.

Path shorthand: `T/` = `feature/transceiver/src/main/kotlin/com/radiome/feature/transceiver/`,
`P/` = `core/protocol/src/main/kotlin/com/radiome/core/protocol/`,
`UT/` = `feature/transceiver/src/test/kotlin/com/radiome/feature/transceiver/`,
`CT/` = `feature/transceiver/src/testDebug/kotlin/com/radiome/feature/transceiver/ui/`.

## Approach

No new dependency, no wire or database change. One new source file, the picture viewer. Everything else extends what is there.

### D1. Picture viewer

- New `T/ui/ImageViewer.kt`, a full-screen Compose `Dialog` (`usePlatformDefaultWidth = false`, `decorFitsSystemWindows = false`).
- `TransceiverApp` holds one state: the open record's id, `rememberSaveable<Long?>`. It draws the viewer while that id is in
  `history`, so deleting the record hides it. Do not clear the id when it is missing: after a process restart the history is empty
  for a moment. Only Back and Close clear it.
- Chat and History both already receive `HistoryActions`. Add `onOpenImage: (TransferRecord) -> Unit = {}` there.
- The screen underneath stays composed, so Back and Close return to the same scroll position (R1.3). A dialog also receives Back
  before the conversation's own `BackHandler`, which an overlay would not guarantee after a rotation.
- In chat, the bubble's existing empty `onClick` opens the picture. No second click handler goes on the picture, because it would
  swallow the long-press (R1.6).
- Zoom and pan: `rememberTransformableState` and `graphicsLayer`, scale 1 to 8, pan limited to the picture's edges.
  Zoom resets on rotation.
- `displayImageBytes` returns a new array for progressive pictures, so `PayloadImage` would decode again on every keystroke, up to
  4 MB per picture. Chat, History and the viewer each keep the bytes:
  `remember(r.id, r.payload?.size) { displayImageBytes(...) }`.

### D2. One size check

- `Presenters.tooLarge(bytes: Int, encrypt: Boolean): String?` returns the existing "Too large to send" notice, or null if it fits.
  The limit is `SecureEnvelope.MAX_DATA_BYTES` (65,535) when encrypted and `Payload.MAX_BYTES` (512 KB) otherwise. It applies to the
  data alone, whatever the name length. No other code knows the limit. Pass the `encrypt` of the options that will really be sent.
- `TransceiverViewModel.fitsOnAir` takes a byte count and uses it. Callers: send, queue and schedule for text, images and files,
  plus `resend` and `resendAllFailed`. A refused draft stays in the composer.
- `ScheduledSender.deliver` checks again with the options that really apply. Encryption may have been turned on after scheduling,
  and today that would throw. Queue items keep the options they were checked with, so they need no second check.
- Voice notes (30 s) and quick messages (60 characters) cannot reach the limit and are not checked when first sent.

### D3. Keyboard

- `TransceiverApp` wraps the tabs in one `Box` with `padding(padding).consumeWindowInsets(padding).imePadding()`.
  `ChatScreen` loses its own `imePadding()`. No tab may add keyboard or tab bar padding of its own.
- The `SnackbarHost` moves from the Scaffold slot into that `Box` (S3). Adding `imePadding` in the slot would count the tab bar twice
  again. It is aligned to the top while the keyboard is open (`WindowInsets.isImeVisible`), so a notice never covers the text being
  typed, and to the bottom otherwise, as today.

| Screen | Effect |
|--------|--------|
| Conversation | The message bar sits on the keyboard, no band |
| Chat list, Radio, History, Settings | The scrolling area ends at the keyboard, so Compose scrolls the focused field into view and the end is reachable |
| Map | No text field, so no change |
| Any, keyboard closed | Same as today |
| "Schedule a message" | Separate window, not affected. Handled in T5 |

- S2: the message list uses `reverseLayout = true` with the item order reversed, so its bottom edge stays put when the keyboard opens.
  There is no scroll arithmetic.
- R3.6: in the chat list, "Open" and "Add group" become `trailingIcon` text buttons inside full-width fields, like "Show" in the
  passphrase field. Width and centring then hold in every language and text size.

### D4. Suggested callsigns

- `Chat.knownStations(...)` (pure) merges in this order, without repeats: stations heard now, history peers, map positions (not our own),
  stored heard callsigns, joined groups. It drops blank names and the phone's own callsign. It reads `r.peer`, not `Chat.peerOf`,
  which hides the sender of a broadcast or group message. Groups come only from the joined list, so skip peers that are groups.
- `Chat.suggestions(known, typed)` (pure) keeps names containing the typed text, drops an exact match, and returns at most 20.
- History and positions are already stored. Stations that were only heard are not, so the newest 12 are kept as
  `RadioSettings.heardCallsigns`, next to `groups`.
- Every time a callsign is heard, store `(that callsign + stored list).distinct().take(12)`, computed inside
  `settingsRepository.update`, so a station heard again counts as newest, also after a restart (R4.3). DataStore writes nothing
  when the order is unchanged. The in-memory heard list is never copied into the stored one, and suggestions take a station
  "heard now" only while it is still stored, so "Restore default settings" really forgets it. The chat list keeps it until restart.
- Deleting history and positions does not remove a heard callsign. It goes when 12 newer stations have been heard, or with "Restore
  default settings".
- UI: one `CallsignSuggestions` chip row **above** each field. Compose scrolls only the focused field into view, so a row below it would
  be hidden by the keyboard. The row keeps its height while `known` is not empty, so the field does not jump as matches change.
- It replaces Radio's "heard" chips (S8). A clear button in Radio's "To" field replaces the old "All" chip.

### D5. Following a station

- State: `followed: String?` (a `MapGeo.key`) in `TransceiverApp`, `rememberSaveable`. `MapScreen` gets `followed` and `onFollow`.
  It survives tab switches because it lives above the tabs. On return the map opens that station's details and centres on its
  latest fix. Every start and stop goes through `onFollow`; `TransceiverApp` only stores the value.
- Each new fix calls `animateTo(point)` without a zoom, so the user's zoom is kept.

| What happens | Follow station |
|--------------|----------------|
| Follow chip tapped again | Ends |
| One-finger drag on the map, past the touch slop | Ends |
| Pinch zoom, or a tap that trembles | Continues |
| My location, Show all, Clear positions | Ends |
| Another station picked in the list, or its Center button | Ends, otherwise the next fix would pull the map away |
| The followed station picked in the list, or its Center button | Continues |
| Follow on another station | Moves to that station |
| Marker tapped (also another station's), panel closed, tab switched | Continues |
| Follow station turned on | "Follow me" ends |

- A drag is detected with a touch listener on the `MapView`, which sees touches before osmdroid handles them. Map scroll events cannot be
  used, because our own `animateTo` raises them too.
- The listener counts a drag only past the system touch slop, and only if that gesture never had a second finger. When one finger of a
  pinch lifts first, the other still sends one-finger moves.
- It returns false and calls `onFollow(null)` without reading `followed`, because the map factory keeps the values of the first
  composition.

## Tasks

One task at a time, T1 to T8, in this checkout. No worktrees and no commits. Each task ends with the project compiling and its
tests passing. The baseline on unchanged `main` has no failures (see Commands), so any failing test is a regression.

### T1. Bigger sizes and documents (R2.1, R2.3, R6.3, S6)

- **Files:** `P/image/ImagePipeline.kt`, `T/image/AndroidImageCodec.kt`, `docs/PROTOCOL.md`, `README.md`,
  `core/protocol/src/test/kotlin/com/radiome/core/protocol/ImagePipelineTest.kt`, `.../PacketizerTest.kt`.
- Add `PX_480`, `PX_640`, `PX_1024` to `MaxEdge`. The size chips list the enum, so they appear by themselves. Defaults stay.
- Codec: correct the comment about the 320 px preset. `LOAD_MAX_EDGE` stays 1024.
- `PROTOCOL.md`: the size list (line 146) and the position air time (line 270). `README.md`: picture sizes, viewer,
  following, and the suggestions with the rule for forgetting a heard callsign (D4).
- **Check:** unit tests below.

### T2. Size check, known stations, stored heard list (R2.2, R2.4, R2.5, R4.2 to R4.5, R6.2, S4, S5)

- **Files:** `T/TransceiverModels.kt`, `T/TransceiverViewModel.kt`, `T/Chat.kt`, `T/link/ScheduledSender.kt`,
  `T/settings/RadioSettings.kt`, `T/settings/SettingsRepository.kt`, `UT/Fakes.kt`, `UT/TransceiverViewModelTest.kt`,
  `UT/ChatTest.kt`, `UT/ScheduledSenderTest.kt`, `UT/SettingsTest.kt`.
- D2 as described. In `scheduleDraft`, check before the draft is cleared.
- In `resendAllFailed`, oversize records are skipped with the notice, and are neither counted nor marked as sent again. If nothing is
  left to queue, show only that notice, not "0 failed messages".
- `ImageDraftUi.large`: over `Files.WARN_BYTES`, like `FileDraftUi.large`.
- D4: the two functions in `Chat`, `heardCallsigns` with its clean-up in `sanitized()`, its storage key, and
  `knownStations: StateFlow<List<String>>` in the view model, built like `chatThreads`.
- On `StationHeard`, update the heard list first, then store it by the rule in D4.
- `heardStations` stays; the chat list uses the same data.
- **Check:** unit tests below.

### T3. Texts and Settings (R3.6, R6.1, S6)

- **Files:** `T/i18n/Armenian.kt`, `T/i18n/Russian.kt`, `T/ui/SettingsScreen.kt`, `UT/I18nTest.kt`.
- Add every text under "New texts" to both tables. Remove the two replaced ones.
- Settings: use the new position help and beacon speed help. The quick message "Add" button moves into `trailingIcon`, as in D3.
- **Check:** `I18nTest` lists the new keys and requires each in both languages.

### T4. Follow on the map (R5.1 to R5.6, R6.2, S7)

- **Files:** `T/ui/MapScreen.kt`, `CT/MapScreenTest.kt`.
- New parameters `followed: String? = null`, `onFollow: (String?) -> Unit = {}`. `selected` starts as `followed`.
- All rules of the D5 table, including `onFollow(null)` when clearing positions is confirmed. Turning Follow on also clears a pending `followRequested`.
- Recentre in a `LaunchedEffect` keyed on the map, `followed` and the station's `position`. Wait until `centered` is true, so the first
  framing of all stations does not override it.
- Details panel: a `CheckChip` "Follow", not for the phone's own position. The button row becomes a `FlowRow`, so long translations
  wrap. While following, show "Following · last fix ..." and, from 15 minutes (`MapGeo.FRESH_MS`), the hint of S7.
- Station list: add "Following" to that station's line.
- `StationLayers.render`: when Trails is off, pass only the followed trail. Draw it last, opaque and 7 dp wide (others 4 dp).
  Add `followed` to the redraw signature.
- **Check:** UI tests below.

### T5. Viewer, suggestion row, History, schedule dialog (R1.1 to R1.5, R3.3, R4.1, R4.4)

- **Files:** new `T/ui/ImageViewer.kt`, `T/ui/Components.kt`, `T/ui/ScreenComponents.kt`, `T/ui/HistoryScreen.kt`,
  `T/ui/ScheduleDialog.kt`, new `CT/SharedUiTest.kt`.
- `ImageViewer(record, onDismiss)`: remembered display bytes (D1) and `PayloadImage` at full size, on the theme's `surface` colour. Close button
  top right inside `safeDrawingPadding()`.
- `PayloadImage`:
  - `enlarge: Boolean = false` applies the picture's `aspectRatio`, so a small picture grows to the space it is given.
  - Smooth scaling (`FilterQuality.Medium`) when the long edge is over 320 px. Nearest neighbour makes a shrunk 1024 px picture jagged.
  - The "could not be decoded" text uses the theme's `error` colour.
- `CallsignSuggestions(known, typed, onPick)` in `ScreenComponents.kt`: a scrolling row of `SuggestionChip`,
  at least 48 dp high. Nothing at all when `known` is empty.
- History: `HistoryActions.onOpenImage`, remembered display bytes, a labelled `clickable` on the picture, and `known: List<String> = emptyList()` passed on to
  `NewScheduleDialog`.
- Schedule dialog: suggestions above "To".
- Schedule dialog and keyboard: build the first option that passes on both the API 36 and an API 35 emulator.
  - **Pass:** with the keyboard open and focus in each field in turn, both fields, Schedule and Cancel can be brought fully into view
    and tapped.
  - **A:** unchanged.
  - **B:** `DialogProperties(decorFitsSystemWindows = false)` and `Modifier.imePadding()` on that `AlertDialog`.
  - **C:** a full-window `Dialog` with the viewer's settings, and the same title, scrolling content and buttons centred in a box with
    `safeDrawingPadding()` and `imePadding()`.
  - If no emulator can be used, build C. It does not depend on how Android moves the window.
  - Report which option was built and what was seen.
- **Check:** UI tests below.

### T6. Chat (R1.1, R1.5, R1.6, R3.1, R3.6, R4.1, R4.4, S1, S2)

- **Files:** `T/ui/ChatScreen.kt`, `CT/ScreensRedesignTest.kt` (chat cases).
- Bubble: a tap on a bubble with a stored picture calls `historyActions.onOpenImage`, with the click label "Open picture". The picture
  uses the remembered display bytes (D1) and `enlarge` inside 260 x 260 dp.
- `receiptColor(status)`: `onPrimaryContainer` for delivered, `error` for failed, otherwise as today.
- Remove `imePadding()`.
- Message list (S2): `reverseLayout = true`. Waiting items first, newest first, then messages, newest first. Use
  `spacedBy(6.dp, Alignment.Top)`, so a short chat stays at the top. A new message scrolls to item 0.
- New chat rows: `trailingIcon` buttons. Suggestions above "New chat with" only. Remove groups from `known`
  before passing it to the row, so that with only groups known the row is absent. New parameter
  `known: List<String> = emptyList()`.
- Message bar: attach and send each sit in a box as high as a one-line field,
  `max(56 dp, bodyLarge line height + 32 dp)`, so they stay centred with larger text.
- **Check:** UI tests below. The keyboard itself is tested in T7.

### T7. Radio and wiring (R1.3, R2.2, R3.1, R3.2, R3.4, R4.1, R5.5, S3, S5, S8)

- **Files:** `T/ui/RadioScreen.kt`, `T/ui/TransceiverApp.kt`, `CT/ScreensRedesignTest.kt` (Radio cases), new
  `CT/TransceiverAppTest.kt`.
- Radio: replace `heard` with `known`, the chip row with `CallsignSuggestions` above the field, and add the clear button. Move the file warning into a
  small private composable and show it for large pictures too, with the picture text.
- `TransceiverApp`: viewer state (D1), insets and snackbar (D3), `known` for Radio, Chat and History, `followed` for the map (D5).
- **Check:** UI tests below.

### T8. Full run and device check

- Run the full build, then the "Emulator" checklist. Report the real-phone checks as still open. They belong before release.

## New texts

The Armenian and Russian are proposals. A native speaker should read them before release.

| English | Armenian | Russian |
|---------|----------|---------|
| Open picture | Բացել նկարը | Открыть фото |
| This is a large picture for a radio link. Make sure the channel is free for that long. | Սա մեծ նկար է ռադիոկապի համար։ Համոզվեք, որ ալիքն այդքան ժամանակ ազատ կլինի։ | Это большое фото для радиоканала. Убедитесь, что канал будет свободен всё это время. |
| Clear recipient | Մաքրել ստացողին | Очистить получателя |
| Follow | Հետևել | Следить |
| Following | Հետևում եք | Слежение |
| Following · last fix %s | Հետևում եք · վերջին դիրքը՝ %s | Слежение · последняя точка %s |
| No new position for a while. Positions arrive only when the other phone sends them. Automatic sending is turned on there, in Settings. | Որոշ ժամանակ նոր դիրք չկա։ Դիրքերը գալիս են միայն, երբ մյուս հեռախոսն ուղարկում է դրանք։ Ավտոմատ ուղարկումը միացվում է այնտեղ՝ կարգավորումներում։ | Новых координат давно не было. Они приходят, только когда их отправляет другой телефон. Автоматическая отправка включается там, в настройках. |
| While the radio is on. Each position takes about 19 s of air time at Robust, 9 s at Standard and 5 s at Fast. | Քանի դեռ ռադիոն միացված է։ Յուրաքանչյուր դիրք զբաղեցնում է եթերը մոտ 19 վ Robust, 9 վ Standard և 5 վ Fast արագությամբ։ | Пока радио включено. Каждая отправка координат занимает эфир около 19 с в режиме Robust, 9 с в Standard и 5 с в Fast. |
| Robust reaches furthest but takes the most air time. | Robust-ը հասնում է ամենահեռուն, բայց ամենաշատ եթերն է զբաղեցնում։ | Robust достаёт дальше всего, но дольше всего занимает эфир. |

In the last two rows, replace Robust, Standard and Fast with the translations those tables already use. The last two texts replace
"While the radio is on. Each beacon takes a few seconds of air time." and "Positions are tiny, so Robust costs little and reaches
furthest."

## Tests

### Unit tests

| File | Cases |
|------|-------|
| `ImagePipelineTest` | 1024 px choice gives a 1024 px long edge; a smaller source is not enlarged |
| `PacketizerTest` | Air time of a sealed position (63 bytes, 64-byte chunks, with callsign) rounds to 19, 9 and 5 s. If not, correct the texts |
| `TransceiverViewModelTest` | 65,535 bytes encrypted is sent and 65,536 refused, for image and file, on Send, Queue and Schedule, with the draft kept; the same image goes out unencrypted; over 512 KB is refused; oversize Resend is refused; "Resend all" with only oversize records gives just the size notice; `knownStations` has a heard station after a new view model on the same settings; with 12 stored, the 13th drops the one heard longest ago, not one heard in this session |
| `ScheduledSenderTest` | 65,536 bytes scheduled in clear, encryption turned on later: notice, no crash, next item still goes out. A one-time item is removed. A repeating one stays and gives the notice each time |
| `ChatTest` | Merge order, no repeats, the sender of a broadcast and of a group message is known, own callsign and blanks dropped, groups only if joined; filter, exact match, limit, nothing known |
| `SettingsTest` | `heardCallsigns` round trip and limit of 12; an unknown stored size name falls back to 240 |
| `I18nTest` | Every new text is in both tables |

`FakeCodec` gets an optional fixed output size, because its normal output cannot reach the limits.

### UI and integration tests (Robolectric and Compose)

| File | Cases |
|------|-------|
| `MapScreenTest` | Every row of the D5 table that a tap or swipe can trigger, including a pinch where one finger lifts first; the map centre follows a new fix and the zoom stays; the hint appears from 15 minutes; no Follow on the own position |
| `SharedUiTest` | Viewer opens, closes, and survives undecodable bytes; History picture tap; suggestion tap fills the schedule field; the row keeps its height when nothing matches and is absent when nothing is known |
| `ScreensRedesignTest` | Picture tap opens and long-press still shows the menu; a small picture is drawn 260 dp wide; both chat list fields have equal width, also at font scale 1.3; attach and send centres match the field's; the newest message stays visible when the height shrinks; a short chat starts at the top, in the right order; delivery colours reach 4.5:1 in the light and dark theme; the large picture warning; Radio suggestions and clear button |
| `TransceiverAppTest` | Real view model with the fakes. With keyboard insets dispatched, the message bar's bottom is at the keyboard's top, and a notice is at the top; without them, the notice is at the bottom and the message bar on the tab bar; `followed` survives Map, Chat, Map; closing the viewer returns to the same conversation |

## Commands

Git Bash, from the project root:

```
export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"
./gradlew :core:protocol:test --console=plain                                  # T1
./gradlew :feature:transceiver:testDebugUnitTest --console=plain               # T2 to T7
./gradlew :feature:transceiver:testDebugUnitTest --tests "*MapScreenTest"      # one class
./gradlew test assembleDebug --console=plain                                   # T8, the same as CI
```

Found on this machine on 2027-01-01:

- **JDK:** Java is not on the path and `JAVA_HOME` is not set. Android Studio's JDK 21.0.10 starts Gradle 8.14.3. CI uses JDK 17.
- **Android SDK:** found through `local.properties`. Platform 36, build tools 36 and NDK 27.0.12077973 are installed.
- **Gradle:** the user approved downloads from the repositories the project already configures. They are done.
- **Baseline:** `./gradlew test assembleDebug --continue` on unchanged `main` (`71e8ceb`), run by the coordinator:
  BUILD SUCCESSFUL, 325 test results, 0 failed, 0 skipped.
- **Emulators:** `Pixel_4` (API 36), `seven` and `ten` (API 35 tablets). None was started. No API 26 image is installed.

## What to check by hand

### Emulator

- R3.1 to R3.4 on every screen and in the schedule dialog, with the on-screen keyboard, gesture and 3-button navigation, and
  "Larger text". API 36 and 35.
- R3.5 on API 26: needs a phone or a system image download.
- Zoom and pan in the viewer, and following while the map is dragged and pinched.

### Real phones only

- The same keyboard checks with the user's own keyboard app and phone, including the case in screenshot 2.
- A 640 and a 1024 px picture over the real radios: does the radio cut off during a long transmission, and how long does it take with
  repairs?
- An older app version receiving a 1024 px picture (R2.3).
- Receiving 28 KB on a slow phone, since each chunk rewrites the earlier ones.
- Real WebP sizes, and following a moving station with automatic sending on.

## Requirement coverage

| Requirement | Tasks |
|-------------|-------|
| R1.1 to R1.6 | T5, T6, T7 |
| R2.1 to R2.5 | T1, T2, T7 |
| R3.1 to R3.6 | T3, T5, T6, T7, T8 |
| R4.1 to R4.5 | T2, T5, T6, T7 |
| R5.1 to R5.6 | T4, T7 |
| R6.1 to R6.3 | T1 to T7 |
| S1, S2 | T6 |
| S3, S5, S8 | T7 (S5 also T2) |
| S4 | T2 |
| S6 | T1, T3 |
| S7 | T4 |

## Decisions

- All of the architect's changes, O1 to O9, and both cuts are in the plan. No objection was rejected.
- **Stored heard callsigns:** kept, because the user chose every station heard. There is no delete button.
- **Follow** also ends on picking or centring another station.
- **Suggestions** sit above the field, **notices** at the top while the keyboard is open.
- **Message list** is reversed instead of scrolled by hand.
- **Cut:** parallel work in worktrees, and a second reset of `followed` in `TransceiverApp`.
- **Accepted limits:** a repeating scheduled message that is too large stays on the list and gives the notice each time. Receive speed
  at 28 KB, radio time-out and API 26 are checked by hand before release.
