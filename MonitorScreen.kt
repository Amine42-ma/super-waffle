package com.amine.app.ui.monitor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.ai.ErrorKind
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.StepState
import com.amine.app.data.model.StepStatus
import com.amine.app.data.model.doneCount
import com.amine.app.data.model.latestVersionFile
import com.amine.app.ui.common.toErrorKind
import com.amine.app.voice.MuteButton
import com.amine.app.ui.common.EventsCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorScreen(
    viewModel: MonitorViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onPreview: () -> Unit
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val running = ui.status == RunStatus.RUNNING

    // إبقاء الشاشة مضاءة أثناء البرمجة حتى لا يتوقف النظام عن الاتصال.
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    val project = ui.project

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(project?.name ?: "المشروع", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = {
                    MuteButton()
                    if (project?.latestVersionFile() != null) {
                        IconButton(onClick = { viewModel.shareLatest(context) }) {
                            Icon(Icons.Default.Share, contentDescription = "مشاركة آخر نسخة")
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "الإعدادات")
                    }
                }
            )
        }
    ) { padding ->
        if (project == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!ui.loaded) CircularProgressIndicator() else Text("المشروع غير موجود")
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { StatusCard(ui, project) }
                item { NeedsActionCard(viewModel, ui, project, onOpenSettings) }
                item { ApprovalCard(viewModel, ui, project) }
                item { CommandBox(viewModel) }
                item { CompletionCard(viewModel, ui, project, onPreview) }
                item { EventsCard(project.id) }
                item { PromptCard(ui, project) }
                item {
                    Controls(
                        ui = ui,
                        onStart = viewModel::start,
                        onStop = viewModel::stop,
                        onOpenSettings = onOpenSettings
                    )
                }
                item { Text("خطوات المشروع", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(project.steps, key = { _, s -> s.id }) { index, step ->
                    StepRow(index, step, isCurrent = index == ui.currentIndex)
                }
            }
        }
    }
}

private fun statusLabel(ui: MonitorUi, errorKind: ErrorKind?): String = when (ui.status) {
    RunStatus.NOT_STARTED -> "لم يبدأ بعد"
    RunStatus.RUNNING -> "جاري البرمجة"
    RunStatus.COMPLETED -> "اكتمل البناء الأساسي"
    RunStatus.STOPPED, RunStatus.NEEDS_ACTION -> when (errorKind) {
        ErrorKind.NEEDS_USER -> "بانتظار تدخلك"
        null -> "متوقف"
        ErrorKind.QUOTA -> "توقف بسبب انتهاء الرصيد"
        ErrorKind.AUTH -> "توقف بسبب مشكلة في المفتاح"
        else -> "توقف بسبب خطأ في الـ API"
    }
}

@Composable
private fun StatusCard(ui: MonitorUi, project: ProjectState) {
    val total = project.steps.size
    val done = project.doneCount()
    val current = project.steps.getOrNull(ui.currentIndex)
    val errorKind = project.lastErrorKind.toErrorKind()
    val isError = ui.status == RunStatus.NEEDS_ACTION
    val needsKey = errorKind == ErrorKind.AUTH || errorKind == ErrorKind.QUOTA || errorKind == ErrorKind.RATE_LIMIT

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.status == RunStatus.RUNNING) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    statusLabel(ui, errorKind),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            if (current != null) {
                Text("الخطوة ${ui.currentIndex + 1} من $total: ${current.title}")
            }

            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                modifier = Modifier.fillMaxWidth()
            )
            Text("المنجز: $done / $total", style = MaterialTheme.typography.bodySmall)

            if (ui.status == RunStatus.RUNNING) {
                val attemptText = if (ui.attempt > 1) " (المحاولة ${ui.attempt})" else ""
                Text(
                    "جاري استلام الكود من النموذج… ${ui.receivedChars} حرفاً$attemptText",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (isError) {
                Text(project.lastError.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                if (needsKey) {
                    Text(
                        "غيّر مفتاح الـ API من الإعدادات ثم اضغط «متابعة» — سيكمل من نفس الخطوة دون فقدان الكود السابق.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (ui.status == RunStatus.STOPPED) {
                Text(
                    "التنفيذ متوقف (إيقاف يدوي أو إغلاق التطبيق). اضغط «متابعة» للإكمال من الخطوة ${ui.currentIndex + 1}.",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (ui.status == RunStatus.COMPLETED) {
                Text("آخر نسخة: ${project.latestVersionFile().orEmpty()}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PromptCard(ui: MonitorUi, project: ProjectState) {
    val step = project.steps.getOrNull(ui.currentIndex) ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "البرومبت المُرسل للتنفيذ (الخطوة ${ui.currentIndex + 1})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            SelectionContainer {
                Text(step.prompt, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Controls(
    ui: MonitorUi,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ui.status == RunStatus.RUNNING) {
            Button(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) { Text("إيقاف") }
        } else {
            val ready = ui.apiConfigured && !ui.otherProjectRunning
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onStart,
                    enabled = ready && ui.status == RunStatus.NOT_STARTED,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("بدء")
                }
                FilledTonalButton(
                    onClick = onStart,
                    enabled = ready && ui.status == RunStatus.STOPPED,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("متابعة من آخر نقطة")
                }
            }
            if (!ui.apiConfigured) {
                Text(
                    "أدخل مفتاح API أولاً.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onOpenSettings) { Text("فتح الإعدادات") }
            }
            if (ui.otherProjectRunning) {
                Text(
                    "هناك مشروع آخر قيد التنفيذ حالياً. أوقفه أو انتظر انتهاءه.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun StepRow(index: Int, step: StepState, isCurrent: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val glyph: String
    val label: String
    when (step.status) {
        StepStatus.DONE -> { glyph = "✓"; label = "تمت" }
        StepStatus.RUNNING -> { glyph = "…"; label = "جاري البرمجة" }
        StepStatus.FAILED -> { glyph = "!"; label = "فشلت / توقفت" }
        StepStatus.PENDING -> { glyph = "${index + 1}"; label = "بانتظار الدور" }
    }
    val versionText = step.versionFile?.let { " · $it" } ?: ""
    val badgeColor = when (step.status) {
        StepStatus.DONE -> MaterialTheme.colorScheme.primary
        StepStatus.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }

    Card(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(28.dp).clip(CircleShape).background(badgeColor),
                    contentAlignment = Alignment.Center
                ) {
                    Text(glyph, color = MaterialTheme.colorScheme.surface, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(step.title, fontWeight = FontWeight.Bold)
                    Text("$label$versionText", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (expanded) {
                Spacer(Modifier.size(8.dp))
                Text(step.prompt, style = MaterialTheme.typography.bodyMedium)
                step.error?.let {
                    Spacer(Modifier.size(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
