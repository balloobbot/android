package io.homeassistant.companion.android.livecall

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Bluetooth
import io.github.timoptr.mdiicons.generated.Check
import io.github.timoptr.mdiicons.generated.Headphones
import io.github.timoptr.mdiicons.generated.Microphone
import io.github.timoptr.mdiicons.generated.MicrophoneOff
import io.github.timoptr.mdiicons.generated.Phone
import io.github.timoptr.mdiicons.generated.PhoneHangup
import io.github.timoptr.mdiicons.generated.PhoneInTalk
import io.github.timoptr.mdiicons.generated.VolumeHigh
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAModalBottomSheet
import io.homeassistant.companion.android.common.compose.composable.rememberHAModalBottomSheetState
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme

private val CALL_BUTTON_SIZE = 72.dp
private val TOGGLE_BUTTON_SIZE = 64.dp

/** Decline and Answer of a call that rings. */
@Composable
internal fun RingingActions(onDecline: () -> Unit, onAnswer: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        CallButton(
            icon = Mdi.PhoneHangup.rememberImageVector(),
            label = stringResource(commonR.string.live_call_decline),
            containerColor = LocalHAColorScheme.current.colorFillDangerLoudResting,
            contentColor = LocalHAColorScheme.current.colorOnDangerLoud,
            onClick = onDecline,
        )
        CallButton(
            icon = Mdi.Phone.rememberImageVector(),
            label = stringResource(commonR.string.live_call_answer),
            containerColor = LocalHAColorScheme.current.colorFillSuccessLoudResting,
            contentColor = LocalHAColorScheme.current.colorOnSuccessLoud,
            onClick = onAnswer,
        )
    }
}

/** Mute, the audio output and Hang up of an answered call. */
@Composable
internal fun InCallActions(uiState: LiveCallUiState, actions: LiveCallActions) {
    var showOutputs by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE6),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            InCallToggles(uiState = uiState, actions = actions, onShowOutputs = { showOutputs = true })
        }
        CallButton(
            icon = Mdi.PhoneHangup.rememberImageVector(),
            label = stringResource(commonR.string.live_call_hang_up),
            containerColor = LocalHAColorScheme.current.colorFillDangerLoudResting,
            contentColor = LocalHAColorScheme.current.colorOnDangerLoud,
            onClick = actions.onHangUp,
        )
    }
    val control = uiState.outputControl
    if (showOutputs && control is LiveCallOutputControl.Picker) {
        AudioOutputPicker(
            control = control,
            onSelect = { output ->
                showOutputs = false
                actions.onSelectAudioOutput(output)
            },
            onDismiss = { showOutputs = false },
        )
    }
}

@Composable
private fun RowScope.InCallToggles(uiState: LiveCallUiState, actions: LiveCallActions, onShowOutputs: () -> Unit) {
    ToggleButton(
        icon = if (uiState.muted) Mdi.MicrophoneOff.rememberImageVector() else Mdi.Microphone.rememberImageVector(),
        label = stringResource(commonR.string.live_call_mute),
        checked = uiState.muted,
        onClick = actions.onToggleMute,
    )
    when (val control = uiState.outputControl) {
        is LiveCallOutputControl.SpeakerToggle -> ToggleButton(
            icon = Mdi.VolumeHigh.rememberImageVector(),
            label = stringResource(commonR.string.live_call_speaker),
            checked = control.speakerOn,
            onClick = actions.onToggleSpeaker,
            enabled = control.enabled,
        )

        is LiveCallOutputControl.Picker -> ToggleButton(
            icon = control.current?.type.icon(),
            label = control.current?.label() ?: stringResource(commonR.string.live_call_audio_output),
            // As in the phone app: every output that is not at the ear shows as active
            checked = control.current != null && control.current.type != LiveCallAudioOutputType.Earpiece,
            onClick = onShowOutputs,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioOutputPicker(
    control: LiveCallOutputControl.Picker,
    onSelect: (LiveCallAudioOutput) -> Unit,
    onDismiss: () -> Unit,
) {
    HAModalBottomSheet(
        bottomSheetState = rememberHAModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
    ) {
        Text(
            text = stringResource(commonR.string.live_call_audio_output),
            style = HATextStyle.Headline,
            modifier = Modifier.padding(horizontal = HADimens.SPACE6),
        )
        control.outputs.forEach { output ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onSelect(output) }
                    .padding(horizontal = HADimens.SPACE6, vertical = HADimens.SPACE4),
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(imageVector = output.type.icon(), contentDescription = null)
                Text(text = output.label(), style = HATextStyle.Body, modifier = Modifier.weight(1f))
                if (output == control.current) {
                    Icon(imageVector = Mdi.Check.rememberImageVector(), contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun LiveCallAudioOutputType?.icon(): ImageVector = when (this) {
    LiveCallAudioOutputType.Earpiece -> Mdi.PhoneInTalk
    LiveCallAudioOutputType.Bluetooth -> Mdi.Bluetooth
    LiveCallAudioOutputType.WiredHeadset -> Mdi.Headphones
    LiveCallAudioOutputType.Speaker, LiveCallAudioOutputType.Other, null -> Mdi.VolumeHigh
}.rememberImageVector()

@Composable
@ReadOnlyComposable
private fun LiveCallAudioOutput.label(): String = when (type) {
    LiveCallAudioOutputType.Earpiece -> stringResource(commonR.string.live_call_earpiece)

    LiveCallAudioOutputType.Speaker -> stringResource(commonR.string.live_call_speaker)

    LiveCallAudioOutputType.WiredHeadset -> stringResource(commonR.string.live_call_wired_headset)

    // The system gives the name of the Bluetooth device
    LiveCallAudioOutputType.Bluetooth -> name.ifBlank { stringResource(commonR.string.live_call_bluetooth) }

    LiveCallAudioOutputType.Other -> name.ifBlank { stringResource(commonR.string.live_call_audio_output) }
}

/** A round button with its label below, as on the call screen of the phone app. */
@Composable
private fun CallButton(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    LabeledButton(label = label) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(CALL_BUTTON_SIZE),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
        ) {
            ButtonIcon(icon = icon, label = label, buttonSize = CALL_BUTTON_SIZE)
        }
    }
}

/** A round button that shows a state of the call which the user can switch. */
@Composable
private fun ToggleButton(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    LabeledButton(label = label) {
        FilledIconToggleButton(
            checked = checked,
            onCheckedChange = { onClick() },
            modifier = Modifier.size(TOGGLE_BUTTON_SIZE),
            enabled = enabled,
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                // The loud and the disabled fills show on the surface in the light and the dark theme
                containerColor = LocalHAColorScheme.current.colorFillNeutralLoudResting,
                contentColor = LocalHAColorScheme.current.colorOnNeutralLoud,
                disabledContainerColor = LocalHAColorScheme.current.colorFillDisabledNormalResting,
                disabledContentColor = LocalHAColorScheme.current.colorOnDisabledNormal,
                checkedContainerColor = LocalHAColorScheme.current.colorFillPrimaryLoudResting,
                checkedContentColor = LocalHAColorScheme.current.colorOnPrimaryLoud,
            ),
        ) {
            ButtonIcon(icon = icon, label = label, buttonSize = TOGGLE_BUTTON_SIZE)
        }
    }
}

@Composable
private fun LabeledButton(label: String, button: @Composable () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
    ) {
        button()
        Text(
            text = label,
            style = HATextStyle.BodyMedium,
            color = LocalHAColorScheme.current.colorTextSecondary,
            // The button has the label as its description
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun ButtonIcon(icon: ImageVector, label: String, buttonSize: Dp) {
    Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(buttonSize / 2))
}
