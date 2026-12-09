package com.amine.app.ui.monitor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.latestVersionFile
import com.amine.app.ui.common.rememberExporter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompletionCard(viewModel: MonitorViewModel, ui: MonitorUi, project: ProjectState, onPreview: () -> Unit) {
    val latest = project.latestVersionFile() ?: return
    val context = LocalContext.current
    val export = rememberExporter()
    val loading by viewModel.suggesting.collectAsStateWithLifecycle()
    val error by viewModel.suggestError.collectAsStateWithLifecycle()
    val completed = ui.status == RunStatus.COMPLETED

    LaunchedEffect(completed, project.suggestions.isEmpty(), ui.apiConfigured) {
        if (completed && project.suggestions.isEmpty() && ui.apiConfigured) viewModel.loadSuggestions()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AutoTestCard(viewModel, ui, project, latest)
        if (completed && project.kind != "website") EnhancerButtons(viewModel, ui)
        Button(onClick = onPreview, modifier = Modifier.fillMaxWidth()) { Text("معاينة اللعبة / الموقع") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { export(viewModel.file(latest), project.name) },
                modifier = Modifier.weight(1f)
            ) { Text("حفظ في التنزيلات") }
            OutlinedButton(
                onClick = { viewModel.shareLatest(context) },
                modifier = Modifier.weight(1f)
            ) { Text("مشاركة") }
        }
        if (completed) {
            Text("اكتمل البناء الأساسي — اقتراحات للتطوير", style = MaterialTheme.typography.titleMedium)
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                project.suggestions.isEmpty() -> {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { viewModel.loadSuggestions(force = true) }) { Text("طلب الاقتراحات") }
                }
                else -> project.suggestions.forEach { s ->
                    OutlinedCard(
                        onClick = { viewModel.propose(s) },
                        enabled = ui.apiConfigured && !ui.otherProjectRunning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(s.title, style = MaterialTheme.typography.titleSmall)
                            Text(s.prompt, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                        }
                    }
                }
            }
        }
    }
}
