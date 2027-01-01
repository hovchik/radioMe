# QA report: chat images, keyboard, callsign suggestions and map tracking

## QA plan

U = unit, I = integration (Robolectric/Compose with real screens, view model and settings store), E = emulator.
"New" marks a test added in this QA step. Expected results come from `request.md`.

| Req | Case (normal, failure and edge) | Kind |
|-----|---------------------------------|------|
| R1 | Tap opens the viewer from chat and History; Close; long-press menu still works; small picture fills 260 dp | I, E |
| R1 | Android Back closes a History viewer and returns to History (New); deleting the open record closes it (New) | I |
| R1 | Progressive picture opens at the sharpest level (New); undecodable bytes show the text, no crash | I |
| R1 | Pinch zoom, pan when zoomed, rotation | E |
| R2 | 1024 px long edge, no enlarging; unknown stored size falls back to 240 | U |
| R2 | 65,535 encrypted sent, 65,536 refused (image, file; Send, Queue, Schedule); over 512 KB refused; oversize resend; scheduled item after encryption turned on | U, I |
| R2 | Size chips on a device; older app receives a 1024 px picture | E, not testable |
| R3 | Bar on keyboard, notice position (I); focused Settings field above the keyboard (New) | I |
| R3 | Every field with gesture and 3-button navigation, Larger text, API 36 and 35; schedule dialog; API 26 | E |
| R4 | Merge order, own callsign and blanks dropped, groups only joined, filter, exact match, limit, nothing known | U |
| R4 | Heard event reaches the Radio field and a tap fills it (New); survives a restart | I, E |
| R4 | Newest 12 kept; station heard again counts as newest across restarts (New); Restore defaults removes them (New); deleting history and positions keeps them (New) | U |
| R5 | Chip on/off, drag ends, pinch and trembling tap keep, buttons and other station end, recentre keeps zoom, tab switch keeps | I, E |
| R5 | Clear positions ends following (New); followed trail shown with Trails off and stands out (New) | I |
| R5 | Follow after process death | E |
| R6 | New texts in Armenian and Russian; README and PROTOCOL.md | U, review |
| S1 | Status colours reach 4.5:1 in both themes | I |
| S2 | Newest message stays visible when the height shrinks | I, E |
| S3 | Notice above the keyboard | I, E |
| S4 | File limit shared with pictures | U |
| S5 | Warning above 8 KB only | I, E |
| S6 | Position air time 19/9/5 s | U, review |
| S7 | Hint from 15 minutes | I, E |
| S8 | Radio uses the shared suggestions | I, E |

## Results (2027-01-02)

**Verdict: FAILED.** Two new tests fail on real defects against R4.3.

### Commands and counts

Git Bash, project root, `JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"`:

```
./gradlew cleanTest cleanTestDebugUnitTest cleanTestReleaseUnitTest test assembleDebug --no-build-cache --continue --console=plain
```

| Run | Results | Failed | Skipped | Build |
|-----|---------|--------|---------|-------|
| Developer's code, before new tests | 370 | 0 | 0 | successful |
| With new tests | 383 | 4 (2 tests, each in debug and release) | 0 | failed on those 2 tests |

Per module in the second run: core/audio 19+19, core/dsp 29, core/protocol 51, data 12+12, feature/transceiver 144 debug and 97 release.

New tests (10): `TransceiverViewModelTest` 3, `SharedUiTest` 1, `MapScreenTest` 2, `TransceiverAppTest` 4. No production code changed.

### Defects, by severity

**D1. Medium, existed before this change. The picture preview in the composer says "Image could not be decoded".**
`ui/RadioScreen.kt:602` passes the progressive container to `PayloadImage` without `displayImageBytes`.
Steps: Radio, Image, pick a photo, keep "Preview first" on, size 240 px. Size and air time show, the preview does not.
Seen on API 36 (`i-240.png`). It goes away when the full picture is over 64 KB, because no container is built then.

