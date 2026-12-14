package io.homeassistant.companion.android.livecall

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.common.compose.theme.HATheme
import kotlinx.coroutines.launch

private const val ACTION_ANSWER = "io.homeassistant.companion.android.livecall.ANSWER"

/** The call screen of the live call: it rings, shows the call in progress, and why it ended. */
@AndroidEntryPoint
class LiveCallActivity : BaseActivity() {

    private val viewModel: LiveCallViewModel by viewModels()

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // A call without microphone is of no use
            if (granted) viewModel.answer() else viewModel.hangUp()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The volume keys change the volume of the call, also before its audio starts
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        setContent {
            HATheme {
                LiveCallScreen(viewModel = viewModel, onAnswer = ::answer)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.closeEvents.collect { finish() }
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == ACTION_ANSWER) answer()
    }

    private fun answer() {
        val canRecord = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (canRecord) viewModel.answer() else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    companion object {
        /** @return the Intent that shows the call screen */
        fun newIntent(context: Context): Intent = Intent(context, LiveCallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** @return the Intent that answers the ringing call and shows the call screen */
        fun newAnswerIntent(context: Context): Intent = newIntent(context).setAction(ACTION_ANSWER)
    }
}
