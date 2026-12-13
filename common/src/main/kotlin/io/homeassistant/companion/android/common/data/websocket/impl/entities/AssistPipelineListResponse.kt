package io.homeassistant.companion.android.common.data.websocket.impl.entities

import kotlinx.serialization.Serializable

/**
 * @property livePipelines IDs of the pipelines that support a live run, `null` when the server
 * does not support live runs
 */
@Serializable
data class AssistPipelineListResponse(
    val pipelines: List<AssistPipelineResponse>,
    val preferredPipeline: String? = null,
    val livePipelines: List<String>? = null,
)
