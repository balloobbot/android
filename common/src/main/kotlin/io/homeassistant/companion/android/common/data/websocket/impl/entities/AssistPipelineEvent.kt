package io.homeassistant.companion.android.common.data.websocket.impl.entities

import io.homeassistant.companion.android.common.util.MapAnySerializer
import kotlinx.serialization.Polymorphic
import kotlinx.serialization.Serializable

data class AssistPipelineEvent(val type: String, val data: AssistPipelineEventData?)

object AssistPipelineEventType {
    const val RUN_START = "run-start"
    const val RUN_END = "run-end"
    const val STT_START = "stt-start"
    const val STT_END = "stt-end"
    const val INTENT_START = "intent-start"
    const val INTENT_PROGRESS = "intent-progress"
    const val INTENT_END = "intent-end"
    const val TTS_START = "tts-start"
    const val TTS_END = "tts-end"
    const val CHAT_LOG_DELTA = "chat-log-delta"
    const val ERROR = "error"
}

interface AssistPipelineEventData

@Serializable
data class AssistPipelineRunStart(
    val pipeline: String,
    val language: String,
    // TODO replace the map https://github.com/home-assistant/android/issues/5341
    @Serializable(with = MapAnySerializer::class)
    val runnerData: Map<String, @Polymorphic Any?>,
    val ttsOutput: StreamTtsOutputResponse? = null,
) : AssistPipelineEventData

/**
 * The start of a live session.
 *
 * @property runnerData has the binary handler ID for the audio of the user
 * @property ttsOutput the audio stream of the live conversation entity
 */
@Serializable
data class AssistLiveSessionRunStart(
    @Serializable(with = MapAnySerializer::class)
    val runnerData: Map<String, @Polymorphic Any?>,
    val ttsOutput: StreamTtsOutputResponse? = null,
) : AssistPipelineEventData

/** @property reason why a live session ended, see [AssistPipelineRunEndReason] */
@Serializable
data class AssistPipelineRunEnd(val reason: String? = null) : AssistPipelineEventData

object AssistPipelineRunEndReason {
    /** The live conversation entity ended the session. */
    const val HANG_UP = "hang_up"

    /** Home Assistant ended the session because nobody spoke. */
    const val SILENCE = "silence"

    /** The client closed its audio. */
    const val CLOSED = "closed"
    const val ERROR = "error"
}

@Serializable
data class StreamTtsOutputResponse(val mimeType: String, val url: String, val streamResponse: Boolean)

@Serializable
data class AssistPipelineSttEnd(
    // TODO Replace the map https://github.com/home-assistant/android/issues/5341
    @Serializable(with = MapAnySerializer::class)
    val sttOutput: Map<String, @Polymorphic Any?>,
) : AssistPipelineEventData

@Serializable
data class AssistPipelineIntentStart(val engine: String, val language: String, val intentInput: String) :
    AssistPipelineEventData

@Serializable
data class AssistPipelineIntentProgress(val chatLogDelta: AssistChatLogDelta? = null) : AssistPipelineEventData

/** A part of the chat log of a live session. */
@Serializable
data class AssistPipelineChatLogDelta(val delta: AssistChatLogDelta) : AssistPipelineEventData

/**
 * @property role set when the delta starts a new message, see [AssistChatLogRole]. A delta
 * without role continues the last message.
 */
@Serializable
data class AssistChatLogDelta(val content: String? = null, val role: String? = null)

object AssistChatLogRole {
    const val USER = "user"
    const val ASSISTANT = "assistant"
}

@Serializable
data class AssistPipelineIntentEnd(val intentOutput: ConversationResponse) : AssistPipelineEventData

@Serializable
data class AssistPipelineTtsEnd(val ttsOutput: TtsOutputResponse) : AssistPipelineEventData

@Serializable
data class AssistPipelineError(val code: String? = null, val message: String? = null) : AssistPipelineEventData {
    val isDuplicatedWakeWord: Boolean = code == "duplicate_wake_up_detected"
}
