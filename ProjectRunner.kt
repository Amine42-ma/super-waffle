package com.amine.app.engine

import com.amine.app.ai.AiClient
import com.amine.app.ai.AiRequest
import com.amine.app.ai.ApiException
import com.amine.app.ai.CodeExtractor
import com.amine.app.ai.ErrorKind
import com.amine.app.ai.Prompts
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.StepState
import com.amine.app.data.model.StepStatus
import com.amine.app.data.model.firstPendingIndex
import com.amine.app.data.model.forProject
import com.amine.app.data.model.withStep
import com.amine.app.data.project.ProjectRepository
import com.amine.app.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** الحالة الحية للتنفيذ الجاري (غير محفوظة على القرص). */
data class LiveRun(
    val projectId: String? = null,
    val running: Boolean = false,
    val stepIndex: Int = -1,
    val receivedChars: Int = 0,
    val attempt: Int = 1
)

/**
 * وحدة المنفذ المتسلسل (AI Executor):
 * تنفذ الخطوات واحدة تلو الأخرى؛ لكل خطوة ترسل (البرومبت + الكود الحالي) وتحفظ النسخة v{n}.html.
 * تعمل في نطاق التطبيق فلا تتوقف عند مغادرة الشاشة. وتُحفظ الحالة بعد كل خطوة،
 * لذلك "المتابعة" تكمل من أول خطوة غير مكتملة بالمفتاح الجديد دون فقدان أي كود.
 */
