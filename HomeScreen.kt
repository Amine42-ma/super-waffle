package com.amine.app.ui.home

import com.amine.app.voice.MuteButton
import com.amine.app.ui.common.EventsCard
import com.amine.app.voice.MicButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.doneCount
import com.amine.app.ui.common.kindLabel

private val SUGGESTIONS = listOf(
    "لعبة دبابات 2D",
    "موقع متجر إلكتروني",
    "لعبة ثعبان كلاسيكية",
    "موقع سيرة ذاتية"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenSettings: () -> Unit,
    onOpenProjects: () -> Unit,
    onOpenProject: (String) -> Unit
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val live by viewModel.live.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<ProjectState?>(null) }

    pendingDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("حذف المشروع؟") },
            text = { Text("سيتم حذف «${project.name}» وكل نسخه المحفوظة نهائياً.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(project.id)
                    pendingDelete = null
                }) { Text("حذف") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") }
            }
        )
    }

    val configured = settings?.isConfigured
    val canPlan = configured == true && !ui.planning && ui.description.trim().length >= 5

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("أمين", fontWeight = FontWeight.Bold) },
                actions = {
                    MuteButton()
                    TextButton(onClick = onOpenProjects) { Text("المشاريع") }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "الإعدادات")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (configured == false) {
                item { SetupWarning(onOpenSettings) }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("ماذا تريد أن نبني؟", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = ui.description,
                            onValueChange = viewModel::onDescription,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                            enabled = !ui.planning,
                            placeholder = { Text("مثال: اصنع لعبة دبابات 2D") }
                        )
                        MicButton(enabled = !ui.planning) {
                            viewModel.onDescription("${ui.description} $it".trim())
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SUGGESTIONS.forEach { suggestion ->
                                SuggestionChip(
                                    onClick = { viewModel.onDescription(suggestion) },
                                    label = { Text(suggestion) },
                                    enabled = !ui.planning
                                )
                            }
                        }
                        ui.error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (ui.planning) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("المخطط الذكي يكتب الخطة…", modifier = Modifier.weight(1f))
                                TextButton(onClick = viewModel::cancelPlanning) { Text("إلغاء") }
                            }
                        } else {
                            Button(
                                onClick = { viewModel.createPlan(onOpenProject) },
                                enabled = canPlan,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("إنشاء الخطة") }
                        }
                    }
                }
            }

            item { EventsCard() }

            if (projects.isNotEmpty()) {
                item { Text("مشاريعي", style = MaterialTheme.typography.titleMedium) }
                items(projects, key = { it.id }) { project ->
                    val isRunning = live.running && live.projectId == project.id
                    ProjectCard(
                        project = project,
                        isRunning = isRunning,
                        onOpen = { onOpenProject(project.id) },
                        onDelete = { pendingDelete = project }
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupWarning(onOpenSettings: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("أدخل مفتاح API أولاً", fontWeight = FontWeight.Bold)
            }
            Text("لن يستطيع أمين التخطيط أو البرمجة قبل ضبط المفتاح واسم النموذج والرابط.")
            FilledTonalButton(onClick = onOpenSettings) { Text("فتح الإعدادات") }
        }
    }
}

@Composable
private fun ProjectCard(
    project: ProjectState,
    isRunning: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val done = project.doneCount()
    val total = project.steps.size
    val status = when {
        isRunning -> "جاري البرمجة…"
        done == total -> "اكتمل"
        done == 0 && project.lastError == null -> "لم يبدأ"
        else -> "متوقف عند الخطوة ${done + 1}"
    }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${kindLabel(project.kind)} · $done/$total · $status",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            IconButton(onClick = onDelete, enabled = !isRunning) {
                Icon(Icons.Default.Delete, contentDescription = "حذف")
            }
        }
    }
}
