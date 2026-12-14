package io.homeassistant.companion.android.livecall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineListResponse
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What Home Assistant says first in a call that the debug screen starts. */
private const val DEBUG_START_MESSAGE =
    "Hello, this is your home. You left the garage door open. Do you want me to close it?"

/** A pipeline that supports live runs. */
internal data class LiveCallPipeline(val id: String, val name: String)

internal sealed interface LiveCallDebugUiState {
    data object Loading : LiveCallDebugUiState

    /** The device cannot show a call of an app. */
    data object UnsupportedDevice : LiveCallDebugUiState

    /** The server has no live runs. */
    data object UnsupportedServer : LiveCallDebugUiState

    /** The pipelines of the server could not be loaded. */
    data object LoadFailed : LiveCallDebugUiState

    data object NoPipelines : LiveCallDebugUiState

    /** @property serverId the server of [pipelines] */
    data class Ready(val serverId: Int, val pipelines: List<LiveCallPipeline>) : LiveCallDebugUiState
}

@HiltViewModel
internal class LiveCallDebugViewModel @Inject constructor(
    private val serverManager: ServerManager,
    private val manager: LiveCallManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow<LiveCallDebugUiState>(LiveCallDebugUiState.Loading)
    val uiState: StateFlow<LiveCallDebugUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { _uiState.value = loadPipelines() }
    }

    /** Makes the device ring for a call with [pipeline] of the active server. */
    fun startCall(pipeline: LiveCallPipeline) {
        val serverId = (uiState.value as? LiveCallDebugUiState.Ready)?.serverId ?: return
        manager.reportIncomingCall(
            LiveCallRequest(
                serverId = serverId,
                pipelineId = pipeline.id,
                startMessage = DEBUG_START_MESSAGE,
                callerName = pipeline.name,
            ),
        )
    }

    private suspend fun loadPipelines(): LiveCallDebugUiState {
        if (!manager.isSupported) return LiveCallDebugUiState.UnsupportedDevice
        val server = serverManager.getServer()
        val response = server?.let { serverManager.webSocketRepositoryOrNull(it.id)?.getAssistPipelines() }
        val pipelines = response?.livePipelines()
        return when {
            server == null || response == null -> LiveCallDebugUiState.LoadFailed
            pipelines == null -> LiveCallDebugUiState.UnsupportedServer
            pipelines.isEmpty() -> LiveCallDebugUiState.NoPipelines
            else -> LiveCallDebugUiState.Ready(server.id, pipelines)
        }
    }
}

/** @return the pipelines that support live runs, `null` when the server has no live runs */
private fun AssistPipelineListResponse.livePipelines(): List<LiveCallPipeline>? {
    val names = pipelines.associate { it.id to it.name }
    return livePipelines?.map { id -> LiveCallPipeline(id = id, name = names[id] ?: id) }
}