class ProjectRunner(
    private val scope: CoroutineScope,
    private val projects: ProjectRepository,
    private val settingsRepo: SettingsRepository,
    private val client: AiClient,
    private val events: com.amine.app.data.EventLog,
    private val onStart: (String) -> Unit
) {

    private val _live = MutableStateFlow(LiveRun())
    val live: StateFlow<LiveRun> = _live.asStateFlow()

    @Volatile
    private var job: Job? = null

    /** يبدأ أو يتابع المشروع من أول خطوة غير مكتملة. يرجع false إن كان مشروع آخر قيد التنفيذ. */
    fun launch(
        projectId: String,
        prepare: (ProjectState) -> ProjectState = { it }
    ): Boolean {
        if (job?.isActive == true) return false
        _live.value = LiveRun(projectId = projectId, running = true)
        val newJob = scope.launch { execute(projectId, prepare) }
        job = newJob
        events.setRunning(projectId)
        onStart(projectId)
        newJob.invokeOnCompletion {
            if (job === newJob) {
                _live.value = LiveRun()
                events.setRunning(null)
            }
        }
        return true
    }

    /** يضيف خطوة (اقتراح أو إصلاح) قبل أول خطوة غير مكتملة وينفذها مباشرة. */
    fun addAndRun(projectId: String, title: String, prompt: String, clearSuggestions: Boolean = false) =
        launch(projectId) { s ->
            val at = s.firstPendingIndex().let { if (it < 0) s.steps.size else it }
            val step = StepState(id = (s.steps.maxOfOrNull { it.id } ?: 0) + 1, title = title, prompt = prompt)
            s.copy(
                steps = s.steps.toMutableList().apply { add(at, step) },
                suggestions = if (clearSuggestions) emptyList() else s.suggestions,
                proposal = if (clearSuggestions) null else s.proposal
            )
        }

    /** يوقف الخطوة الجارية إن وجدت، ينفذ الطلب الموافق عليه، ثم يكمل الخطة. */
    fun interruptAndRun(projectId: String, title: String, prompt: String) {
        val current = job
        scope.launch {
            if (current?.isActive == true && _live.value.projectId == projectId) current.cancelAndJoin()
            addAndRun(projectId, title, prompt, clearSuggestions = true)
        }
    }

    /** يحفظ تقدم التنفيذ دون الكتابة فوق مقترح ينتظر الموافقة أُضيف أثناء العمل. */
    private suspend fun persist(state: ProjectState) =
        projects.update(state.id) { state.copy(proposal = it.proposal) }

    fun stop() {
        job?.cancel()
    }

    private suspend fun execute(projectId: String, prepare: (ProjectState) -> ProjectState) {
        try {
            var state = projects.get(projectId) ?: return
            state = prepare(state).copy(lastError = null, lastErrorKind = null)
            projects.save(state)
            while (true) {
                val index = state.firstPendingIndex()
                if (index < 0) break
                state = runStep(state, index)
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { recordStop(projectId, null, null) }
            throw e
        } catch (e: ApiException) {
            recordStop(projectId, e.message, e.kind)
        } catch (e: Exception) {
            recordStop(projectId, "خطأ غير متوقع: ${e.message ?: e.javaClass.simpleName}", ErrorKind.UNKNOWN)
        }
    }

    private suspend fun runStep(initial: ProjectState, index: Int): ProjectState {
        var state = initial
        val step = state.steps[index]
        val previousCode = projects.latestCode(state).orEmpty()
        var feedback: String? = null
        var lastProblem = ""

        for (attempt in 1..MAX_ATTEMPTS) {
            state = state.withStep(index) {
                it.copy(status = StepStatus.RUNNING, error = null, attempts = it.attempts + 1)
            }.copy(updatedAt = System.currentTimeMillis())
            persist(state)
            _live.value = LiveRun(
                projectId = state.id,
                running = true,
                stepIndex = index,
                attempt = attempt
            )

            if (attempt == 1) {
                events.add(
                    state.id,
                    "🤖 بدأ تنفيذ الخطوة ${index + 1}: ${step.title}",
                    "بدأت العمل على الخطوة ${ORDINALS.getOrNull(index) ?: (index + 1)}"
                )
            }

            // نقرأ الإعدادات في كل محاولة، فإذا غيّر المستخدم المفتاح يُستخدم الجديد.
            val settings = settingsRepo.current().forProject(state)
            if (!settings.isConfigured) {
                throw ApiException(
                    ErrorKind.NOT_CONFIGURED,
                    "أدخل مفتاح API واسم النموذج والرابط في شاشة الإعدادات ثم تابع."
                )
            }

            var received = 0
            var reported = 0
            val response = client.complete(
                settings,
                AiRequest(
                    system = Prompts.EXECUTOR_SYSTEM,
                    user = Prompts.executorUser(
                        stepNumber = index + 1,
                        totalSteps = state.steps.size,
                        title = step.title,
                        prompt = step.prompt,
                        currentCode = previousCode,
                        feedback = feedback
                    ),
                    maxTokens = settings.maxTokens
                )
            ) { delta ->
                received += delta.length
                if (received - reported >= REPORT_EVERY_CHARS) {
                    reported = received
                    _live.update { it.copy(receivedChars = received) }
                }
            }

            if (response.truncated) {
                throw ApiException(
                    ErrorKind.TRUNCATED,
                    "انقطع الرد لأنه بلغ الحد الأقصى من التوكنز قبل اكتمال الملف. " +
                        "ارفع \"الحد الأقصى للتوكنز\" من الإعدادات ثم اضغط متابعة."
                )
            }

            val html = CodeExtractor.extractHtml(response.text)
            if (html == null && "NEEDS_USER:" in response.text) {
                throw ApiException(
                    ErrorKind.NEEDS_USER,
                    response.text.substringAfter("NEEDS_USER:").trim().trim('`').trim()
                )
            }
            val problem: String? = when {
                html == null ->
                    "ردّك السابق لم يحتوِ على ملف HTML كامل ينتهي بـ </html>. أعد الملف كاملاً."
                previousCode.isNotEmpty() && html.length < previousCode.length * MIN_GROWTH_RATIO ->
                    "ردّك السابق كان أقصر بكثير من الكود الحالي، أي أنه حذف ميزات موجودة. " +
                        "أعد الكود الحالي كاملاً دون حذف أي شيء مع إضافة ميزة هذه الخطوة فقط."
                else -> null
            }

            if (html != null && problem == null) {
                val fileName = projects.nextVersionName(state.id)
                projects.writeVersion(state.id, fileName, html)
                state = state.withStep(index) {
                    it.copy(status = StepStatus.DONE, versionFile = fileName, error = null)
                }.copy(updatedAt = System.currentTimeMillis(), activeVersion = fileName)
                persist(state)
                events.add(
                    state.id,
                    "🤖 حُفظت نسخة جديدة: $fileName",
                    if (state.firstPendingIndex() < 0) "اكتمل البناء." else null
                )
                return state
            }
            lastProblem = problem ?: "رد غير صالح."
            feedback = lastProblem
        }
        throw ApiException(
            ErrorKind.INVALID_OUTPUT,
            "فشلت الخطوة ${index + 1} بعد $MAX_ATTEMPTS محاولات: $lastProblem"
        )
    }

    /** يسجل سبب التوقف: خطأ (الخطوة FAILED) أو إيقاف يدوي (الخطوة ترجع PENDING). */
    private suspend fun recordStop(projectId: String, message: String?, kind: ErrorKind?) {
        val state = projects.get(projectId) ?: return
        val updated = state.copy(
            steps = state.steps.map { s ->
                if (s.status != StepStatus.RUNNING) s
                else if (message != null) s.copy(status = StepStatus.FAILED, error = message)
                else s.copy(status = StepStatus.PENDING, error = null)
            },
            lastError = message,
            lastErrorKind = kind?.name,
            updatedAt = System.currentTimeMillis()
        )
        projects.save(updated)
        events.add(
            projectId,
            if (message == null) "👤 أُوقفت الجلسة" else "⚠️ بانتظار تدخلك: $message",
            if (kind == null) "توقف التنفيذ."
            else "توقف التنفيذ وأحتاج تدخلك. " + if (kind == ErrorKind.NEEDS_USER) message else userAction(kind)
        )
    }

    private companion object {
        const val MAX_ATTEMPTS = 2
        val ORDINALS = listOf(
            "الأولى", "الثانية", "الثالثة", "الرابعة", "الخامسة",
            "السادسة", "السابعة", "الثامنة", "التاسعة", "العاشرة"
        )
        const val REPORT_EVERY_CHARS = 200
        /** الكود الجديد يجب ألا يقل عن 90% من طول الكود السابق (وإلا يُعتبر حذفاً لميزات). */
        const val MIN_GROWTH_RATIO = 0.9
    }
}
