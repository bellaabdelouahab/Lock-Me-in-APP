package app.lockmein

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.lockmein.core.TaskAnswer
import app.lockmein.core.TaskReason
import app.lockmein.core.TaskWindow
import app.lockmein.ui.LockTheme

/**
 * The reason screen of the task prompt: "Other" under "Not now", and the 2-hour pause. Typed, or spoken with "Speak" (Android's
 * voice input). Leaving it without saving (home, back, the screen going off) puts the prompt back at once: it is not a way out.
 */
class TaskReasonActivity : ComponentActivity() {
    private var saved = false
    private var speaking = false
    private val text = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isOpen = true
        val pause = intent.getStringExtra(MODE) == MODE_PAUSE
        val title = intent.getStringExtra(TITLE).orEmpty()
        val speak = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            speaking = false
            res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { said ->
                text.value = (text.value.trimEnd() + " " + said).trim().take(500)
            }
        }
        setContent {
            LockTheme {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(if (pause) "Pause task prompts for 2 hours (once a day). Why?" else "Not now: why, in your words?", style = MaterialTheme.typography.titleLarge)
                        Text(title, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = text.value, onValueChange = { text.value = it.take(500) },
                            modifier = Modifier.fillMaxWidth(), minLines = 3, label = { Text("Reason") }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = {
                                runCatching {
                                    speaking = true
                                    speak.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
                                }.onFailure { speaking = false }
                            }) { Text("Speak") }
                            Button(onClick = { save(pause) }, enabled = text.value.isNotBlank()) { Text("Save") }
                        }
                    }
                }
            }
        }
    }

    private fun save(pause: Boolean) {
        val reason = text.value.trim()
        if (reason.isEmpty()) return
        saved = if (pause) TaskPrompter.pause(this, reason) else {
            TaskPrompter.answer(this, window(), TaskAnswer.NOT_NOW, TaskReason.OTHER, reason)
            true
        }
        finish()
    }

    private fun window() = TaskWindow(
        intent.getLongExtra(TASK_ID, 0), intent.getStringExtra(TITLE).orEmpty(), null,
        intent.getLongExtra(START_MS, 0), intent.getLongExtra(END_MS, 0), false, false,
    )

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations || speaking) return
        if (!saved) TaskPrompter.reshow(this, intent.getLongExtra(TASK_ID, 0), intent.getLongExtra(START_MS, 0))
        saved = true
        finish()
    }

    override fun onDestroy() {
        isOpen = false
        super.onDestroy()
    }

    companion object {
        const val MODE = "mode"
        const val MODE_OTHER = "other"
        const val MODE_PAUSE = "pause"
        const val TASK_ID = "task_id"
        const val START_MS = "start_ms"
        const val END_MS = "end_ms"
        const val TITLE = "title"

        @Volatile var isOpen = false

        fun open(context: Context, w: TaskWindow, mode: String) {
            context.startActivity(
                Intent(context, TaskReasonActivity::class.java)
                    .putExtra(MODE, mode).putExtra(TASK_ID, w.taskId).putExtra(START_MS, w.startMs).putExtra(END_MS, w.endMs).putExtra(TITLE, w.title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
        }
    }
}
