package io.homeassistant.companion.android.livecall

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.ButtonSize
import io.homeassistant.companion.android.common.compose.composable.ButtonVariant
import io.homeassistant.companion.android.common.compose.composable.HAFilledButton
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme

@Composable
internal fun LiveCallScreen(viewModel: LiveCallViewModel, onAnswer: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LiveCallContent(uiState = uiState, onAnswer = onAnswer, onHangUp = viewModel::hangUp)
}

@Composable
internal fun LiveCallContent(
    uiState: LiveCallUiState,
    onAnswer: () -> Unit,
    onHangUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalHAColorScheme.current.colorSurfaceDefault)
            .safeDrawingPadding()
            .padding(HADimens.SPACE6),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        Text(
            text = stringResource(commonR.string.app_name),
            style = HATextStyle.Headline,
            modifier = Modifier.padding(top = HADimens.SPACE8),
        )
        Text(
            text = statusText(uiState.status),
            style = HATextStyle.Body,
            color = LocalHAColorScheme.current.colorTextSecondary,
        )
        Transcript(messages = uiState.messages, modifier = Modifier.weight(1f))
        CallActions(status = uiState.status, onAnswer = onAnswer, onHangUp = onHangUp)
    }
}

@Composable
@ReadOnlyComposable
private fun statusText(status: LiveCallStatus): String = when (status) {
    LiveCallStatus.NoCall -> ""

    LiveCallStatus.Ringing -> stringResource(commonR.string.live_call_incoming)

    LiveCallStatus.Connecting -> stringResource(commonR.string.live_call_connecting)

    LiveCallStatus.InCall -> stringResource(commonR.string.live_call_in_call)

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

@Composable
private fun CallActions(status: LiveCallStatus, onAnswer: () -> Unit, onHangUp: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4, Alignment.CenterHorizontally),
    ) {
        when (status) {
            LiveCallStatus.Ringing -> {
                HAFilledButton(
                    text = stringResource(commonR.string.live_call_decline),
                    onClick = onHangUp,
                    variant = ButtonVariant.DANGER,
                    size = ButtonSize.LARGE,
                    modifier = Modifier.weight(1f),
                )
                HAFilledButton(
                    text = stringResource(commonR.string.live_call_answer),
                    onClick = onAnswer,
                    variant = ButtonVariant.SUCCESS,
                    size = ButtonSize.LARGE,
                    modifier = Modifier.weight(1f),
                )
            }

            LiveCallStatus.Connecting,
            LiveCallStatus.InCall,
            -> HAFilledButton(
                text = stringResource(commonR.string.live_call_hang_up),
                onClick = onHangUp,
                variant = ButtonVariant.DANGER,
                size = ButtonSize.LARGE,
                modifier = Modifier.weight(1f),
            )

            LiveCallStatus.NoCall,
            is LiveCallStatus.Ended,
            -> Unit
        }
    }
}

@Preview
@Composable
private fun LiveCallRingingPreview() {
    HAThemeForPreview {
        LiveCallContent(uiState = LiveCallUiState(LiveCallStatus.Ringing), onAnswer = {}, onHangUp = {})
    }
}

@Preview
@Composable
private fun LiveCallInCallPreview() {
    HAThemeForPreview {
        LiveCallContent(
            uiState = LiveCallUiState(
                status = LiveCallStatus.InCall,
                messages = listOf(
                    LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "You left the garage door open."),
                    LiveCallTranscriptMessage(LiveCallSpeaker.User, "Please close it."),
                ),
            ),
            onAnswer = {},
            onHangUp = {},
        )
    }
}
