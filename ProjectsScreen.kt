package com.amine.app.ui.projects

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.doneCount
import com.amine.app.di.AppContainer
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(container: AppContainer, onBack: () -> Unit, onOpenProject: (String) -> Unit) {
    val repo = container.projectRepository
    val projects by repo.projects.collectAsStateWithLifecycle()
    val live by container.runner.live.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<ProjectState?>(null) }
    var deleting by remember { mutableStateOf<ProjectState?>(null) }

    // نطاق التطبيق حتى لا تنقطع العملية عند مغادرة الشاشة.
    val scope = container.appScope

    editing?.let { p ->
        SettingsDialog(p, onDismiss = { editing = null }) { name, model, test, fix ->
            scope.launch {
                repo.update(p.id) {
                    it.copy(
                        name = name.ifBlank { it.name },
                        model = model.trim(),
                        autoTest = test,
                        autoFix = fix,
                        autoFixes = 0
                    )
                }
            }
            editing = null
        }
    }

    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("حذف المشروع؟") },
            text = { Text("سيُحذف «${p.name}» وكل نسخه نهائياً.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repo.delete(p.id) }
                    deleting = null
                }) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("إلغاء") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("مشاريعي (${projects.size})") },
                navigationIcon = { TextButton(onClick = onBack) { Text("رجوع") } }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(projects, key = { it.id }) { p ->
                val running = live.running && live.projectId == p.id
                val versions = remember(p.updatedAt) { repo.versions(p.id).size }
                val kind = if (p.kind == "game") "لعبة" else "موقع"
                Card(onClick = { onOpenProject(p.id) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "$kind · الخطوات ${p.doneCount()}/${p.steps.size} · النسخ $versions" +
                                if (running) " · قيد التنفيذ" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row {
                            TextButton(
                                enabled = !running,
                                onClick = { scope.launch { repo.duplicate(p.id) } }
                            ) { Text("نسخ") }
                            TextButton(enabled = !running, onClick = { editing = p }) { Text("إعدادات") }
                            TextButton(enabled = !running, onClick = { deleting = p }) { Text("حذف") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDialog(
    project: ProjectState,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean, Boolean) -> Unit
) {
    var name by remember { mutableStateOf(project.name) }
    var model by remember { mutableStateOf(project.model) }
    var test by remember { mutableStateOf(project.autoTest) }
    var fix by remember { mutableStateOf(project.autoFix) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إعدادات المشروع") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("الاسم") })
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("نموذج خاص (اختياري)") },
                    singleLine = true
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("اختبار تلقائي", Modifier.weight(1f))
                    Switch(checked = test, onCheckedChange = { test = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("إصلاح الأخطاء تلقائياً", Modifier.weight(1f))
                    Switch(checked = fix, onCheckedChange = { fix = it })
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, model, test, fix) }) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
