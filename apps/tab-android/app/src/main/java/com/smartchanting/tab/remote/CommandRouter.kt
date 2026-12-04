package com.smartchanting.tab.remote

import android.util.Log
import com.smartchanting.tab.audio.VolumeApplyResult
import com.smartchanting.tab.audio.VolumeController
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

private data class RecordedCommandOutcome(
    val ok: Boolean,
    val reason: String?
)

class CommandRouter(
    private val volumeController: VolumeController,
    private val maxHistorySize: Int = 512
) {
    private val executedByCommandId = LinkedHashMap<String, RecordedCommandOutcome>(maxHistorySize, 0.75f, false)

    fun handleCommand(command: HubCommandMessage): HubAckMessage {
        val currentSnapshot = volumeController.readSnapshot()

        val previous = synchronized(executedByCommandId) {
            executedByCommandId[command.commandId]
        }
        if (previous != null) {
            val ack = HubAckMessage(
                commandId = command.commandId,
                seq = command.seq,
                ok = previous.ok,
                reason = previous.reason,
                volume = currentSnapshot.volume
            )
            Log.i(
                TAG,
                "duplicate commandId=${command.commandId} seq=${command.seq} replayOk=${ack.ok} reason=${ack.reason} vol=${ack.volume}"
            )
            return ack
        }

        val outcome: RecordedCommandOutcome = when (command.type) {
            "setVolume" -> {
                val level = command.args["level"]?.jsonPrimitive?.intOrNull
                if (level == null) {
                    RecordedCommandOutcome(ok = false, reason = "INVALID_ARGS")
                } else {
                    when (val applied = volumeController.setVolumeLevel(level)) {
                        is VolumeApplyResult.Applied ->
                            RecordedCommandOutcome(ok = true, reason = null)
                        is VolumeApplyResult.Blocked ->
                            RecordedCommandOutcome(ok = false, reason = applied.reason)
                    }
                }
            }
            "adjustVolume" -> {
                val delta = command.args["delta"]?.jsonPrimitive?.intOrNull
                if (delta == null || delta == 0) {
                    RecordedCommandOutcome(ok = false, reason = "INVALID_ARGS")
                } else {
                    when (val applied = volumeController.adjustVolume(delta)) {
                        is VolumeApplyResult.Applied ->
                            RecordedCommandOutcome(ok = true, reason = null)
                        is VolumeApplyResult.Blocked ->
                            RecordedCommandOutcome(ok = false, reason = applied.reason)
                    }
                }
            }
            else -> {
                RecordedCommandOutcome(ok = false, reason = "NOT_APPLICABLE")
            }
        }

        val latestSnapshot = volumeController.readSnapshot()

        synchronized(executedByCommandId) {
            executedByCommandId[command.commandId] = outcome
            while (executedByCommandId.size > maxHistorySize) {
                val eldestKey = executedByCommandId.entries.firstOrNull()?.key ?: break
                executedByCommandId.remove(eldestKey)
            }
        }

        val ack = HubAckMessage(
            commandId = command.commandId,
            seq = command.seq,
            ok = outcome.ok,
            reason = outcome.reason,
            volume = latestSnapshot.volume
        )
        Log.i(
            TAG,
            "command commandId=${command.commandId} seq=${command.seq} type=${command.type} ok=${ack.ok} reason=${ack.reason} vol=${ack.volume}"
        )
        return ack
    }

    companion object {
        private const val TAG = "CommandRouter"
    }
}