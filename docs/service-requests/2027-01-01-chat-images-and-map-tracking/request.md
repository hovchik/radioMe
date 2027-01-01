# Chat images, keyboard, callsign suggestions and map tracking

**Current step: Step 9 done. No open code defects. Android 8 (API 26), gesture navigation with "Larger text", and an older app version are not tested yet; see report.md**

Analysed on branch `main` at `71e8ceb`. No code was changed.

Path shorthand: `T/` = `feature/transceiver/src/main/kotlin/com/radiome/feature/transceiver/`,
`P/` = `core/protocol/src/main/kotlin/com/radiome/core/protocol/`.

## Request

The user's words:

> Should be able to see the image in app.
> Should be able to send bigger images
> Fix keyboard and typing place alignment in all places
> If we have saved callsign, in the textboxes should be a suggestion to use one of the saved.
> Need to add the ability to track the selected callsign user movement in the map.

Material supplied, three phone screenshots:

1. Chat list with the keyboard open. The "New chat with" and "Group name" fields have different widths, and the buttons
   beside them sit slightly higher than the field outlines.
2. Conversation with the keyboard open. There is an empty band between the message bar and the keyboard, and the newest
   message is cut off.
3. Conversation with the keyboard closed. The picture is a tiny thumbnail, and the green "Delivered" line is almost
   unreadable on the blue bubble.

## Decisions (user, 2027-01-01)

- Q1: add 480, 640 and 1024 px. The default stays 240 px. Slow pictures show a warning (S5).
- Q2: suggest every station heard, written to or seen on the map. No contact list.
- Q3: follow the positions that arrive. No position requests by radio.
- In scope: S1 to S8 (S5 and S8 come with Q1 and R4). Each is a requirement with the same number.
- Out of scope: S9, S10, S11.

## Requirements

### R1. Open a picture in the app

- R1.1 Tapping a picture in a chat bubble or on a History card opens it full screen inside the app, sent and received alike.
- R1.2 The viewer shows the whole picture fitted to the screen. It can be zoomed with two fingers and moved when zoomed.
- R1.3 Back and a visible close button return to the same place in the chat or history.
- R1.4 A progressive picture opens at its sharpest level. Undecodable bytes show the existing "could not be decoded" text
  and do not crash.
