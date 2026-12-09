package com.amine.app.ui.monitor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.ProjectState
import com.amine.app.voice.MicButton

@Composable
fun ApprovalCard(viewModel: MonitorViewModel, ui: MonitorUi, project: ProjectState) {
    val proposal = project.proposal ?: return
    var editing by remember(proposal) { mutableStateOf(false) }
    var text by remember(proposal) { mutableStateOf(proposal.prompt) }
    val ready = ui.apiConfigured && !ui.otherProjectRunning

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("موافقتك مطلوبة: ${proposal.title}", style = MaterialTheme.typography.titleMedium)
            Text("ماذا سيغيّر؟ ${proposal.what.ifBlank { proposal.prompt }}")
            Text("لماذا؟ ${proposal.why.ifBlank { "لتطوير تجربة المستخدم في المشروع." }}")
            if (editing) {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth())
                MicButton { text = "$text $it".trim() }
            }
            if (ui.status == RunStatus.RUNNING) {
                Text("بموافقتك أوقف الخطوة الجارية، أنفذ هذا، ثم أكمل الخطة.")
            }
            Button(
                onClick = { viewModel.approve(text) },
                enabled = ready && text.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("موافق — نفّذ الآن") }
            Row {
                TextButton(onClick = { editing = !editing }) { Text("تعديل الطلب") }
                TextButton(onClick = viewModel::skip) { Text("تخطي") }
            }
        }
    }
}

@Composable
fun EnhancerButtons(viewModel: MonitorViewModel, ui: MonitorUi) {
    val loading by viewModel.enhancing.collectAsStateWithLifecycle()
    val error by viewModel.enhanceError.collectAsStateWithLifecycle()
    val ready = !loading && ui.apiConfigured && !ui.otherProjectRunning

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("ترقية ذكاء اللعبة", style = MaterialTheme.typography.titleSmall)
        FilledTonalButton(
            onClick = {
                viewModel.enhance(
                    "ذكاء الأعداء: تتبع اللاعب، تفادي العوائق، ومستويات صعوبة متدرجة. " +
                        "إن لم يكن في اللعبة أعداء فاقترح خصماً أو تحدياً ذكياً مناسباً لنوعها."
                )
            },
            enabled = ready,
            modifier = Modifier.fillMaxWidth()
        ) { Text("ذكاء الأعداء والصعوبة") }
        FilledTonalButton(
            onClick = {
                viewModel.enhance(
                    "فيزياء وتصادمات دقيقة، مؤثرات جزيئات وانفجارات واهتزاز شاشة، " +
                        "وحفظ أعلى نتيجة (High Score) في localStorage."
                )
            },
            enabled = ready,
            modifier = Modifier.fillMaxWidth()
        ) { Text("الفيزياء والمؤثرات وأعلى نتيجة") }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
