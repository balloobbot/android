package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.LocalDateTime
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

    private fun entity(entityId: String, friendlyName: String?) = Entity(
        entityId = entityId,
        state = "idle",
        attributes = mapOf("friendly_name" to friendlyName),
        lastChanged = LocalDateTime.MIN,
        lastUpdated = LocalDateTime.MIN,
    )

    private fun mockEntities(entities: List<Entity>?) {
        coEvery { repository.getStates(EntityFilter(domains = setOf("live_conversation"))) } returns entities
    }

    @Test
    fun `Given a server with live conversation entities When the screen loads Then they are offered by name`() = runTest {
        mockEntities(
            listOf(
                entity("live_conversation.unnamed", null),
                entity("live_conversation.live_echo", "Live Echo"),
            ),
        )

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        assertEquals(LiveCallDebugUiState.Loading, viewModel.uiState.value)
        advanceUntilIdle()

        assertEquals(
            LiveCallDebugUiState.Ready(
                serverId = SERVER_ID,
                entities = listOf(
                    LiveCallEntity("live_conversation.live_echo", "Live Echo"),
                    LiveCallEntity("live_conversation.unnamed", "live_conversation.unnamed"),
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given a server without live conversation entities When the screen loads Then there is nothing to call`() = runTest {
        mockEntities(emptyList())

        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        assertEquals(LiveCallDebugUiState.NoEntities, viewModel.uiState.value)
    }

    @Test
    fun `Given a server that does not answer When the screen loads Then the load failed`() = runTest {
        mockEntities(null)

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
    fun `Given a live conversation entity When a call is started Then the incoming call is reported for the entity`() = runTest {
        mockEntities(listOf(entity("live_conversation.live_echo", "Live Echo")))
        val viewModel = LiveCallDebugViewModel(serverManager, manager)
        advanceUntilIdle()

        viewModel.startCall(LiveCallEntity("live_conversation.live_echo", "Live Echo"))

        verify {
            manager.reportIncomingCall(
                match {
                    it.serverId == SERVER_ID &&
                        it.entityId == "live_conversation.live_echo" &&
                        it.callerName == "Live Echo" &&
                        it.startMessage != null
                },
            )
        }
    }
}
