package com.smartchanting.tab.remote

import android.content.Context
import android.util.Log
import com.smartchanting.tab.audio.VolumeApplyResult
import com.smartchanting.tab.audio.VolumeController
import com.smartchanting.tab.sanctum.playback.SanctumPlaybackService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

private data class RecordedCommandOutcome(
    val ok: Boolean,
    val reason: String?
)

class CommandRouter(
    private val context: Context,
    private val volumeController: VolumeController,
    private val maxHistorySize: Int = 512
) {
    private val commandMutex = Mutex()

    private val executedByCommandId =
        LinkedHashMap<String, RecordedCommandOutcome>(
            maxHistorySize,
            0.75f,
            false
        )

    suspend fun handleCommand(
        command: HubCommandMessage
    ): HubAckMessage = commandMutex.withLock {

        val previous = synchronized(executedByCommandId) {
            executedByCommandId[command.commandId]
        }

        if (previous != null) {
            return@withLock makeAck(command, previous)
        }

        val outcome = when (command.type) {
            "setVolume" -> {
                val level = command.args["level"]
                    ?.jsonPrimitive
                    ?.intOrNull

                if (level == null || command.args.size != 1) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    when (val result = volumeController.setVolumeLevel(level)) {
                        is VolumeApplyResult.Applied ->
                            RecordedCommandOutcome(true, null)

                        is VolumeApplyResult.Blocked ->
                            RecordedCommandOutcome(false, result.reason)
                    }
                }
            }

            "adjustVolume" -> {
                val delta = command.args["delta"]
                    ?.jsonPrimitive
                    ?.intOrNull

                if (
                    delta == null ||
                    delta == 0 ||
                    command.args.size != 1
                ) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    when (val result = volumeController.adjustVolume(delta)) {
                        is VolumeApplyResult.Applied ->
                            RecordedCommandOutcome(true, null)

                        is VolumeApplyResult.Blocked ->
                            RecordedCommandOutcome(false, result.reason)
                    }
                }
            }

            "playTrack" -> {
                val trackId = command.args["trackId"]
                    ?.jsonPrimitive
                    ?.contentOrNull

                if (
                    trackId.isNullOrBlank() ||
                    command.args.size != 1
                ) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    SanctumPlaybackService.executeRemoteCommand(
                        context,
                        command
                    ).toRecorded()
                }
            }

            "playAlbum" -> {
                val albumId = command.args["albumId"]
                    ?.jsonPrimitive
                    ?.contentOrNull

                if (
                    albumId.isNullOrBlank() ||
                    command.args.size != 1
                ) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    SanctumPlaybackService.executeRemoteCommand(
                        context,
                        command
                    ).toRecorded()
                }
            }

            "setLoop", "setAutoplay" -> {
                val enabled = command.args["enabled"]
                    ?.jsonPrimitive
                    ?.booleanOrNull

                if (enabled == null || command.args.size != 1) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    SanctumPlaybackService.executeRemoteCommand(
                        context,
                        command
                    ).toRecorded()
                }
            }

            "seekBy" -> {
                val seconds = command.args["seconds"]
                    ?.jsonPrimitive
                    ?.doubleOrNull

                if (
                    seconds == null ||
                    !seconds.isFinite() ||
                    seconds == 0.0 ||
                    kotlin.math.abs(seconds) > 3600.0 ||
                    command.args.size != 1
                ) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    SanctumPlaybackService.executeRemoteCommand(
                        context,
                        command
                    ).toRecorded()
                }
            }

            "play", "pause", "skipPrevious", "skipNext" -> {
                if (command.args.isNotEmpty()) {
                    RecordedCommandOutcome(false, "INVALID_ARGS")
                } else {
                    SanctumPlaybackService.executeRemoteCommand(
                        context,
                        command
                    ).toRecorded()
                }
            }

            else -> RecordedCommandOutcome(
                false,
                "UNSUPPORTED_COMMAND"
            )
        }

        synchronized(executedByCommandId) {
            executedByCommandId[command.commandId] = outcome

            while (executedByCommandId.size > maxHistorySize) {
                val eldest = executedByCommandId.entries.firstOrNull()?.key
                    ?: break
                executedByCommandId.remove(eldest)
            }
        }

        val ack = makeAck(command, outcome)

        Log.i(
            TAG,
            "command commandId=${command.commandId} " +
                    "seq=${command.seq} type=${command.type} " +
                    "ok=${ack.ok} reason=${ack.reason} vol=${ack.volume}"
        )

        ack
    }

    private fun makeAck(
        command: HubCommandMessage,
        outcome: RecordedCommandOutcome
    ) = HubAckMessage(
        commandId = command.commandId,
        seq = command.seq,
        ok = outcome.ok,
        reason = outcome.reason,
        volume = volumeController.readSnapshot().volume
    )

    private fun RemoteCommandOutcome.toRecorded() =
        RecordedCommandOutcome(ok, reason)

    companion object {
        private const val TAG = "CommandRouter"
    }
}