**D2. Low to medium. "Restore default settings" does not forget heard callsigns (R4.3).**
`TransceiverViewModel.kt:487-493`: the in-memory heard list is not cleared, so it is still suggested and is stored again.
Steps: hear EK2B, restore defaults, hear another station: EK2B is stored again.
Test `restoringDefaultsForgetsHeardCallsigns`.

**D3. Low. A station heard again does not count as newer after a restart (R4.3 "newest 12 are kept").**
`TransceiverViewModel.kt:488` returns early for a callsign already stored, so its place is not refreshed.
Steps: 12 stored, hear the oldest again, close the app, reopen, hear a new station: the one just heard is dropped.
Test `aStationHeardAgainCountsAsNewestAfterARestart`. The plan (D4) specifies this behaviour; the requirement does not.

**D4. Low. Status bar icons are invisible in the picture viewer in the light theme.**
`ui/ImageViewer.kt:40`: white clock and icons on the light surface (`h-open.png`, `v-open-chat.png`).

**D5. Low. After process death, following stays on but the details panel does not reopen.**
`ui/MapScreen.kt:151, 426-429`: the selection is dropped while positions are still loading.
Steps: follow a station, press Home, `adb shell am kill com.radiome`, reopen. The map centres on the latest fix with the
highlighted trail and the list says "Following", but the age of the fix (R5.6) needs a tap on the station.

Observations, not counted as defects:
- R5.4 says following ends when the user "picks another station". Tapping another station's marker keeps it (plan D5).
  The product owner should decide which is meant.
- The app's "Larger text" does not enlarge the schedule dialog's text. The dialog is a separate window; not introduced here.

### Emulator checks

Screenshots: kept on the development PC, outside the repository. History, positions and one stored heard callsign were test records written
into the debug app's database and settings, because only a radio can deliver them. Pinch gestures were sent through the
emulator console.

| Check | Pixel_4, API 36 | ten, API 35 |
|-------|-----------------|-------------|
| Keyboard: chat list, conversation, Radio To and Message, Search, callsign, passphrase, quick message, schedule dialog; gesture navigation | pass | pass |
| Same, 3-button | pass | conversation and schedule dialog only, pass |
| Same, 3-button with the app's Larger text | pass | not run |
| Gesture navigation with Larger text | not run | not run |
| Notice above the keyboard | pass | pass (gesture) |
| Viewer: chat and History, pinch, pan stops at edges, Back, Close, rotation resets zoom, long-press menu | pass (D4) | not run |
| Map: follow, highlighted trail, drag ends, pinch and tab switch keep, new fix after process death re-centres | pass (D5) | not run |
| Suggestions: all three fields show them; filtering, pick, clear in Radio; stored heard callsign after restart | pass | shown in the schedule dialog |
| Sizes 128 to 1024 px, warning, encrypted oversize picture refused on Queue and Schedule with draft kept, no crash | pass (D1) | not run |
| File of 65,536 bytes refused, 65,535 queued, encryption on | pass | not run |

Emulator settings were restored. The debug app's data was put back to how it was found on both. Test files pushed to shared
storage were deleted. Both emulators, started for this run, were stopped.

### Result per requirement

| Req | Result | Evidence |
|-----|--------|----------|
| R1 | pass, D4 | UI tests; `v-*`, `h-*` |
| R2 | pass except R2.3 not tested | limit tests; `i-1024`, `i-refuse-*`, D1 is in the preview |
| R3 | pass except API 26 not tested | `gest-*`, `3btn*`, `a35-*` |
| R4 | **fail** (D2, D3) | tests; `s-*` |
| R5 | pass, D5 | `MapScreenTest`; `m-*` |
| R6 | pass | `I18nTest`, suite, README and PROTOCOL.md diff. R6.2 tests exist; the suite now fails on D2 and D3 |
| S1 | pass | contrast test |
| S2 | pass | UI test; `gest-conv-msg` |
| S3 | pass | `gest-notice`, `a35-notice` |
| S4 | pass | tests; 65,536-byte file on the device |
| S5 | pass | test at 8 KB and 8 KB + 1; `i-1024` |
| S6 | pass | `PacketizerTest`, texts |
| S7 | pass | test; `m-follow` |
| S8 | pass | UI tests; `s-radio` |