- R1.5 In a chat bubble the picture is scaled up to the space available (today's 260 dp limit), keeping its proportions.
- R1.6 Long-press on a bubble still opens the Save / Delete menu.

### R2. Send bigger pictures

- R2.1 The Size choice offers sizes above 320 px (the exact list is Q1). 128, 240 and 320 stay, and the default stays 240.
- R2.2 The composer shows exact size and air time before sending, as it does now, for every size.
- R2.3 A phone with the older app version receives and shows the larger picture. There is no wire format change.
- R2.4 A picture over the limit that applies (65,535 bytes encrypted, 512 KB otherwise) is refused with the existing
  "Too large to send" notice on Send, Queue and Schedule. It never crashes.
- R2.5 A stored size that an older version does not know falls back to its default (already the behaviour of the settings
  store; keep it).

### R3. Keyboard and typing position, everywhere

- R3.1 With the keyboard open, the chat message bar sits directly on the keyboard with no empty band.
- R3.2 On Radio, Chat, History and Settings, the focused field is fully visible above the keyboard, and the end of the
  screen can be scrolled above it.
- R3.3 In "Schedule a message", both fields and the Schedule / Cancel buttons can be reached with the keyboard open.
- R3.4 With the keyboard closed, the layout is as it is today.
- R3.5 R3.1 to R3.4 hold with gesture and 3-button navigation, with "Larger text" on, and on the oldest (API 26) and newest
  (API 36) supported Android.
- R3.6 In the chat list, both buttons are centred on the outline of their field and both fields have the same width. In the
  message bar, the attach and send icons are centred on a one-line field.

### R4. Suggest known callsigns

- R4.1 These fields offer known callsigns, and one tap fills the field: Chat "New chat with (callsign)", Radio
  "To (callsign)", and "To (callsign)" in "Schedule a message".
- R4.2 Typing narrows the suggestions to callsigns that contain the typed text. An exact match is not suggested again.
- R4.3 Suggestions are still there after an app restart. Of the stations that were only heard, the newest 12 are kept. Deleting history
  and positions does not remove them; 12 newer stations or "Restore default settings" do.
- R4.4 The phone's own callsign is not suggested. Groups are suggested only in the two "To" fields, because those accept
  `#NAME`.
- R4.5 With nothing known, the fields look as they do today. Typing a new callsign still works.

### R5. Follow one callsign on the map

- R5.1 A selected station has a Follow action, and its on/off state is visible.
- R5.2 While following, each new fix from that station re-centres the map on it and keeps the user's zoom.
- R5.3 The followed station's trail is shown even when Trails is off for the others, and stands out from them.
- R5.4 Following ends when the user turns it off, drags the map, taps My location or Show all, clears positions,
  or picks or centres another station in the list. Tapping another station's marker on the map keeps following.
  Only one of "follow me" and "follow station" is active at a time.
- R5.5 Following survives switching to another tab and back.
- R5.6 The details panel shows how old the last fix is while following, so a marker that is not moving is not mistaken for
  live data.

### R6. Quality

- R6.1 New texts have Armenian and Russian translations.
- R6.2 Automated tests cover the size limit (encrypted and plain), the suggestion list and its filter, and the rules that
  start and stop following. Existing tests pass.
- R6.3 `docs/PROTOCOL.md` (image sizes) and `README.md` match the new behaviour.

### S1 to S8. Accepted suggestions

Accepted by the user on 2027-01-01 and binding like R1 to R6. The "What to change" column of the Suggestions table is the
requirement text. S4 extends R2.4 to files. S5 extends R2.2. S7 extends R5.6. S8 extends R4.1.

## Findings

### 1. Pictures today

- **Chat:** tapping does nothing. The bubble has an empty handler, `onClick = {}` (`T/ui/ChatScreen.kt:409`).
- **History:** the picture has no tap handler (`T/ui/HistoryScreen.kt:340-341`).
- **Full picture is stored:** the received payload is saved complete (`data/.../TransferRepository.kt:137`), the sent one too
  (`:88`). `displayImageBytes` picks the sharpest level (`T/ui/Components.kt:263-264`). A viewer needs no new data. The
  sender's copy is the reduced picture that went on air, not the original photo.
- **Why it is tiny in chat:** the bubble sets only maximum sizes (`T/ui/ChatScreen.kt:478`), so one picture pixel is drawn as
  one screen pixel. In screenshot 3 the picture is about 42 dp wide.

### 2. What limits picture size

Limits, in the order they are reached:

| # | Limit | Where | What happens there |
|---|-------|-------|--------------------|
| 1 | 320 px long edge, 40% quality | `P/image/ImagePipeline.kt:23`, `:39` | **Binds first.** No larger choice exists |
| 2 | 1024 px when loading the photo, and when displaying one | `T/image/AndroidImageCodec.kt:23`, `:101` | A larger choice would gain nothing, and receivers would shrink it |
| 3 | 65,535 bytes per progressive level | `P/image/ProgressiveImage.kt:22` | Handled: falls back to a plain picture (`ImagePipeline.kt:105`) |
| 4 | 65,535 bytes when encrypted (16-bit length) | `P/crypto/SecureEnvelope.kt:34`, `:49` | **Throws.** See below |
| 5 | 512 KB per payload | `P/payload/Payload.kt:40`, `P/session/SessionHeader.kt:61` | Receivers ignore anything larger |
| 6 | 65,534 chunks (16 bits), about 3 MB at 48 bytes | `P/session/Packetizer.kt:51` | Never reached |

- **Crash risk:** only text is checked against these limits (`T/TransceiverViewModel.kt:555`). `sendImage` (`:918`) is not.
  An oversize encrypted picture would throw `IllegalArgumentException`. `sendImage` catches nothing, and the queue
  (`:405`) and scheduler (`T/link/ScheduledSender.kt:286`) catch only `IllegalStateException`. Today's pictures are too small
  to trigger it. A file of exactly 64 KB with encryption on already can, because files allow 65,536 bytes
  (`P/payload/Files.kt:10`).
- **Old phones:** pictures up to 1024 px and within limits 4 and 5 use the same format, so the older version accepts them and
  shows them at full resolution.

Typical sizes, measured by encoding 20 landscape photos at 25% quality. These used desktop WebP, so a phone will differ
slightly:

| Long edge | Median | Largest of 20 | Largest at 40% |
|-----------|--------|---------------|----------------|
| 320 px | 1.9 KB | 5.3 KB | 6.6 KB |
| 480 px | 3.1 KB | 8.7 KB | 11.0 KB |
| 640 px | 3.9 KB | 12.3 KB | 15.7 KB |
| 1024 px | 7.5 KB | 22.1 KB | 27.6 KB |
| 1600 px | 15.6 KB | 42.4 KB | 59.1 KB |

Air time in minutes, encrypted, with callsign, default settings, without repairs or confirmation:

| Payload | Robust | Standard | Fast |
|---------|--------|----------|------|
| 2 KB | 3.7 | 1.5 | 0.7 |
| 4 KB | 7.2 | 3.0 | 1.5 |
| 8 KB | 14.0 | 5.9 | 2.8 |
| 16 KB | 27.8 | 11.6 | 5.6 |
| 32 KB | 55.3 | 23.1 | 11.2 |
| 64 KB | 110.4 | 46.2 | 22.4 |
| 512 KB | 882 (14.7 h) | 369 (6.1 h) | 179 (3.0 h) |

So a typical 640 px photo takes about 3 minutes at Standard, and a 1024 px one 5 to 6 minutes, up to 16 for a detailed photo.

### 3. Keyboard gap

- **Root cause:** the space for the bottom tab bar is added twice. `TransceiverApp` pads the content by the tab bar height
  (`T/ui/TransceiverApp.kt:287`) but never marks that space as used. The conversation then adds the full keyboard height on
  top (`T/ui/ChatScreen.kt:339`). Material3's Scaffold documentation asks for `consumeWindowInsets` next to the padding.
- The band in screenshot 2 measures about 95 dp, which matches an 80 dp tab bar plus the gesture area.
- **Opposite problem elsewhere:** the app draws edge to edge (`MainActivity.onCreate`), so the window does not shrink for the
  keyboard, and that is the only `imePadding` in the app. Other screens can be covered.
- One fix at `TransceiverApp.kt:287` covers every tab.

| Screen | Field | Effect today |
|--------|-------|--------------|
| Chat conversation | Message (`ChatScreen.kt:586`) | Gap |
| Chat list | New chat, Group name (`ChatScreen.kt:232`) | Visible, because they are at the top. The end of the list is hidden |
| Radio | To (`RadioScreen.kt:447`), Message (`RadioScreen.kt:489`) | Can be covered. Message is most at risk, as it is near the end |
| History | Search (`HistoryScreen.kt:158`) | Can be covered when lower on the screen. The end of the results is hidden |
| Settings | Callsign (`:257`), passphrase (`:519`), quick message (`:625`) in `SettingsScreen.kt` | Can be covered, depending on scroll position |
| "Schedule a message" dialog | To, Message (`ScheduleDialog.kt:87`, `:95`) | Separate window that Android adjusts itself. **Needs a check on a phone** |
| Map | none | Not affected |

- Notices at the bottom (for example "Turn the radio on first") are placed above the tab bar, so the keyboard hides them.

### 4. Callsigns

- **There is no "saved callsign" feature:** no contact list and no such setting.
- Callsigns are known from:
  - stations heard: memory only, newest 12, lost when the app closes (`T/TransceiverViewModel.kt:134`,
    `T/TransceiverModels.kt:317`);
  - message history: stored, field `peer` (`data/.../db/Entities.kt:40`);
  - map positions: stored (`data/.../db/PositionEntity.kt:16`);
  - groups: stored in settings (`T/settings/RadioSettings.kt:63`).
- The chat list already merges heard stations, history and groups (`T/Chat.kt:69`), so most of the suggestion list exists.
- **Fields that take another station's callsign:** `ChatScreen.kt:214`, `RadioScreen.kt:447`, `ScheduleDialog.kt:87`. Only
  Radio has suggestions, as chips, and only for stations heard since the app started (`RadioScreen.kt:455-460`).
- The Settings callsign field (`SettingsScreen.kt:257`) is the user's own, so it gets no suggestions.

### 5. Map

- **Already there:** selecting a station from its marker or the list, a details panel with Center and Message, and trails
  (6 hours, at most 200 points, one on/off switch for all stations; `T/map/MapGeo.kt:27-30`, `T/ui/MapScreen.kt:303`).
- **Missing:** the map moves to a station only once, on a tap (`MapScreen.kt:317-320`, `:329-333`). A new fix moves the marker
  but not the map. "Follow" exists only for the phone's own location. The selected station's trail looks like the others
  (`MapScreen.kt:896-907`). The selection is lost on a tab switch, because the screen is rebuilt and the value is kept
  inside it (`MapScreen.kt:142`).
- **Data received:** latitude, longitude, altitude, accuracy, speed, course and fix time. Positions are always encrypted, and
  both phones need the same group key.
- **How often:** the sender decides. Automatic sending is **off by default**. Choices are 5, 15, 30 or 60 minutes, only while
  the radio is on (`RadioSettings.kt:47`, `:127`; `T/link/PositionBeacon.kt:50-56`). Otherwise a position arrives only when
  the other person taps "Send my position" or has scheduled one. Movement will therefore look like jumps, not a smooth line.
- **Cost of one position:** 19.3 s at Robust (the default), 8.8 s at Standard, 4.9 s at Fast. Each receiver also answers with
  a 10.7 s confirmation. `docs/PROTOCOL.md:270` says "about 5 s" and the Settings help says "a few seconds"
  (`SettingsScreen.kt:456`). Both are wrong for the default speed.

## Suggestions

Size: XS = a few lines, S = under half a day, M = about a day.

| # | What to change | Why | Recommend | Size |
|---|----------------|-----|-----------|------|
| S1 | Use a readable colour for "Delivered" and "Not delivered" inside blue bubbles | Contrast on the screenshot's bubble is about 1.5:1 for green and 1.4:1 for red. 4.5:1 is the usual minimum | Yes | XS |
| S2 | Keep the newest message in view when the keyboard opens | Screenshot 2 shows it cut off. Removing the gap helps but does not solve it | Yes | XS |
| S3 | Show notices above the keyboard | "Turn the radio on first" is hidden exactly when the user presses Send while typing | Yes | XS |
| S4 | Apply the size check of R2.4 to files as well, in one shared place | Fixes the existing 64 KB encrypted file crash | Yes | XS |
| S5 | Show the "large for a radio link" warning on pictures over 8 KB, as files already do | Bigger sizes can hold the channel for many minutes | Yes | XS |
| S6 | Correct the position air time in Settings help and `PROTOCOL.md` | They say about 5 s. It is 19 s at the default speed, and users choose the interval from this text | Yes | XS |
| S7 | When following a station whose last fix is old, say that the other phone must turn on automatic sending | Otherwise following looks broken, since sending is off by default | Yes | XS |
| S8 | Replace Radio's "heard" chips with the shared suggestions of R4 | One behaviour in all fields, and less code than keeping both | Yes | XS |
| S9 | Add a 2-minute position interval | Smoother tracking. At Robust with several stations it would fill much of the channel. 1 minute would not fit two stations | No, decide after trying R5 | XS |
| S10 | An editable contact list with names | The only way to keep a callsign never heard or written to. Needs storage and a new screen | No, unless Q2 says so | M |
| S11 | Ask another phone for its position by radio | True on-demand tracking. Needs a protocol change, both phones updated, and a privacy decision | No, separate request | M+ |

## Risks and open questions

### Questions for the user

- **Q1. How big should pictures get?** Recommended: add **480, 640 and 1024 px**, and keep 240 as the default. 1024 is the
  largest size that older phones show in full. Above it, a detailed photo can take more than 20 minutes at Standard.
- **Q2. What is a "saved callsign"?** The app has no saved list. Recommended: suggest **every station already heard, written to
  or seen on the map**, with nothing to manage. The alternative is S10.
- **Q3. Does "track" mean following on the map with the positions that arrive?** Recommended: **yes** (R5). The other person
  turns on automatic sending, every 5 minutes at best. Getting positions on demand is S11.

### Risks

- **Radio time-out.** Many handheld radios stop transmitting after a few minutes. All parts of a picture go out back to back,
  and one full burst lasts 5 min at Robust, 2 min at Standard and 1 min at Fast. Anything over about 3 KB fills the first
  burst. Recommended: test a 640 and a 1024 px picture on the real radios before release, and treat pauses between bursts as
  separate work if the radio cuts off.
- **Channel blocked.** While a picture is going out, the phone cannot receive, and its own messages and positions wait. The
  air time display and S5 make this visible.
- **Receiving speed.** For each new chunk the receiver writes all earlier chunks to the database again
  (`P/link/LinkController.kt:369`, `data/.../store/RoomSessionStore.kt:64`), so the work grows with the square of the size.
  It should be acceptable for typical 1024 px pictures, but it has not been measured. Recommended: time a 28 KB receive on a
  slow phone, and fix this only if it stalls.

### Not verified

- Nothing was run on a phone or emulator. The gap's cause comes from the code, the library source and the screenshot
  measurement. Which fields are really covered, and how the dialog behaves, need a device check.
- `AirtimeEstimator` itself could not be run, because the Kotlin compiler was not available offline. Its formula was copied
  into a script and agrees with the table in `PROTOCOL.md` section 6, once the header frame that the table leaves out is
  added.
- Real transfer times with repairs, and the time-out of the user's radios.
