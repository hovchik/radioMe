package com.radiome.feature.transceiver

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.radiome.core.audio.RoutePreference
import com.radiome.core.dsp.modem.DemodTelemetry
import com.radiome.core.protocol.image.RasterImage
import com.radiome.core.protocol.link.LinkEvent
import com.radiome.core.protocol.link.LinkState
import com.radiome.core.protocol.link.TransferTelemetry
import com.radiome.core.protocol.payload.Payload
import com.radiome.core.protocol.session.TransferOptions
import com.radiome.data.TransferRecord
import com.radiome.feature.transceiver.image.ImageCodec
import com.radiome.feature.transceiver.link.OutputStatus
import com.radiome.feature.transceiver.link.RouteInfo
import com.radiome.feature.transceiver.link.TransceiverClient
import com.radiome.feature.transceiver.link.TransferHistory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In memory: DataStore's file storage cannot overwrite its file on Windows, so a second write fails there. */
class MemoryPreferences : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())
    private val lock = Mutex()
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        lock.withLock { transform(data.value).also { data.value = it.toPreferences() } }
}

class FakeClient : TransceiverClient {
    override val running = MutableStateFlow(false)
    override val linkState = MutableStateFlow(LinkState.LISTENING)
    override val rx = MutableStateFlow(DemodTelemetry())
    override val transfers = MutableStateFlow<Map<Int, TransferTelemetry>>(emptyMap())
    override val events = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 16)
    override val route: StateFlow<RouteInfo?> = MutableStateFlow(null)
    override val errors = MutableSharedFlow<String>(extraBufferCapacity = 4)

    val sent = mutableListOf<Pair<Payload, TransferOptions>>()
    var restarts = 0
    var live: Pair<RoutePreference, Float>? = null

    override fun startListening() { running.value = true }
    override fun stopListening() { running.value = false }
    override suspend fun send(payload: Payload, options: TransferOptions): Int? {
        if (!running.value) return null
        sent += payload to options
        return 0x1234
    }
    override suspend fun requestCorrections(sessionId: Int) = false
    override suspend fun cancel(sessionId: Int) = Unit
    override fun applyLive(route: RoutePreference, outputGain: Float) { live = route to outputGain }
    override fun restartLink() { restarts++ }
    var muted = false
    var testTones = 0
    override suspend fun sendTestTone(): Boolean {
        if (!running.value) return false
        testTones++
        return true
    }
    override fun outputStatus(): OutputStatus? =
        if (running.value) OutputStatus(if (muted) 0f else 0.7f, muted, "Speaker") else null
}

class FakeHistory : TransferHistory {
    val items = MutableStateFlow<List<TransferRecord>>(emptyList())
    override fun observe(): Flow<List<TransferRecord>> = items
    override suspend fun delete(id: Long) { items.value = items.value.filterNot { it.id == id } }
}

/** "Encodes" to a byte count that grows with pixels and quality, like a real codec would. */
class FakeCodec(private val width: Int = 640, private val height: Int = 480) : ImageCodec {
    var encodes = 0
    /** When set, load() waits for it, to simulate a slow decode. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun load(uri: String, maxEdge: Int): RasterImage {
        gate?.await()
        return RasterImage(width, height, IntArray(width * height) { 0xFF336699.toInt() })
    }

    val saved = mutableMapOf<String, ByteArray>()
    override suspend fun save(uri: String, bytes: ByteArray) {
        if (uri == "content://full") throw java.io.IOException("disk full")
        saved[uri] = bytes
    }

    override fun encodeWebp(image: RasterImage, quality: Int): ByteArray {
        encodes++
        return ByteArray(maxOf(16, image.width * image.height * quality / 1000)) { 7 }
    }
}

fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        check(System.currentTimeMillis() < end) { "condition not met within $timeoutMs ms" }
        Thread.sleep(5)
    }
}
