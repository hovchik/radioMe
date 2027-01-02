package com.radiome.feature.transceiver

import com.radiome.core.dsp.modem.ModemProfile
import com.radiome.core.protocol.image.MaxEdge
import com.radiome.core.protocol.image.ProgressiveImage
import com.radiome.core.protocol.link.LinkEvent
import com.radiome.core.protocol.link.LinkTest
import com.radiome.core.protocol.link.LinkTestReport
import com.radiome.core.protocol.link.ProbeResult
import com.radiome.core.protocol.payload.CompressionMode
import com.radiome.core.protocol.payload.ContentType
import com.radiome.core.protocol.payload.Payload
import com.radiome.feature.transceiver.settings.SettingsRepository
import com.radiome.feature.transceiver.settings.restoredDefaults
import com.radiome.feature.transceiver.link.PositionBeacon
import com.radiome.feature.transceiver.link.InMemoryScheduleStore
import com.radiome.feature.transceiver.link.Repeat
import com.radiome.feature.transceiver.link.ScheduledSender
import com.radiome.core.protocol.payload.Position
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TransceiverViewModelTest {
    private val client = FakeClient()
    private val codec = FakeCodec()
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private lateinit var vm: TransceiverViewModel
    private val keys = FakeKeys()
    private val location = FakeLocation()
    private lateinit var beacon: PositionBeacon
    private val voice = FakeVoice()
    private val history = FakeHistory()
    private lateinit var scheduler: ScheduledSender

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settings = SettingsRepository(MemoryPreferences(), scope)
        beacon = PositionBeacon(client, settings, keys, location, scope)
        scheduler = ScheduledSender(client, settings, keys, beacon, InMemoryScheduleStore(), scope)
        vm = TransceiverViewModel(client, history, settings, codec, FakePositions(), keys, beacon, voice, scheduler)
            .apply { workDispatcher = Dispatchers.Unconfined }
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun sendingTextNeedsTheRadioOnAndUsesTheChosenProfile() = runBlocking {
        vm.onDraftChange("hello over the air")
        assertTrue(vm.compose.value.textEstimate!!.airtimeMs > 0)

        vm.sendText()
        assertEquals("Turn the radio on first.", withTimeout(2_000) { vm.messages.first() })
        assertEquals("hello over the air", vm.compose.value.draft)

        vm.startListening()
        vm.onProfileChange(ModemProfile.ROBUST)
        vm.sendText()
        waitUntil { client.sent.size == 1 }
        val (payload, options) = client.sent.single()
        assertEquals("hello over the air", payload.asText())
        assertEquals(ModemProfile.ROBUST, options.profile)
        waitUntil { vm.compose.value.draft.isEmpty() }
        assertNull(vm.compose.value.textEstimate)
    }

    @Test
    fun openingAChatAddressesTheComposerAndResendGoesToTheSameStation() = runBlocking {
        vm.openChat("ek2b")
        assertEquals("EK2B", vm.compose.value.to)
        vm.openChat(null)
        assertEquals("", vm.compose.value.to)

        client.startListening()
        val failed = com.radiome.data.TransferRecord(
            7, 0x77, com.radiome.core.protocol.link.Direction.OUTGOING, com.radiome.data.TransferStatus.FAILED, ContentType.TEXT,
            "", "again", "again".toByteArray(), 1, 0, 0, 0.0, 0, "STANDARD", 0, 0, peer = "EK2B",
        )
        vm.resend(failed)
        waitUntil { client.sent.size == 1 }
        val (payload, options) = client.sent.single()
        assertEquals("again", payload.asText())
        assertEquals("EK2B", options.station?.destination)
    }

    @Test
    fun groupsAreJoinedWrittenToResentAndLeft() = runBlocking {
        client.startListening()
        vm.joinGroup("#TEAM1")
        waitUntil { client.lastGroups == setOf("#TEAM1") }
        vm.openChat("#TEAM1")
        assertEquals("#TEAM1", vm.compose.value.to)
        vm.sendQuickMessage("OK")
        waitUntil { client.sent.size == 1 }
        assertEquals("#TEAM1", client.sent[0].second.station?.address)

        vm.resend(failed(7, "again", at = 0, peer = "#TEAM1"))
        waitUntil { client.sent.size == 2 }
        assertEquals("#TEAM1", client.sent[1].second.station?.address)

        waitUntil { vm.settings.value.groups == listOf("#TEAM1") }
        vm.leaveGroup("#TEAM1")
        waitUntil { client.lastGroups.isEmpty() && vm.settings.value.groups.isEmpty() }
    }

    @Test
    fun pickedImageIsPreparedResizedAndSentUncompressed() = runBlocking {
        client.startListening()
        vm.onImagePicked("content://media/picked/1")
        waitUntil { vm.compose.value.image?.bytes != null }
        val draft = vm.compose.value.image!!
        assertFalse(draft.busy)
        // Default preset: 240 px on the long edge, 640x480 scaled to 240x180.
        assertEquals(240, draft.width)
        assertEquals(180, draft.height)
        assertTrue(draft.airtimeMs > 0)

        vm.onImagePresetChange(draft.preset.copy(maxEdge = MaxEdge.PX_128))
        waitUntil { vm.compose.value.image?.width == 128 }
        assertTrue(vm.compose.value.image!!.sizeBytes < draft.sizeBytes)
        waitUntil { settings.settings.value.imageMaxEdge == MaxEdge.PX_128 }

        vm.sendImage()
        waitUntil { client.sent.size == 1 }
        val (payload, options) = client.sent.single()
        // Preview first is on by default: a tiny level, then the picture.
        assertEquals(ContentType.IMAGE_PROGRESSIVE, payload.type)
        assertEquals(2, ProgressiveImage.unpack(payload.bytes)!!.size)
        assertEquals(CompressionMode.NEVER, options.compression)
        waitUntil { vm.compose.value.image == null }
    }

    @Test
    fun presetChangedWhileTheImageIsStillLoadingIsApplied() {
        val gate = CompletableDeferred<Unit>()
        codec.gate = gate
        vm.onImagePicked("content://media/picked/2")
        assertTrue(vm.compose.value.image!!.busy)

        // The decode is still running: changing the preset must not cancel it.
        vm.onImagePresetChange(vm.compose.value.image!!.preset.copy(maxEdge = MaxEdge.PX_128))
        gate.complete(Unit)

        waitUntil { vm.compose.value.image?.bytes != null }
        val draft = vm.compose.value.image!!
        assertFalse(draft.busy)
        assertEquals(128, draft.width)
    }

    @Test
    fun testToneAndMutedOutputWarnings() = runBlocking {
        vm.testTone()
        assertEquals("Turn the radio on first.", withTimeout(2_000) { vm.messages.first() })

        client.startListening()
        client.muted = true
        vm.testTone()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("muted"))
        waitUntil { client.testTones == 1 }

        vm.onDraftChange("hi")
        vm.sendText()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("muted"))
        waitUntil { client.sent.size == 1 }
    }

    @Test
    fun oversizedTextIsRefusedAndKept() = runBlocking {
        client.startListening()
        vm.onDraftChange("x".repeat(Payload.MAX_BYTES + 1))
        vm.sendText()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.startsWith("Too large"))
        assertTrue(client.sent.isEmpty())
        assertTrue(vm.compose.value.draft.isNotEmpty())
    }

    @Test
    fun radioErrorsAreReported() = runBlocking {
        client.errors.emit("no microphone")
        assertEquals("no microphone", withTimeout(2_000) { vm.messages.first() })
    }

    @Test
    fun newDefaultProfileAppliesToTheComposer() {
        vm.updateSettings { it.copy(defaultProfile = ModemProfile.FAST) }
        waitUntil { vm.compose.value.profile == ModemProfile.FAST }
    }

    @Test
    fun linkSettingsChangedWhileOnAskForARestart() {
        vm.updateSettings { it.copy(outputGainPercent = 50) }
        waitUntil { client.live?.second == 0.5f }
        assertFalse(vm.restartPending.value)

        client.startListening()
        vm.updateSettings { it.copy(leadInMs = 1000) }
        waitUntil { vm.restartPending.value }
        vm.restartLink()
        assertEquals(1, client.restarts)
        assertFalse(vm.restartPending.value)
    }

    @Test
    fun callsignAddresseeAndQuickMessagesGoIntoTheTransfer() = runBlocking {
        client.startListening()
        vm.updateSettings { it.copy(callsign = "ek1a") }
        waitUntil { client.lastCallsign == "EK1A" }
        // The settings state follows the store a moment later; sends read it.
        waitUntil { vm.settings.value.callsign == "EK1A" }
        vm.onToChange("ek2b")
        vm.sendQuickMessage("Need help")
        waitUntil { client.sent.size == 1 }
        val (payload, options) = client.sent.single()
        assertEquals("Need help", payload.asText())
        assertEquals("EK1A", options.station!!.source)
        assertEquals("EK2B", options.station!!.destination)

        vm.onToChange("")
        vm.sendQuickMessage("OK")
        waitUntil { client.sent.size == 2 }
        assertNull(client.sent[1].second.station!!.destination)
    }

    @Test
    fun heardStationsAreListedNewestFirst() {
        client.events.tryEmit(LinkEvent.StationHeard(1, "EK1A", 10.0))
        client.events.tryEmit(LinkEvent.StationHeard(2, "EK2B", 8.0))
        client.events.tryEmit(LinkEvent.StationHeard(3, "EK1A", 12.0))
        waitUntil { vm.heardStations.value.size == 2 && vm.heardStations.value.first().callsign == "EK1A" }
        assertEquals(12.0, vm.heardStations.value.first().snrDb, 0.0)
    }

    @Test
    fun linkTestShowsTheReportAndAppliesTheSuggestion() = runBlocking {
        vm.startLinkTest()
        assertEquals("Turn the radio on first.", withTimeout(2_000) { vm.messages.first() })
        client.startListening()
        vm.startLinkTest()
        waitUntil { vm.linkTest.value.running }
        val report = LinkTestReport(
            listOf(
                ProbeResult(ModemProfile.FAST, 6, 3, 3, 20, 4.0),
                ProbeResult(ModemProfile.STANDARD, 4, 4, 1, 2, 5.0),
                ProbeResult(ModemProfile.ROBUST, 2, 2, 0, 0, 5.0),
            ),
        )
        client.events.tryEmit(LinkEvent.LinkTestReported(0x4321, report, "EK2B", measuredHere = false))
        waitUntil { vm.linkTest.value.report != null }
        val ui = vm.linkTest.value
        assertFalse(ui.running)
        assertEquals("EK2B", ui.peer)
        assertEquals(ModemProfile.STANDARD, ui.recommendation!!.profile)

        vm.applyLinkTestRecommendation()
        waitUntil { settings.settings.value.defaultProfile == ModemProfile.STANDARD && settings.settings.value.parityPercent == 20 }
        assertEquals(ModemProfile.STANDARD, vm.compose.value.profile)
        vm.dismissLinkTest()
        assertFalse(vm.linkTest.value.visible)

        vm.startLinkTest()
        waitUntil { vm.linkTest.value.running }
        client.events.tryEmit(LinkEvent.LinkTestFailed(0x4321, "no report"))
        waitUntil { vm.linkTest.value.error != null }
        assertEquals(2, client.linkTests)
        assertTrue(LinkTest.order.isNotEmpty())
    }

    @Test
    fun positionsAreSentOnlyEncryptedAndOnlyWithAKey() = runBlocking {
        client.startListening()
        vm.sendPositionNow()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.startsWith("Set a group key"))
        assertTrue(client.sent.isEmpty())

        vm.setGroupPassphrase("short")
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("at least"))
        vm.setGroupPassphrase("our group passphrase")
        assertTrue(withTimeout(5_000) { vm.messages.first() }.contains("Fingerprint"))
        assertEquals(keys.key.value, client.lastGroupKey)

        location.permitted = false
        vm.sendPositionNow()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("location access"))
        location.permitted = true
        vm.sendPositionNow()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.startsWith("Encrypted position sent"))
        val (payload, options) = client.sent.single()
        assertEquals(ContentType.POSITION, payload.type)
        assertTrue(options.encrypt)
        assertEquals(64, options.chunkPayloadSize)
        assertEquals(40.1776, Position.decode(payload.bytes)!!.latitude, 1e-7)

        vm.clearGroupKey()
        withTimeout(2_000) { vm.messages.first() }
        assertNull(client.lastGroupKey)
    }

    @Test
    fun encryptMessagesNeedsAKey() = runBlocking {
        client.startListening()
        vm.updateSettings { it.copy(encryptMessages = true) }
        waitUntil { settings.settings.value.encryptMessages }
        vm.onDraftChange("secret plan")
        vm.sendText()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("no group key"))
        assertTrue(client.sent.isEmpty())
        keys.setPassphrase("our group passphrase")
        vm.sendText()
        waitUntil { client.sent.size == 1 }
        assertTrue(client.sent.single().second.encrypt)
    }

    @Test
    fun queuedMessagesGoOutOneAfterAnother() = runBlocking {
        vm.onDraftChange("first")
        vm.queueText()
        vm.onDraftChange("second")
        vm.queueText()
        assertEquals(2, vm.queue.value.size)
        assertTrue(client.sent.isEmpty())

        vm.startListening()
        waitUntil { client.sent.size == 1 }
        assertEquals("first", client.sent[0].first.asText())
        Thread.sleep(200)
        assertEquals(1, client.sent.size)

        client.events.tryEmit(LinkEvent.Delivered(client.nextSid - 1, by = "N0CALL"))
        waitUntil { client.sent.size == 2 }
        assertEquals("second", client.sent[1].first.asText())
        waitUntil { vm.queue.value.isEmpty() }
    }

    @Test
    fun autoSpeedStepsDownAfterAFailedTransfer() = runBlocking {
        vm.startListening()
        vm.onProfileChange(ModemProfile.STANDARD)
        vm.onAutoSpeed(true)
        val start = vm.compose.value.profile
        vm.onDraftChange("will not make it")
        vm.sendText()
        waitUntil { client.sent.size == 1 }
        client.events.tryEmit(LinkEvent.Failed(client.nextSid - 1, "no answer"))
        waitUntil { vm.compose.value.profile != start }
        assertEquals(ModemProfile.ROBUST, vm.compose.value.profile)
        assertTrue(vm.compose.value.auto)
    }

    @Test
    fun queuedEncryptedMessageIsDroppedWhenTheKeyIsGone() = runBlocking {
        settings.update { it.copy(encryptMessages = true) }
        waitUntil { vm.settings.value.encryptMessages }
        keys.setPassphrase("correct horse battery")
        vm.onDraftChange("sealed")
        vm.queueText()
        vm.onDraftChange("plain")
        assertEquals(1, vm.queue.value.size)
        settings.update { it.copy(encryptMessages = false) }
        waitUntil { !vm.settings.value.encryptMessages }
        vm.queueText()
        assertTrue(vm.queue.value[0].options.encrypt)
        assertFalse(vm.queue.value[1].options.encrypt)
        keys.clear()

        vm.startListening()
        waitUntil { client.sent.size == 1 }
        assertEquals("plain", client.sent.single().first.asText())
        assertTrue(vm.queue.value.isEmpty())
    }

    @Test
    fun queueMovesOnWhenTheRadioStopsMidTransfer() = runBlocking {
        vm.onDraftChange("first")
        vm.queueText()
        vm.onDraftChange("second")
        vm.queueText()
        vm.startListening()
        waitUntil { client.sent.size == 1 }
        Thread.sleep(200) // the queue is now waiting for that transfer to finish

        vm.stopListening()
        vm.startListening()
        waitUntil { client.sent.size == 2 }
        assertEquals("second", client.sent[1].first.asText())
    }

    @Test
    fun pickedFileIsSentAsBinaryWithItsName() = runBlocking {
        vm.attachFile("Expedition to Aragats summit day two.gpx", ByteArray(2_000) { (it % 7).toByte() })
        val draft = vm.compose.value.file!!
        assertTrue(draft.name.endsWith(".gpx"))
        assertTrue(draft.estimate.airtimeMs > 0)

        vm.attachFile("huge.bin", ByteArray(com.radiome.core.protocol.payload.Files.MAX_BYTES + 1))
        assertTrue(withTimeout(2_000) { vm.messages.first() }.contains("KB can be sent"))
        assertEquals(draft, vm.compose.value.file)

        vm.startListening()
        vm.sendFile()
        waitUntil { client.sent.size == 1 }
        val (payload, _) = client.sent.single()
        assertEquals(ContentType.BINARY, payload.type)
        assertEquals(draft.name, payload.name)
        assertEquals(2_000, payload.bytes.size)
        waitUntil { vm.compose.value.file == null }
    }

    @Test
    fun onlyConfirmationsOfOurOwnMessagesBuzz() = runBlocking {
        settings.update { it.copy(haptics = true) }
        waitUntil { vm.settings.value.haptics }
        val buzzes = java.util.concurrent.atomic.AtomicInteger()
        val job = scope.launch { vm.buzz.collect { buzzes.incrementAndGet() } }
        vm.startListening()

        // A beacon's confirmation: its session did not go through the view model.
        client.events.tryEmit(LinkEvent.Delivered(0x7777, by = "EK1A"))
        Thread.sleep(200)
        assertEquals(0, buzzes.get())

        vm.onDraftChange("hello")
        vm.sendText()
        waitUntil { client.sent.size == 1 }
        client.events.tryEmit(LinkEvent.Delivered(client.nextSid - 1, by = "EK1A"))
        waitUntil { buzzes.get() == 1 }
        job.cancel()
    }

    @Test
    fun recordedVoiceNoteIsSentUncompressedAndCanBePlayedBack() = runBlocking {
        vm.startVoiceRecording()
        assertTrue(vm.compose.value.recording.active)
        vm.stopVoiceRecording()
        waitUntil { vm.compose.value.voice != null }
        assertFalse(vm.compose.value.recording.active)
        val draft = vm.compose.value.voice!!
        assertEquals(10_000L, draft.durationMs) // 250 frames of 40 ms
        assertEquals(com.radiome.core.protocol.payload.VoiceNote.HEADER + 875, draft.estimate.bytes)

        vm.playVoiceDraft()
        waitUntil { voice.played.size == 1 }

        vm.startListening()
        vm.sendVoice()
        waitUntil { client.sent.size == 1 }
        val (payload, options) = client.sent.single()
        assertEquals(ContentType.VOICE, payload.type)
        assertEquals(CompressionMode.NEVER, options.compression)
        assertEquals(250, com.radiome.core.protocol.payload.VoiceNote.decode(payload.bytes)!!.frames.size)
        waitUntil { vm.compose.value.voice == null }

        vm.playVoice(payload.bytes)
        waitUntil { voice.played.size == 2 }
    }

    @Test
    fun tooShortVoiceNoteIsDropped() = runBlocking {
        voice.frames = 0
        vm.startVoiceRecording()
        vm.stopVoiceRecording()
        assertTrue(withTimeout(2_000) { vm.messages.first() }.startsWith("Too short"))
        assertNull(vm.compose.value.voice)
        assertFalse(vm.compose.value.recording.active)
    }

    private suspend fun nextNotice() = withTimeout(5_000) { vm.messages.first() }

    private suspend fun encryptOn() {
        keys.setPassphrase("correct horse battery")
        settings.update { it.copy(encryptMessages = true) }
        waitUntil { vm.settings.value.encryptMessages }
    }

    private fun pickImage(size: Int) {
        codec.outputSize = size
        vm.onImagePicked("content://media/picked/big")
        waitUntil { vm.compose.value.image?.sizeBytes == size }
    }

    @Test
    fun anImageOverTheEnvelopeIsRefusedAndKeptWhenEncrypted() = runBlocking {
        encryptOn()
        client.startListening()
        pickImage(65_536)
        assertTrue(vm.compose.value.image!!.large)
        for (attempt in listOf({ vm.sendImage() }, { vm.queueImage() }, { vm.scheduleDraft(0, Repeat.ONCE); Unit })) {
            attempt()
            assertTrue(nextNotice().startsWith("Too large"))
            assertTrue(vm.compose.value.image != null)
        }
        assertTrue(client.sent.isEmpty() && vm.queue.value.isEmpty() && vm.scheduled.value.isEmpty())

        pickImage(65_535)
        vm.sendImage()
        waitUntil { client.sent.size == 1 }
        assertTrue(client.sent.single().second.encrypt)
    }

    @Test
    fun aFileOverTheEnvelopeIsRefusedAndKeptWhenEncrypted() = runBlocking {
        encryptOn()
        client.startListening()
        vm.attachFile("big.bin", ByteArray(65_536))
        for (attempt in listOf({ vm.sendFile() }, { vm.queueFile() }, { vm.scheduleDraft(0, Repeat.ONCE); Unit })) {
            attempt()
            assertTrue(nextNotice().startsWith("Too large"))
            assertTrue(vm.compose.value.file != null)
        }
        assertTrue(client.sent.isEmpty() && vm.queue.value.isEmpty() && vm.scheduled.value.isEmpty())

        vm.attachFile("fits.bin", ByteArray(65_535))
        vm.sendFile()
        waitUntil { client.sent.size == 1 }
    }

    @Test
    fun thePlainLimitIsThePayloadLimit() = runBlocking {
        client.startListening()
        pickImage(65_536)
        vm.sendImage()
        waitUntil { client.sent.size == 1 }

        pickImage(Payload.MAX_BYTES + 1)
        vm.sendImage()
        assertTrue(nextNotice().startsWith("Too large"))
        assertEquals(1, client.sent.size)
    }

    @Test
    fun anOversizeRecordIsNotSentAgain() = runBlocking {
        encryptOn()
        client.startListening()
        val big = failed(1, "x".repeat(65_536), at = 100)
        vm.resend(big)
        assertTrue(nextNotice().startsWith("Too large"))

        history.items.value = listOf(big)
        val notices = mutableListOf<String>()
        val collector = scope.launch { vm.messages.collect { notices += it } }
        vm.resendAllFailed()
        waitUntil { notices.isNotEmpty() }
        Thread.sleep(100)
        collector.cancel()
        assertTrue(notices.single().startsWith("Too large"))
        assertTrue(client.sent.isEmpty() && vm.queue.value.isEmpty() && vm.resent.value.isEmpty())
    }

    private fun hear(callsign: String) {
        client.events.tryEmit(LinkEvent.StationHeard(1, callsign, 10.0))
        waitUntil { settings.settings.value.heardCallsigns.firstOrNull() == callsign }
    }

    @Test
    fun aHeardStationIsStillKnownAfterARestart() = runBlocking {
        hear("EK2B")
        val again = TransceiverViewModel(client, history, settings, codec, FakePositions(), keys, beacon, voice, scheduler)
        assertTrue(withTimeout(5_000) { again.knownStations.first { it.isNotEmpty() } }.contains("EK2B"))
    }

    @Test
    fun theStationHeardLongestAgoIsForgottenFirst() = runBlocking {
        settings.update { it.copy(heardCallsigns = List(12) { n -> "S$n" }) }
        waitUntil { vm.settings.value.heardCallsigns.size == 12 }
        client.events.tryEmit(LinkEvent.StationHeard(1, "S11", 10.0)) // already stored, heard in this session
        hear("NEW")
        assertEquals(listOf("NEW", "S11") + List(10) { "S$it" }, settings.settings.value.heardCallsigns)
    }

    private fun failed(id: Long, text: String, at: Long, peer: String? = null) = com.radiome.data.TransferRecord(
        id, 0x100 + id.toInt(), com.radiome.core.protocol.link.Direction.OUTGOING, com.radiome.data.TransferStatus.FAILED,
        ContentType.TEXT, "", text, text.toByteArray(), 1, 0, 0, 0.0, 0, "STANDARD", at, at, peer = peer,
    )

    @Test
    fun resendAllFailedQueuesThemOldestFirstAndOnlyOnce() = runBlocking {
        history.items.value = listOf(failed(2, "second", at = 200, peer = "EK2B"), failed(1, "first", at = 100))
        vm.resendAllFailed()
        waitUntil { vm.queue.value.size == 2 }
        assertEquals(listOf("first", "second"), vm.queue.value.map { it.label })
        assertEquals(setOf(1L, 2L), vm.resent.value)

        vm.resendAllFailed() // nothing new to send
        assertEquals("No failed messages to send again.", withTimeout(2_000) { vm.messages.first { it.startsWith("No failed") } })
        assertEquals(2, vm.queue.value.size)

        vm.startListening()
        waitUntil { client.sent.size == 1 }
        assertEquals("first", client.sent[0].first.asText())
        client.events.tryEmit(LinkEvent.Delivered(client.nextSid - 1, by = "EK2B"))
        waitUntil { client.sent.size == 2 }
        assertEquals("second", client.sent[1].first.asText())
        assertEquals("EK2B", client.sent[1].second.station?.destination)
    }

    @Test
    fun savingReadsTheStoredHistoryEvenBeforeTheScreenHasIt() = runBlocking {
        history.items.value = listOf(failed(1, "first", at = 10))
        assertTrue(vm.historyItems.value.isEmpty()) // as after a restart behind the file dialog
        assertEquals("first", vm.bytesToSave(1)!!.decodeToString())
        assertTrue(vm.bytesToSave(TransceiverViewModel.SAVE_LOG)!!.decodeToString().contains("first"))
        assertNull(vm.bytesToSave(2))
    }

    @Test
    fun deleteFailedRemovesOnlyFailedRecords() = runBlocking {
        val ok = failed(3, "fine", at = 300).copy(status = com.radiome.data.TransferStatus.DELIVERED)
        history.items.value = listOf(failed(1, "a", at = 100), ok)
        vm.deleteFailed()
        waitUntil { history.items.value.size == 1 }
        assertEquals(3L, history.items.value.single().id)
    }

    @Test
    fun scheduledDraftGoesOutWhenDue() = runBlocking {
        vm.startListening()
        vm.onToChange("ek2b")
        vm.onDraftChange("later")
        vm.scheduleDraft(System.currentTimeMillis() + 300, Repeat.ONCE)
        assertEquals("", vm.compose.value.draft)
        assertEquals(1, vm.scheduled.value.size)
        assertTrue(client.sent.isEmpty())
        waitUntil { client.sent.size == 1 }
        assertEquals("later", client.sent.single().first.asText())
        assertEquals("EK2B", client.sent.single().second.station?.destination)
        waitUntil { vm.scheduled.value.isEmpty() }
    }

    /** R4.3: "Restore default settings" removes remembered callsigns, also after the next station is heard. */
    @Test
    fun restoringDefaultsForgetsHeardCallsigns() = runBlocking {
        hear("EK2B")
        vm.updateSettings { it.restoredDefaults() }
        waitUntil { vm.settings.value.heardCallsigns.isEmpty() }
        hear("NEW")
        assertEquals(listOf("NEW"), settings.settings.value.heardCallsigns)
        assertEquals(listOf("NEW"), withTimeout(5_000) { vm.knownStations.first { "NEW" in it } })
    }

    /** R4.3: the newest 12 are kept, so a station heard again counts as new, across restarts too. */
    @Test
    fun aStationHeardAgainCountsAsNewestAfterARestart() = runBlocking {
        settings.update { it.copy(heardCallsigns = List(12) { n -> "S$n" }) }
        waitUntil { vm.settings.value.heardCallsigns.size == 12 }
        client.events.tryEmit(LinkEvent.StationHeard(1, "S11", 10.0)) // the oldest one is heard again
        Thread.sleep(300)
        // The app restarts: a new view model on the same settings, which has heard nothing yet.
        val again = TransceiverViewModel(FakeClient().also { restarted = it }, history, settings, codec, FakePositions(), keys, beacon, voice, scheduler)
        restarted.events.tryEmit(LinkEvent.StationHeard(2, "NEW", 10.0))
        waitUntil { "NEW" in again.settings.value.heardCallsigns }
        assertTrue("S11 was heard after S0..S10: ${again.settings.value.heardCallsigns}", "S11" in again.settings.value.heardCallsigns)
    }

    private lateinit var restarted: FakeClient

    /** R4.3: deleting history and positions does not remove a heard callsign. */
    @Test
    fun deletingHistoryAndPositionsKeepsHeardCallsigns() = runBlocking {
        hear("EK2B")
        history.items.value = emptyList()
        val positions = FakePositions()
        val again = TransceiverViewModel(client, history, settings, codec, positions, keys, beacon, voice, scheduler)
        again.clearPositions()
        assertEquals(listOf("EK2B"), withTimeout(5_000) { again.knownStations.first { it.isNotEmpty() } })
    }
}
