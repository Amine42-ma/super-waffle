package com.amine.app.ui.monitor

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.StepStatus
import com.amine.app.data.model.firstPendingIndex
import com.amine.app.data.model.latestVersionFile
import com.amine.app.di.AppContainer
import com.amine.app.data.model.PlanStepDto
import java.io.File
import com.amine.app.service.AppState
import com.amine.app.ai.ErrorKind
import com.amine.app.data.model.withStep
import com.amine.app.engine.isResumeCommand
import com.amine.app.engine.isStopCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class RunStatus { NOT_STARTED, RUNNING, STOPPED, COMPLETED, NEEDS_ACTION }

data class MonitorUi(
    val loaded: Boolean = false,
    val project: ProjectState? = null,
    val status: RunStatus = RunStatus.NOT_STARTED,
    val currentIndex: Int = -1,
    val receivedChars: Int = 0,
    val attempt: Int = 1,
    val otherProjectRunning: Boolean = false,
    val apiConfigured: Boolean = true
)

class MonitorViewModel(
    private val container: AppContainer,
    private val projectId: String
) : ViewModel() {

    val ui: StateFlow<MonitorUi> = combine(
        container.projectRepository.projects,
        container.projectRepository.loaded,
        container.runner.live,
        container.settingsRepository.settings
    ) { projects, loaded, live, settings ->
        val project = projects.firstOrNull { it.id == projectId }
        val runningThis = live.running && live.projectId == projectId
        val status = when {
            project == null -> RunStatus.NOT_STARTED
            runningThis -> RunStatus.RUNNING
            project.firstPendingIndex() == -1 -> RunStatus.COMPLETED
            project.lastError != null -> RunStatus.NEEDS_ACTION
            project.steps.none { it.status == StepStatus.DONE } && project.lastError == null ->
                RunStatus.NOT_STARTED
            else -> RunStatus.STOPPED
        }
        val currentIndex = when {
            project == null -> -1
            runningThis && live.stepIndex >= 0 -> live.stepIndex
            else -> project.firstPendingIndex().let { if (it < 0) project.steps.lastIndex else it }
        }
        MonitorUi(
            loaded = loaded,
            project = project,
            status = status,
            currentIndex = currentIndex,
            receivedChars = if (runningThis) live.receivedChars else 0,
            attempt = if (runningThis) live.attempt else 1,
            otherProjectRunning = live.running && live.projectId != projectId,
            apiConfigured = settings.isConfigured
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MonitorUi())

    /** "بدء" و"متابعة" يستخدمان نفس المنطق: التنفيذ من أول خطوة غير مكتملة. */
    fun start() {
        container.runner.launch(projectId)
    }

    fun stop() {
        container.runner.stop()
    }

    val suggesting = MutableStateFlow(false)
    val suggestError = MutableStateFlow<String?>(null)

    fun loadSuggestions(force: Boolean = false) {
        if (suggesting.value || (!force && suggestError.value != null)) return
        suggesting.value = true
        suggestError.value = null
        viewModelScope.launch {
            try {
                val repo = container.projectRepository
                val list = container.planner.suggest(repo.get(projectId) ?: return@launch)
                                if (container.runner.live.value.projectId != projectId) {
                    repo.update(projectId) { it.copy(suggestions = list) }
                    container.events.add(
                        projectId,
                        "🤖 وصلت ${list.size} اقتراحات للتطوير",
                        "اكتملت الخطوة، وهناك 3 اقتراحات لتطوير المشروع."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                suggestError.value = e.message ?: "تعذر جلب الاقتراحات."
            } finally {
                suggesting.value = false
            }
        }
    }

    val enhancing = MutableStateFlow(false)
    val enhanceError = MutableStateFlow<String?>(null)

    private fun busy() = container.runner.live.value.projectId == projectId

    /** يعرض بطاقة الموافقة بالنص والصوت؛ لا يُنفَّذ شيء قبل موافقة المستخدم. */
    fun propose(proposal: PlanStepDto) {
        viewModelScope.launch {
            container.projectRepository.update(projectId) { it.copy(proposal = proposal) }
            announceProposal(proposal)
        }
    }

    private fun announceProposal(p: PlanStepDto) {
        if (!AppState.visible) {
            container.notifications.alert(projectId, "بانتظار موافقتك", p.title)
        }
        container.events.add(
            projectId,
            "✋ طلبتُ موافقتك: ${p.title}",
            "أحتاج موافقتك. ${p.what.ifBlank { p.title }}. ${p.why}"
        )
    }

    fun enhance(focus: String) {
        if (enhancing.value) return
        enhancing.value = true
        enhanceError.value = null
        viewModelScope.launch {
            try {
                val repo = container.projectRepository
                val project = repo.get(projectId) ?: return@launch
                val code = repo.latestCode(project) ?: return@launch
                propose(container.planner.enhance(project, code, focus))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                enhanceError.value = e.message ?: "تعذر إعداد المقترح."
            } finally {
                enhancing.value = false
            }
        }
    }

    fun approve(prompt: String) {
        val proposal = ui.value.project?.proposal ?: return
        suggestError.value = null
        container.events.add(projectId, "👤 وافقتَ على: ${proposal.title}")
        container.runner.interruptAndRun(projectId, proposal.title, prompt)
    }

    fun skip() {
        container.events.add(projectId, "👤 تخطيتَ المقترح")
        viewModelScope.launch {
            container.projectRepository.update(projectId) { it.copy(proposal = null) }
        }
    }

    /** أخطاء JavaScript تُصلح تلقائياً (مرتين كحد أقصى)، وما عداها يحتاج موافقة. */
    fun onTest(version: String, report: String, errors: List<String>, issues: List<String>) {
        if (busy()) return
        viewModelScope.launch {
            val project = container.projectRepository.get(projectId) ?: return@launch
            val passed = errors.isEmpty() && issues.isEmpty()
            val autoFix = errors.isNotEmpty() && project.autoFix && project.autoFixes < 2 &&
                ui.value.apiConfigured && !ui.value.otherProjectRunning
            val proposal = if (passed || autoFix) null else PlanStepDto(
                title = "معالجة نتيجة الاختبار",
                what = "معالجة: " + (issues + errors.take(3)).joinToString("، "),
                why = "لتعمل بسلاسة وتستجيب للمستخدم دون أعطال.",
                prompt = "نتيجة الاختبار الآلي: " + (issues + errors).joinToString("\n") +
                    "\nعالج السبب بأقل تعديل دون حذف أي ميزة."
            )
            container.projectRepository.update(projectId) {
                it.copy(
                    testedVersion = version,
                    testReport = report,
                    autoFixes = if (passed) 0 else if (autoFix) it.autoFixes + 1 else it.autoFixes,
                    proposal = proposal ?: it.proposal
                )
            }
            container.events.add(
                projectId,
                "🤖 اختبار $version: $report",
                if (passed) "نجح الاختبار." else if (autoFix) "تم اكتشاف خطأ، سيتم إصلاحه تلقائياً." else null
            )
            proposal?.let(::announceProposal)
            if (autoFix) fix(errors)
        }
    }

    fun fix(errors: List<String>) {
        container.runner.addAndRun(
            projectId,
            "إصلاح أخطاء التشغيل",
            "ظهرت أخطاء JavaScript التالية أثناء تشغيل المشروع:\n" +
                errors.joinToString("\n") { "- $it" } +
                "\nأصلح سببها بأقل تعديل ممكن دون حذف أو تغيير أي ميزة تعمل."
        )
    }

    val commandBusy = MutableStateFlow(false)
    val commandReply = MutableStateFlow<String?>(null)

    private fun answer(text: String) {
        commandReply.value = text
        container.events.add(projectId, "🤖 ${text.take(160)}", text.take(200))
    }

    /** أمر حر: «توقف» و«أكمل» يعملان دون API، وغيرهما يفسره الذكاء الاصطناعي. */
    fun command(text: String, onAccepted: () -> Unit) {
        if (commandBusy.value) return
        commandReply.value = null
        container.events.add(projectId, "👤 ${text.take(160)}")
        when {
            isStopCommand(text) -> { stopByCommand(); onAccepted() }
            isResumeCommand(text) -> { resume(); onAccepted() }
            !ui.value.apiConfigured -> answer("أدخل مفتاح API من الإعدادات أولاً.")
            else -> {
                commandBusy.value = true
                viewModelScope.launch {
                    try {
                        val project = container.projectRepository.get(projectId) ?: return@launch
                        val result = container.planner.interpret(project, text)
                        when {
                            result.action == "change" && result.prompt.isNotBlank() -> propose(
                                PlanStepDto(
                                    title = result.title.ifBlank { text.take(40) },
                                    prompt = result.prompt,
                                    what = result.what,
                                    why = result.why
                                )
                            )
                            result.action == "stop" -> stopByCommand()
                            result.action == "resume" -> resume()
                            else -> answer(result.reply.ifBlank { "لم أفهم الطلب، أعد صياغته." })
                        }
                        onAccepted()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        answer(e.message ?: "تعذر تنفيذ الطلب.")
                    } finally {
                        commandBusy.value = false
                    }
                }
            }
        }
    }

    private fun stopByCommand() {
        if (busy()) container.runner.stop() else answer("لا توجد خطوة قيد التنفيذ.")
    }

    /** يستأنف من نفس الخطوة المحفوظة، ويمرر ملاحظة المستخدم للمنفذ. */
    fun resume(note: String = "") {
        val state = ui.value
        val project = state.project ?: return
        if (busy() || state.otherProjectRunning || !state.apiConfigured) {
            answer("لا يمكن المتابعة الآن: تأكد من الإعدادات وأنه لا يوجد تنفيذ جارٍ.")
            return
        }
        if (project.firstPendingIndex() < 0) {
            answer("كل الخطوات مكتملة.")
            return
        }
        val tellModel = note.isNotBlank() || project.lastErrorKind == ErrorKind.NEEDS_USER.name
        container.events.add(projectId, "👤 تدخلتَ وطلبت المتابعة")
        container.runner.launch(projectId) { s ->
            if (!tellModel) s
            else s.withStep(s.firstPendingIndex()) {
                it.copy(prompt = it.prompt + "\n\nملاحظة المستخدم: نفذتُ المطلوب. $note\nأكمل الخطوة.")
            }
        }
    }

    fun runtimeError(version: String, message: String, willAutoFix: Boolean) {
        container.events.add(
            projectId,
            "🤖 اكتُشف خطأ في $version: ${message.take(120)}",
            if (willAutoFix) "تم اكتشاف خطأ، سيتم إصلاحه تلقائياً."
            else "تم اكتشاف خطأ، هل تريد إصلاحه تلقائياً؟"
        )
    }

    fun versions(): List<String> = container.projectRepository.versions(projectId)

    fun file(name: String): File = container.projectRepository.versionFile(projectId, name)

    suspend fun read(name: String): String = withContext(Dispatchers.IO) { file(name).readText() }

    /** استعادة نسخة أقدم: تصبح هي الكود الحالي، ولا يُحذف أي ملف. */
    fun restore(name: String) {
        if (container.runner.live.value.projectId == projectId) return
        viewModelScope.launch {
            val p = container.projectRepository.get(projectId) ?: return@launch
            container.projectRepository.save(
                p.copy(activeVersion = name, testedVersion = name, testReport = null, updatedAt = System.currentTimeMillis())
            )
            container.events.add(projectId, "👤 استعدتَ النسخة $name")
        }
    }

    fun shareLatest(context: Context, version: String? = null) {
        val project = ui.value.project ?: return
        val name = version ?: project.latestVersionFile() ?: return
        val file = container.projectRepository.versionFile(project.id, name)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/html"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "مشاركة الملف"))
    }
}
