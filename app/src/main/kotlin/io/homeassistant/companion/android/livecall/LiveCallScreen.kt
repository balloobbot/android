package io.homeassistant.companion.android.livecall

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import kotlin.time.Duration.Companion.seconds

private val WORDMARK_HEIGHT = 24.dp

/** What the user can do on the call screen. */
internal data class LiveCallActions(
    val onAnswer: () -> Unit,
    val onHangUp: () -> Unit,
    val onToggleMute: () -> Unit,
    val onToggleSpeaker: () -> Unit,
    val onSelectAudioOutput: (LiveCallAudioOutput) -> Unit,
)

@Composable
internal fun LiveCallScreen(viewModel: LiveCallViewModel, onAnswer: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LiveCallContent(
        uiState = uiState,
        actions = LiveCallActions(
            onAnswer = onAnswer,
            onHangUp = viewModel::hangUp,
            onToggleMute = viewModel::toggleMute,
            onToggleSpeaker = viewModel::toggleSpeaker,
            onSelectAudioOutput = viewModel::selectAudioOutput,
        ),
    )
}

@Composable
internal fun LiveCallContent(uiState: LiveCallUiState, actions: LiveCallActions, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalHAColorScheme.current.colorSurfaceDefault)
            .safeDrawingPadding()
            .padding(HADimens.SPACE6),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        Image(
            painter = painterResource(R.drawable.home_assistant_wordmark),
            contentDescription = stringResource(commonR.string.app_name),
            modifier = Modifier.height(WORDMARK_HEIGHT),
        )
        Text(
            text = uiState.caller?.name ?: stringResource(commonR.string.app_name),
            style = HATextStyle.Headline,
            modifier = Modifier.padding(top = HADimens.SPACE8),
        )
        listOfNotNull(uiState.caller?.location, statusText(uiState.status)).forEach { line ->
            Text(text = line, style = HATextStyle.Body, color = LocalHAColorScheme.current.colorTextSecondary)
        }
        when (uiState.status) {
            LiveCallStatus.Ringing -> {
                Spacer(modifier = Modifier.weight(1f))
                RingingActions(onDecline = actions.onHangUp, onAnswer = actions.onAnswer)
            }

            LiveCallStatus.Connecting,
            is LiveCallStatus.InCall,
            -> {
                Transcript(messages = uiState.messages, modifier = Modifier.weight(1f))
                InCallActions(uiState = uiState, actions = actions)
            }

            LiveCallStatus.NoCall,
            is LiveCallStatus.Ended,
            -> Transcript(messages = uiState.messages, modifier = Modifier.weight(1f))
        }
    }
}

/** @return the line for [status] under the caller, `null` when the screen itself shows the status */
@Composable
@ReadOnlyComposable
private fun statusText(status: LiveCallStatus): String? = when (status) {
    LiveCallStatus.NoCall,
    LiveCallStatus.Ringing,
    -> null

    LiveCallStatus.Connecting -> stringResource(commonR.string.live_call_connecting)

    is LiveCallStatus.InCall -> DateUtils.formatElapsedTime(status.duration.inWholeSeconds)

    is LiveCallStatus.Ended -> when (val reason = status.reason) {
        LiveCallEndReason.Declined -> stringResource(commonR.string.live_call_declined)

        LiveCallEndReason.Missed -> stringResource(commonR.string.live_call_missed)

        LiveCallEndReason.HungUpByUser,
        LiveCallEndReason.HungUpByHomeAssistant,
        -> stringResource(commonR.string.live_call_ended)

        LiveCallEndReason.ConnectionLost -> stringResource(commonR.string.live_call_connection_lost)

        is LiveCallEndReason.Error -> reason.message?.let {
            stringResource(commonR.string.live_call_failed_with_message, it)
        } ?: stringResource(commonR.string.live_call_failed)
    }
}

@Composable
private fun Transcript(messages: List<LiveCallTranscriptMessage>, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
    ) {
        itemsIndexed(messages) { _, message ->
            val fromUser = message.speaker == LiveCallSpeaker.User
            Text(
                text = message.text,
                style = HATextStyle.Body,
                color = if (fromUser) {
                    LocalHAColorScheme.current.colorTextSecondary
                } else {
                    LocalHAColorScheme.current.colorTextPrimary
                },
                textAlign = if (fromUser) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private val previewActions = LiveCallActions({}, {}, {}, {}, {})
private val previewCaller = LiveCallCaller(name = "Agent Smith", location = "Home")

@Preview
@Composable
private fun LiveCallRingingPreview() {
    HAThemeForPreview {
        LiveCallContent(
            uiState = LiveCallUiState(LiveCallStatus.Ringing, caller = previewCaller),
            actions = previewActions,
        )
    }
}

@Preview
@Composable
private fun LiveCallInCallPreview() {
    HAThemeForPreview {
        LiveCallContent(
            uiState = LiveCallUiState(
                status = LiveCallStatus.InCall(duration = 83.seconds),
                caller = previewCaller,
                messages = listOf(
                    LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "You left the garage door open."),
                    LiveCallTranscriptMessage(LiveCallSpeaker.User, "Please close it."),
                ),
                muted = true,
                outputControl = LiveCallOutputControl.SpeakerToggle(speakerOn = false, enabled = true),
            ),
            actions = previewActions,
        )
    }
}
