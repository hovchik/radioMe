package com.radiome.feature.transceiver

import com.radiome.core.dsp.modem.ModemProfile
import com.radiome.core.protocol.image.MaxEdge
import com.radiome.core.protocol.payload.CompressionMode
import com.radiome.core.protocol.link.Direction
import com.radiome.core.protocol.payload.ContentType
import com.radiome.core.protocol.payload.Payload
import com.radiome.data.TransferRecord
import com.radiome.data.TransferStatus
import com.radiome.feature.transceiver.settings.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settings = SettingsRepository(MemoryPreferences(), scope)
        vm = TransceiverViewModel(client, FakeHistory(), settings, codec).apply { workDispatcher = Dispatchers.Unconfined }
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
        assertEquals(ContentType.IMAGE_WEBP, payload.type)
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
    fun failedTransferCanBeSentAgain() = runBlocking {
        val failed = TransferRecord(
            id = 1, sessionId = 9, direction = Direction.OUTGOING, status = TransferStatus.FAILED, contentType = ContentType.TEXT,
            name = "", text = "again", payload = "again".toByteArray(), totalChunks = 1, receivedChunks = 0, fecCorrectedBytes = 0,
            lossPercent = 0.0, repairRounds = 0, profile = "FAST", createdAt = 0, updatedAt = 0,
        )
        assertTrue(Presenters.canResend(failed))
        assertFalse(Presenters.canResend(failed.copy(status = TransferStatus.DELIVERED)))
        assertFalse(Presenters.canResend(failed.copy(direction = Direction.INCOMING)))

        vm.resend(failed)
        assertEquals("Turn the radio on first.", withTimeout(2_000) { vm.messages.first() })
        client.startListening()
        vm.onProfileChange(ModemProfile.ROBUST)
        vm.resend(failed)
        waitUntil { client.sent.size == 1 }
        assertEquals("again", client.sent.single().first.asText())
        assertEquals(ModemProfile.ROBUST, client.sent.single().second.profile)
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
    fun savingAnImageAndRadioErrorsAreReported() = runBlocking {
        vm.saveImage("content://ok", byteArrayOf(1))
        assertEquals("Image saved.", withTimeout(2_000) { vm.messages.first() })
        assertEquals(1, codec.saved.size)
        vm.saveImage("content://full", byteArrayOf(1))
        assertEquals("Could not save the image.", withTimeout(2_000) { vm.messages.first() })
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
}
