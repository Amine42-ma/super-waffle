package com.amine.app.ui.common

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.AmineApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** أحداث مشروع واحد، أو أحدث أحداث كل المشاريع إذا كان [projectId] فارغاً. */
@Composable
fun EventsCard(projectId: String? = null) {
    val container = (LocalContext.current.applicationContext as AmineApp).container
    val events by container.events.events.collectAsStateWithLifecycle()
    val projects by container.projectRepository.projects.collectAsStateWithLifecycle()
    val names = projects.associate { it.id to it.name }
    var all by remember { mutableStateOf(false) }
    val list = events
        .filter { if (projectId == null) it.projectId in names else it.projectId == projectId }
        .take(if (projectId == null) 4 else if (all) 30 else 6)
    if (list.isEmpty()) return
    val format = remember { SimpleDateFormat("d/M HH:mm", Locale.US) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("سجل التعاون", style = MaterialTheme.typography.titleSmall)
            Text("🤖 أمين · ✋ طلب موافقة · 👤 أنت · ⚠️ ينتظرك", style = MaterialTheme.typography.labelSmall)
            list.forEach {
                val prefix = if (projectId == null) "${names[it.projectId]}: " else ""
                Text(
                    "${format.format(Date(it.time))} · $prefix${it.text}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2
                )
            }
            if (projectId != null) {
                TextButton(onClick = { all = !all }) { Text(if (all) "عرض أقل" else "عرض السجل كاملاً") }
            }
        }
    }
}
