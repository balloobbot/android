package io.homeassistant.companion.android.livecall

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAFilledButton
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAModalBottomSheet
import io.homeassistant.companion.android.common.compose.composable.rememberHAModalBottomSheetState
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues

/** Permissions that a call needs: to record the microphone, and to show the call that rings. */
private val CALL_PERMISSIONS = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (SdkVersion.isAtLeast(Build.VERSION_CODES.TIRAMISU)) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
internal fun LiveCallDebugScreen(viewModel: LiveCallDebugViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LiveCallDebugContent(uiState = uiState, onStartCall = viewModel::startCall)
}

@Composable
internal fun LiveCallDebugContent(
    uiState: LiveCallDebugUiState,
    onStartCall: (LiveCallPipeline) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPipelines by rememberSaveable { mutableStateOf(false) }
    // The picker shows also without the permissions: the call screen asks for the microphone again
    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { showPipelines = true }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(HADimens.SPACE4)
            .padding(safeBottomPaddingValues(applyHorizontal = false)),
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        Text(
            text = stringResource(commonR.string.live_call_debug_description),
            style = HATextStyle.Body,
            color = LocalHAColorScheme.current.colorTextSecondary,
        )
        when (uiState) {
            LiveCallDebugUiState.Loading -> HALoading(modifier = Modifier.align(Alignment.CenterHorizontally))

            is LiveCallDebugUiState.Ready -> HAFilledButton(
                text = stringResource(commonR.string.live_call_start),
                onClick = { permissionsLauncher.launch(CALL_PERMISSIONS) },
                modifier = Modifier.fillMaxWidth(),
            )

            LiveCallDebugUiState.UnsupportedDevice,
            LiveCallDebugUiState.UnsupportedServer,
            LiveCallDebugUiState.LoadFailed,
            LiveCallDebugUiState.NoPipelines,
            -> Text(text = unavailableText(uiState), style = HATextStyle.Body)
        }
    }

    if (showPipelines && uiState is LiveCallDebugUiState.Ready) {
        PipelinePicker(
            pipelines = uiState.pipelines,
            onSelect = { pipeline ->
                showPipelines = false
                onStartCall(pipeline)
            },
            onDismiss = { showPipelines = false },
        )
    }
}

@Composable
@ReadOnlyComposable
private fun unavailableText(uiState: LiveCallDebugUiState): String = stringResource(
    when (uiState) {
        LiveCallDebugUiState.UnsupportedDevice -> commonR.string.live_call_unsupported_device
        LiveCallDebugUiState.UnsupportedServer -> commonR.string.live_call_unsupported_server
        LiveCallDebugUiState.NoPipelines -> commonR.string.live_call_no_pipelines
        else -> commonR.string.live_call_load_failed
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PipelinePicker(
    pipelines: List<LiveCallPipeline>,
    onSelect: (LiveCallPipeline) -> Unit,
    onDismiss: () -> Unit,
) {
    HAModalBottomSheet(
        bottomSheetState = rememberHAModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
    ) {
        Text(
            text = stringResource(commonR.string.live_call_select_pipeline),
            style = HATextStyle.Headline,
            modifier = Modifier.padding(horizontal = HADimens.SPACE6),
        )
        pipelines.forEach { pipeline ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onSelect(pipeline) }
                    .padding(horizontal = HADimens.SPACE6, vertical = HADimens.SPACE3),
            ) {
                Text(text = pipeline.name, style = HATextStyle.Body)
                Text(
                    text = pipeline.id,
                    style = HATextStyle.BodyMedium,
                    color = LocalHAColorScheme.current.colorTextSecondary,
                )
            }
        }
    }
}

@Preview
@Composable
private fun LiveCallDebugContentPreview() {
    HAThemeForPreview {
        LiveCallDebugContent(
            uiState = LiveCallDebugUiState.Ready(
                serverId = 1,
                pipelines = listOf(LiveCallPipeline("conversation.live_echo", "Live Echo")),
            ),
            onStartCall = {},
        )
    }
}
