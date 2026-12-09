package com.amine.app.data.project

import android.content.Context
import com.amine.app.data.model.PlanDto
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.StepState
import com.amine.app.data.model.StepStatus
import com.amine.app.data.model.latestVersionFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * تخزين المشاريع محلياً:
 *   files/projects/<id>/project.json   ← حالة المشروع وخطواته
 *   files/projects/<id>/v1.html ...    ← النسخ المرقمة (نسخة لكل خطوة)
 */
class ProjectRepository(context: Context) {

    private val root = File(context.applicationContext.filesDir, "projects")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _projects = MutableStateFlow<List<ProjectState>>(emptyList())
    val projects: StateFlow<List<ProjectState>> = _projects.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    suspend fun loadAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            root.mkdirs()
            val list = root.listFiles().orEmpty()
                .filter { it.isDirectory }
                .mapNotNull { readState(File(it, STATE_FILE)) }
                .map { normalize(it) }
                .sortedByDescending { it.updatedAt }
            _projects.value = list
            _loaded.value = true
        }
    }

    suspend fun get(id: String): ProjectState? {
        _loaded.first { it }
        return _projects.value.firstOrNull { it.id == id }
    }

    suspend fun create(description: String, plan: PlanDto): ProjectState {
        val now = System.currentTimeMillis()
        val state = ProjectState(
            id = UUID.randomUUID().toString().replace("-", "").take(12),
            name = plan.projectName.trim().ifBlank { description.trim().take(40) },
            kind = plan.projectType.trim().lowercase().ifBlank { "web" },
            description = description.trim(),
            steps = plan.steps.mapIndexed { i, s ->
                StepState(id = i + 1, title = s.title.trim(), prompt = s.prompt.trim())
            },
            createdAt = now,
            updatedAt = now
        )
        save(state)
        return state
    }

    suspend fun save(state: ProjectState) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = File(root, state.id).apply { mkdirs() }
            writeAtomically(File(dir, STATE_FILE), json.encodeToString(state))
            _projects.update { old ->
                (old.filter { it.id != state.id } + state).sortedByDescending { it.updatedAt }
            }
        }
    }

    /** قراءة وتعديل وحفظ دون تعارض بين العمليات المتزامنة. */
    suspend fun update(id: String, transform: (ProjectState) -> ProjectState): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val old = _projects.value.firstOrNull { it.id == id } ?: return@withLock
            val state = transform(old)
            writeAtomically(File(File(root, id), STATE_FILE), json.encodeToString(state))
            _projects.update { list -> list.map { if (it.id == id) state else it } }
        }
    }

    /** نسخ مشروع بكل نسخه وخطواته. */
    suspend fun duplicate(id: String) {
        val source = get(id) ?: return
        val newId = UUID.randomUUID().toString().replace("-", "").take(12)
        withContext(Dispatchers.IO) { File(root, id).copyRecursively(File(root, newId)) }
        val now = System.currentTimeMillis()
        save(normalize(source).copy(id = newId, name = "${source.name} (نسخة)", createdAt = now, updatedAt = now))
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            File(root, id).deleteRecursively()
            _projects.update { old -> old.filter { it.id != id } }
        }
    }

    suspend fun writeVersion(projectId: String, fileName: String, content: String) =
        withContext(Dispatchers.IO) {
            val dir = File(root, projectId).apply { mkdirs() }
            writeAtomically(File(dir, fileName), content)
        }

    /** آخر كود محفوظ للمشروع (آخر خطوة مكتملة)، أو null إن لم تكتمل أي خطوة. */
    suspend fun latestCode(state: ProjectState): String? = withContext(Dispatchers.IO) {
        val name = state.latestVersionFile() ?: return@withContext null
        File(File(root, state.id), name).readText()
    }

    fun versionFile(projectId: String, fileName: String): File =
        File(File(root, projectId), fileName)

    /** كل النسخ المحفوظة مرتبة رقمياً: v1.html, v2.html ... */
    fun versions(projectId: String): List<String> =
        File(root, projectId).list().orEmpty()
            .filter { it.matches(Regex("v\\d+\\.html")) }
            .sortedBy { versionNumber(it) }

    fun nextVersionName(projectId: String): String =
        "v${(versions(projectId).lastOrNull()?.let(::versionNumber) ?: 0) + 1}.html"

    private fun versionNumber(name: String): Int = name.drop(1).substringBefore('.').toInt()

    private fun readState(file: File): ProjectState? =
        runCatching { json.decodeFromString<ProjectState>(file.readText()) }.getOrNull()

    /** أي خطوة كانت "جاري التنفيذ" عند إغلاق التطبيق تعود إلى الانتظار. */
    private fun normalize(state: ProjectState): ProjectState =
        state.copy(steps = state.steps.map {
            if (it.status == StepStatus.RUNNING) it.copy(status = StepStatus.PENDING) else it
        })

    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private companion object {
        const val STATE_FILE = "project.json"
    }
}
