package com.radiome.core.protocol.arq

import com.radiome.core.dsp.framing.CodewordStatus
import com.radiome.core.dsp.framing.Frame
import com.radiome.core.dsp.framing.FrameCodec
import com.radiome.core.dsp.framing.FrameType
import com.radiome.core.dsp.framing.NackCodec
import com.radiome.core.dsp.modem.ModemProfile
import com.radiome.core.dsp.modem.PhyBurst
import com.radiome.core.protocol.payload.Payload
import com.radiome.core.protocol.session.ChunkState
import com.radiome.core.protocol.session.ChunkTracker
import com.radiome.core.protocol.session.OutgoingTransfer
import com.radiome.core.protocol.session.Packetizer
import com.radiome.core.protocol.session.ReceiverSnapshot
import com.radiome.core.protocol.session.SessionHeader
import com.radiome.core.protocol.session.TransferOptions

/**
 * Options for NACK / ACK / poll bursts. A whole correction request always fits one burst
 * (255 frames x 360 chunks per bitmap frame > 65535 chunks), so the sender never acts on half a NACK.
 */
internal fun controlOptions(arq: ArqConfig) =
    TransferOptions(profile = arq.controlProfile, chunkPayloadSize = FrameCodec.DEFAULT_PAYLOAD, maxFramesPerBurst = 255)

// ------------------------------------------------------------------------------------------------ receiver

enum class ReceiverPhase { RECEIVING, AWAITING_REPAIR, COMPLETE, CORRUPT }

sealed interface ReceiverAction {
    /** All chunks in and verified. [firstTime] is false when a poll made us confirm an already-finished transfer. */
    data class Completed(val payload: Payload, val firstTime: Boolean) : ReceiverAction
    data class NeedsRepair(val missing: List<Int>, val lossPercent: Double) : ReceiverAction
    data class Corrupt(val reason: String) : ReceiverAction
}

class ReceiverSession(
    val sessionId: Int,
    val tracker: ChunkTracker = ChunkTracker(sessionId),
    repairRounds: Int = 0,
    delivered: Boolean = false,
) {
    var phase: ReceiverPhase = if (delivered) ReceiverPhase.COMPLETE else ReceiverPhase.RECEIVING
        private set
    var repairRounds: Int = repairRounds
        private set
    var payload: Payload? = null
        private set

    fun onFrame(frame: Frame, status: CodewordStatus, correctedBytes: Int): Boolean = tracker.accept(frame, status, correctedBytes)

    /**
     * True when [frame] carries the same 16-bit session id but clearly belongs to a different transfer (ids are
     * random and get reused, for example after the sender restarts): a different chunk count or a different header.
     */
    fun conflictsWith(frame: Frame): Boolean {
        if (frame.sessionId != sessionId) return false
        val total = tracker.totalChunks
        if (total != null && frame.totalChunks > 0 && frame.totalChunks != total) return true
        if (frame.type == FrameType.HEADER) {
            val known = tracker.header ?: return false
            val incoming = SessionHeader.decode(frame.payload) ?: return false
            return incoming.crc32 != known.crc32 || incoming.wireLength != known.wireLength ||
                incoming.contentType != known.contentType
        }
        return false
    }

    /** The sender's over ended (turnaround elapsed): decide between ACK and NACK. */
    fun onOverEnded(): ReceiverAction {
        tracker.markOverEnded()
        if (phase == ReceiverPhase.COMPLETE) payload?.let { return ReceiverAction.Completed(it, firstTime = false) }
        if (!tracker.isComplete) {
            phase = ReceiverPhase.AWAITING_REPAIR
            return ReceiverAction.NeedsRepair(tracker.missingForNack, tracker.lossPercent)
        }
        // A session restored from storage can already be COMPLETE: confirm it again, but do not re-deliver it.
        val firstTime = phase != ReceiverPhase.COMPLETE
        return when (val r = Packetizer.reassemble(tracker.header!!, tracker.chunks(), tracker.totalChunks!!)) {
            is Packetizer.Reassembly.Ok -> {
                phase = ReceiverPhase.COMPLETE
                payload = r.payload
                ReceiverAction.Completed(r.payload, firstTime)
            }
            is Packetizer.Reassembly.Corrupt -> {
                phase = ReceiverPhase.CORRUPT
                ReceiverAction.Corrupt(r.reason)
            }
        }
    }

    fun nackFrames(): List<Frame> {
        repairRounds++
        tracker.beginRepairOver()
        return NackCodec.encode(tracker.missingForNack, FrameCodec.DEFAULT_PAYLOAD)
            .map { Frame(FrameType.NACK, sessionId, 0, tracker.totalChunks ?: 0, it) }
    }

    fun ackFrame(): Frame = Frame(FrameType.ACK, sessionId, 0, tracker.totalChunks ?: 0, ByteArray(0))

    fun snapshot(): ReceiverSnapshot = tracker.snapshot(repairRounds).copy(delivered = phase == ReceiverPhase.COMPLETE)

    companion object {
        fun restore(s: ReceiverSnapshot) = ReceiverSession(s.sessionId, ChunkTracker.restore(s), s.repairRounds, s.delivered)
    }
}

