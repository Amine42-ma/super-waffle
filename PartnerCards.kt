package com.amine.app.ui.monitor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.ProjectState
import com.amine.app.engine.userAction
import com.amine.app.ui.common.toErrorKind
import com.amine.app.voice.MicButton

@Composable
fun NeedsActionCard(
    viewModel: MonitorViewModel,
    ui: MonitorUi,
    project: ProjectState,
    onOpenSettings: () -> Unit
) {
    if (ui.status != RunStatus.NEEDS_ACTION) return
    var note by rememberSaveable { mutableStateOf("") }
    val next = project.steps.getOrNull(ui.currentIndex)

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("✋ بانتظار تدخلك", style = MaterialTheme.typography.titleMedium)
            Text("المطلوب الآن: ${userAction(project.lastErrorKind.toErrorKind())}")
            Text("بعدها أستأنف: الخطوة ${ui.currentIndex + 1} — ${next?.title.orEmpty()}")
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("ملاحظة لأمين (اختياري)") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { viewModel.resume(note.trim()); note = "" },
                enabled = ui.apiConfigured && !ui.otherProjectRunning,
                modifier = Modifier.fillMaxWidth()
            ) { Text("لقد نفذتُ المطلوب — أكمل الآن") }
            TextButton(onClick = onOpenSettings) { Text("فتح الإعدادات") }
        }
    }
}

@Composable
fun CommandBox(viewModel: MonitorViewModel) {
    val busy by viewModel.commandBusy.collectAsStateWithLifecycle()
    val reply by viewModel.commandReply.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("أمر أو طلب في أي لحظة", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("غيّر لون اللاعب · توقف · أكمل · ساعدني") },
                modifier = Modifier.fillMaxWidth()
            )
            MicButton { text = "$text $it".trim() }
            Button(
                onClick = { viewModel.command(text.trim()) { text = "" } },
                enabled = !busy && text.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("إرسال") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            reply?.let { Text(it) }
        }
    }
}
