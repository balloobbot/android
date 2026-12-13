package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogRole

/** Who said a [LiveCallTranscriptMessage]. */
sealed interface LiveCallSpeaker {
    data object User : LiveCallSpeaker
    data object HomeAssistant : LiveCallSpeaker
}

data class LiveCallTranscriptMessage(val speaker: LiveCallSpeaker, val text: String)

/**
 * What was said in a live call, built from the chat log deltas of the live run.
 *
 * @property messages the messages of the user and of Home Assistant, oldest first
 * @property lastMessageIsOpen whether a delta without role continues the last of [messages]. It
 * does not after a message that is not shown, like the result of a tool.
 */
data class LiveCallTranscript(
    val messages: List<LiveCallTranscriptMessage> = emptyList(),
    private val lastMessageIsOpen: Boolean = false,
) {
    /** @return the transcript with [delta] applied */
    operator fun plus(delta: AssistChatLogDelta): LiveCallTranscript {
        val content = delta.content.orEmpty()
        return when (delta.role) {
            AssistChatLogRole.USER -> startMessage(LiveCallSpeaker.User, content)

            AssistChatLogRole.ASSISTANT -> startMessage(LiveCallSpeaker.HomeAssistant, content)

            null -> if (lastMessageIsOpen && content.isNotEmpty()) {
                val last = messages.last()
                copy(messages = messages.dropLast(1) + last.copy(text = last.text + content))
            } else {
                this
            }

            else -> copy(lastMessageIsOpen = false)
        }
    }

    private fun startMessage(speaker: LiveCallSpeaker, content: String): LiveCallTranscript {
        // A message that only calls tools has no text: drop it when the next message starts
        val kept = if (messages.lastOrNull()?.text?.isEmpty() == true) messages.dropLast(1) else messages
        return LiveCallTranscript(
            messages = kept + LiveCallTranscriptMessage(speaker, content),
            lastMessageIsOpen = true,
        )
    }
}