// ------------------------------------------------------------------------------------------------ sender

enum class SenderPhase { TRANSMITTING, AWAITING_RESPONSE, COMPLETE, FAILED, CANCELLED }

sealed interface SenderAction {
    data class Transmit(val bursts: List<PhyBurst>, val chunks: List<Int>, val profile: ModemProfile, val isPoll: Boolean) : SenderAction
    data object Completed : SenderAction
    data class Failed(val reason: String) : SenderAction
    data object Ignore : SenderAction
}

class SenderSession(val transfer: OutgoingTransfer, private val arq: ArqConfig) {
    val sessionId: Int get() = transfer.sessionId
    /** Many receivers: correction requests are merged and confirmations collected (see LinkController). */
    val isBroadcast: Boolean get() = transfer.options.station?.broadcast == true
    var phase = SenderPhase.TRANSMITTING
        private set
    var repairRounds = 0
        private set
    private var polls = 0
    var lastRequested: List<Int> = emptyList()
        private set

    fun initialBursts(): List<PhyBurst> = transfer.bursts(transfer.allFrames())

    fun onTransmitted() {
        if (phase == SenderPhase.TRANSMITTING) phase = SenderPhase.AWAITING_RESPONSE
    }

    fun onNack(requested: List<Int>): SenderAction {
        if (finished) return SenderAction.Ignore
        val wanted = requested.filter { it == Packetizer.HEADER_CHUNK || it in transfer.dataFrames.indices }.distinct().sorted()
        if (wanted.isEmpty()) return SenderAction.Ignore
        repairRounds++
        polls = 0
        lastRequested = wanted
        if (repairRounds > arq.maxRepairRounds) return fail("gave up after ${arq.maxRepairRounds} repair rounds")
        val profile = if (arq.stepDownToRobust) ModemProfile.ROBUST else transfer.options.profile
        phase = SenderPhase.TRANSMITTING
        return SenderAction.Transmit(transfer.bursts(transfer.framesFor(wanted), profile), wanted, profile, isPoll = false)
    }

    fun onAck(): SenderAction {
        if (phase == SenderPhase.COMPLETE || phase == SenderPhase.CANCELLED) return SenderAction.Ignore
        phase = SenderPhase.COMPLETE
        lastRequested = emptyList()
        return SenderAction.Completed
    }

    /** No NACK/ACK heard within the response window. */
    fun onResponseTimeout(): SenderAction {
        if (phase != SenderPhase.AWAITING_RESPONSE) return SenderAction.Ignore
        polls++
        if (polls > arq.maxPolls) return fail("no response from receiver")
        phase = SenderPhase.TRANSMITTING
        val opts = controlOptions(arq)
        val bursts = Packetizer.bursts(
            listOf(transfer.headerFrame),
            opts.copy(chunkPayloadSize = transfer.options.chunkPayloadSize, station = transfer.options.station),
        )
        return SenderAction.Transmit(bursts, listOf(Packetizer.HEADER_CHUNK), arq.controlProfile, isPoll = true)
    }

    /** True once nothing more should go on air for this transfer. */
    val finished: Boolean get() = phase != SenderPhase.TRANSMITTING && phase != SenderPhase.AWAITING_RESPONSE

    fun cancel() {
        if (!finished) phase = SenderPhase.CANCELLED
    }

    /** The transfer cannot continue (for example the audio output failed). */
    fun abort(reason: String): SenderAction =
        if (phase == SenderPhase.COMPLETE || phase == SenderPhase.CANCELLED) SenderAction.Ignore else fail(reason)

    fun chunkStates(): List<ChunkState> = List(transfer.totalChunks) { i ->
        when {
            phase == SenderPhase.COMPLETE -> ChunkState.OK
            i in lastRequested -> ChunkState.MISSING
            else -> ChunkState.OK
        }
    }

    private fun fail(reason: String): SenderAction {
        phase = SenderPhase.FAILED
        return SenderAction.Failed(reason)
    }
}