### Could not run or not verified

- API 26: no system image installed.
- Real radios: transmission time-out, real transfer time, receiving 28 KB on a slow phone, following a moving station.
- R2.3: no older app version was run. The diff changes no wire format file.
- Send (radio on) with pictures or files at the limit on a device: automated tests only.
- A new fix arriving while the map is open on a device: `MapScreenTest` only.
- Armenian and Russian: presence tested; wording and on-screen fit not reviewed.

## Final check (2027-01-02, independent verifier)

**Verdict: GAPS FOUND.** No open code defect was found and nothing is NOT MET. R2.3 and R3.5 could not be fully checked, so
not every requirement is proven. This section replaces the results above where they differ: those predate the fixes of D1 to D5.

**Retest:** the command above, run fresh: BUILD SUCCESSFUL, 385 results, 0 failed, 0 skipped. core/audio 19+19, core/dsp 29,
core/protocol 51, data 12+12, feature/transceiver 146 debug and 97 release. The debug APK was built.
`plan.md` lost no requirement or accepted suggestion.

### Defects

| # | Status | Fix in the code | Proof |
|---|--------|-----------------|-------|
| D1 | fixed | `RadioScreen.kt`, `ImageDraft` unpacks the draft with `displayImageBytes`; plain pictures pass through | `aPreviewFirstDraftShowsItsPicture` |
| D2 | fixed | `rememberHeard` stores only the callsign just heard; `knownStations` uses a heard station only while it is stored | `restoringDefaultsForgetsHeardCallsigns` |
| D3 | fixed | `rememberHeard` moves the callsign to the front inside the settings update | `aStationHeardAgainCountsAsNewestAfterARestart` |
| D4 | fixed by code review only | `ImageViewer.kt` sets the bar icon colour on the dialog's window | no test, not seen again on a device |
| D5 | fixed | `MapScreen.kt` keeps the selection while the position list is empty | `theFollowedStationsPanelOpensWhenPositionsArriveLate`; not repeated on a device |

After "Restore default settings", a callsign that is also in the history or on the map is still suggested. R4.3 covers only
stations that were only heard. No regression from the fixes was found. Storing a heard callsign does not ask for a link restart.

### Requirements

"Emulator" means the tester's checks above, done before the fixes. The verifier viewed 18 of the screenshots and ran no emulator.

