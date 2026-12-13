package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineListResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SERVER_ID = 3

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class LiveCallDebugViewModelTest {

    private val repository: WebSocketRepository = mockk()
    private val serverManager: ServerManager = mockk()
    private val manager: LiveCallManager = mockk(relaxed = true) { every { isSupported } returns true }

    @BeforeEach
    fun setUp() {
        coEvery { serverManager.getServer(any<Int>()) } returns mockk { every { id } returns SERVER_ID }
        coEvery { serverManager.webSocketRepository(SERVER_ID) } returns repository
    }

    private fun pipeline(id: String, name: String) = AssistPipelineResponse(
        id = id,
        language = "en",
        name = name,
        conversationEngine = id,
        conversationLanguage = "en",
    )

    private fun mockPipelines(livePipelines: List<String>?) {
        coEvery { repository.getAssistPipelines() } returns AssistPipelineListResponse(
            pipelines = listOf(pipeline("01abc", "Home Assistant"), pipeline("conversation.live_echo", "Live Echo")),
            preferredPipeline = "01abc",
            livePipelines = livePipelines,
        )
    }

    @Test
    fun `Given a server with live pipelines When the screen loads Then only the live pipelines are offered`() = runTest {
        mockPipelines(livePipelines = listOf("conversation.live_echo", "conversation.unnamed"))

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        assertEquals(LiveCallDebugUiState.Loading, viewModel.uiState.value)
        advanceUntilIdle()

        assertEquals(
            LiveCallDebugUiState.Ready(
                serverId = SERVER_ID,
                pipelines = listOf(
                    LiveCallPipeline("conversation.live_echo", "Live Echo"),
                    LiveCallPipeline("conversation.unnamed", "conversation.unnamed"),
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given a server without live runs When the screen loads Then the server is not supported`() = runTest {
        mockPipelines(livePipelines = null)

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        assertEquals(LiveCallDebugUiState.UnsupportedServer, viewModel.uiState.value)
    }

    @Test
    fun `Given a server without live pipelines When the screen loads Then there is nothing to call`() = runTest {
        mockPipelines(livePipelines = emptyList())

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        assertEquals(LiveCallDebugUiState.NoPipelines, viewModel.uiState.value)
    }

    @Test
    fun `Given a server that does not answer When the screen loads Then the load failed`() = runTest {
        coEvery { repository.getAssistPipelines() } returns null

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        assertEquals(LiveCallDebugUiState.LoadFailed, viewModel.uiState.value)
    }

    @Test
    fun `Given a device without calls of apps When the screen loads Then the device is not supported`() = runTest {
        every { manager.isSupported } returns false

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        assertEquals(LiveCallDebugUiState.UnsupportedDevice, viewModel.uiState.value)
    }

    @Test
    fun `Given live pipelines When a call is started Then the incoming call is reported for the pipeline`() = runTest {
        mockPipelines(livePipelines = listOf("conversation.live_echo"))
        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        viewModel.startCall(LiveCallPipeline("conversation.live_echo", "Live Echo"))

        verify {
            manager.reportIncomingCall(
                match { it.serverId == SERVER_ID && it.pipelineId == "conversation.live_echo" && it.startMessage != null },
            )
        }
    }
}
