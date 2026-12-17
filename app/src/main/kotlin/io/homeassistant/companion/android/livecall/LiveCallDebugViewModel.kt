package io.homeassistant.companion.android.livecall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.CONVERSATION_DOMAIN
import io.homeassistant.companion.android.common.data.integration.supportsLiveSession
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What Home Assistant says first in a call that the debug screen starts. */
private const val DEBUG_START_MESSAGE =
    "Hello, this is your home. You left the garage door open. Do you want me to close it?"

private const val ATTRIBUTE_FRIENDLY_NAME = "friendly_name"

/** A live conversation entity: a conversation entity that holds live sessions. */
internal data class LiveCallEntity(val id: String, val name: String)

internal sealed interface LiveCallDebugUiState {
    data object Loading : LiveCallDebugUiState

    /** The device cannot show a call of an app. */
    data object UnsupportedDevice : LiveCallDebugUiState

    /** The live conversation entities of the server could not be loaded. */
    data object LoadFailed : LiveCallDebugUiState

    data object NoEntities : LiveCallDebugUiState

    /** @property serverId the server of [entities] */
    data class Ready(val serverId: Int, val entities: List<LiveCallEntity>) : LiveCallDebugUiState
}

@HiltViewModel
internal class LiveCallDebugViewModel @Inject constructor(
    private val serverManager: ServerManager,
    private val manager: LiveCallManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow<LiveCallDebugUiState>(LiveCallDebugUiState.Loading)
    val uiState: StateFlow<LiveCallDebugUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { _uiState.value = loadEntities() }
    }

    /** Makes the device ring for a call with [entity] of the active server. */
    fun startCall(entity: LiveCallEntity) {
        val serverId = (uiState.value as? LiveCallDebugUiState.Ready)?.serverId ?: return
        manager.reportIncomingCall(
            LiveCallRequest(
                serverId = serverId,
                entityId = entity.id,
                startMessage = DEBUG_START_MESSAGE,
                callerName = entity.name,
            ),
        )
    }

    private suspend fun loadEntities(): LiveCallDebugUiState {
        if (!manager.isSupported) return LiveCallDebugUiState.UnsupportedDevice
        val server = serverManager.getServer()
        val entities = server?.let {
            serverManager.webSocketRepositoryOrNull(it.id)
                ?.getStates(EntityFilter(domains = setOf(CONVERSATION_DOMAIN)))
                ?.filter { entity -> entity.supportsLiveSession() }
        }
        return when {
            server == null || entities == null -> LiveCallDebugUiState.LoadFailed
            entities.isEmpty() -> LiveCallDebugUiState.NoEntities
            else -> LiveCallDebugUiState.Ready(
                server.id,
                entities.map { it.toLiveCallEntity() }.sortedBy { it.name },
            )
        }
    }
}

/** An entity without friendly name shows its entity ID. */
private fun Entity.toLiveCallEntity(): LiveCallEntity = LiveCallEntity(
    id = entityId,
    name = attributes[ATTRIBUTE_FRIENDLY_NAME]?.toString()?.takeIf { it.isNotBlank() } ?: entityId,
)