| Req | Result | Code | Proof |
|-----|--------|------|-------|
| R1.1 | MET | `ChatScreen.kt` Bubble, `HistoryScreen.kt` HistoryRow | `ScreensRedesignTest`, `SharedUiTest` |
| R1.2 | MET | `ImageViewer.kt` | Emulator only for zoom and pan |
| R1.3 | MET | `TransceiverApp.kt`, `ImageViewer.kt` | `TransceiverAppTest` |
| R1.4 | MET | `Components.kt`, `ImageViewer.kt` | `SharedUiTest` |
| R1.5, R1.6 | MET | `ChatScreen.kt`, `Components.kt` | `aChatPictureIsEnlargedOpensOnTapAndKeepsItsMenu` |
| R2.1 | MET | `ImagePipeline.kt` MaxEdge | `ImagePipelineTest`; size chips on emulator |
| R2.2 | MET | `RadioScreen.kt` ImageDraft | Emulator, 128 to 1024 px |
| R2.3 | COULD NOT CHECK | Only the size list changed in the protocol code; the old version accepts 512 KB and displays 1024 px | Code review only; no older app was run |
| R2.4 | MET | `Presenters.tooLarge`, `fitsOnAir`, `ScheduledSender.deliver` | `TransceiverViewModelTest`, `ScheduledSenderTest` |
| R2.5 | MET | `SettingsRepository.kt` enumOr | `SettingsTest` |
| R3.1 | MET | `TransceiverApp.kt` Box | `TransceiverAppTest`, emulator |
| R3.2 | MET | `TransceiverApp.kt` Box | `aFocusedSettingsFieldIsAboveTheKeyboard`; other fields on emulator |
| R3.3 | MET | `ScheduleDialog.kt` | Emulator only, API 36 and 35 |
| R3.4 | MET | `TransceiverApp.kt` | `TransceiverAppTest`, emulator |
| R3.5 | COULD NOT CHECK | `TransceiverApp.kt`, `ScheduleDialog.kt` | API 36 and 35 passed. Not run: API 26, and gesture navigation with Larger text |
| R3.6 | MET | `ChatScreen.kt` NameRow, TextComposer | `ScreensRedesignTest` |
| R4.1 | MET | `CallsignSuggestions` in Chat, Radio, `ScheduleDialog.kt` | `ScreensRedesignTest`, `SharedUiTest`, `TransceiverAppTest` |
| R4.2 | MET | `Chat.suggestions` | `ChatTest` |
| R4.3 | MET | `rememberHeard`, `knownStations`, `SettingsRepository.kt` | `TransceiverViewModelTest`, `SettingsTest` |
| R4.4 | MET | `Chat.knownStations`, `ChatScreen.kt` NewChat | `ChatTest`, `ScreensRedesignTest` |
| R4.5 | MET | `CallsignSuggestions` | `SharedUiTest` |
| R5.1, R5.2, R5.4 | MET | `MapScreen.kt` | `MapScreenTest`; the rule that a marker tap keeps following was checked by code review only |
| R5.3 | MET | `MapScreen.kt` StationLayers | `theFollowedTrailIsShownWithTrailsOffAndStandsOut` |
| R5.5 | MET | `TransceiverApp.kt` | `followingSurvivesATabSwitch` |
| R5.6 | MET | `MapScreen.kt` StationDetails | `MapScreenTest` |
| R6.1 | MET | `Armenian.kt`, `Russian.kt` | `I18nTest`; wording not reviewed by a native speaker |
| R6.2 | MET | test sources | This retest |
| R6.3 | MET | `README.md`, `docs/PROTOCOL.md` | Read against the code |
| S1 | MET | `receiptColor` | `deliveryColoursCanBeReadOnTheBubble` |
| S2 | MET | `ChatScreen.kt` message list | `ScreensRedesignTest` |
| S3 | MET | `TransceiverApp.kt` SnackbarHost | `TransceiverAppTest` |
| S4 | MET | `fitsOnAir` | `aFileOverTheEnvelopeIsRefusedAndKeptWhenEncrypted` |
| S5 | MET | `ImageDraftUi.large`, `LargeWarning` | `aLargePictureDraftWarns` |
| S6 | MET | `SettingsScreen.kt`, `PROTOCOL.md` | `PacketizerTest` |
| S7 | MET | `MapScreen.kt` StationDetails | `oldFixSaysThatTheOtherPhoneSends` |
| S8 | MET | `RadioScreen.kt` | `radioSuggestsCallsignsAndClearsTheRecipient` |

### What closes the gaps

- R3.5: run the keyboard checks on API 26, and with gesture navigation plus Larger text. Or the user accepts them as checks before release.
- R2.3: send a 1024 px picture to a phone with the older app. Or the user accepts the code review.

### Commit contents

- Leave out `core/voice/.cxx/`: generated build files, not ignored by git, so add files by name.
- No secrets, debug code, placeholders or line-ending changes. The test passphrase is a dummy that was already in the repository.
- This report names a local screenshot folder with the Windows user name. Remove that path if the repository is public.
