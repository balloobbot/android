package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LiveCallTranscriptTest {

    private fun transcriptOf(vararg deltas: AssistChatLogDelta): List<LiveCallTranscriptMessage> =
        deltas.fold(LiveCallTranscript()) { transcript, delta -> transcript + delta }.messages

    @Test
    fun `Given deltas with and without role When applied Then a role starts a message and the rest continues it`() {
        val messages = transcriptOf(
            AssistChatLogDelta(role = "assistant", content = "Hello"),
            AssistChatLogDelta(content = ", this is your home."),
            AssistChatLogDelta(role = "user", content = "Close"),
            AssistChatLogDelta(content = " the door"),
            AssistChatLogDelta(role = "assistant"),
            AssistChatLogDelta(content = "Done"),
        )

        assertEquals(
            listOf(
                LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "Hello, this is your home."),
                LiveCallTranscriptMessage(LiveCallSpeaker.User, "Close the door"),
                LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "Done"),
            ),
            messages,
        )
    }

    @Test
    fun `Given no message When a delta without role arrives Then it is ignored`() {
        assertEquals(emptyList<LiveCallTranscriptMessage>(), transcriptOf(AssistChatLogDelta(content = "lost")))
    }

    @Test
    fun `Given a tool result When a delta without role follows Then it does not continue the last shown message`() {
        val messages = transcriptOf(
            AssistChatLogDelta(role = "assistant", content = "I close it."),
            AssistChatLogDelta(role = "tool_result"),
            AssistChatLogDelta(content = "not for the user"),
        )

        assertEquals(listOf(LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "I close it.")), messages)
    }

    @Test
    fun `Given an assistant message without text When the next message starts Then the empty message is dropped`() {
        val messages = transcriptOf(
            AssistChatLogDelta(role = "assistant"),
            AssistChatLogDelta(role = "tool_result"),
            AssistChatLogDelta(role = "assistant", content = "The door is closed."),
        )

        assertEquals(
            listOf(LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "The door is closed.")),
            messages,
        )
    }
}
