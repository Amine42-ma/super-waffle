package com.amine.app.engine

import com.amine.app.ai.AiClient
import com.amine.app.ai.AiRequest
import com.amine.app.ai.ApiException
import com.amine.app.ai.ErrorKind
import com.amine.app.ai.PlanParser
import com.amine.app.ai.Prompts
import com.amine.app.data.model.PlanStepDto
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.forProject
import com.amine.app.data.project.ProjectRepository
import com.amine.app.data.settings.SettingsRepository

/**
 * وحدة المخطط الذكي (AI Planner):
 * يحوّل وصفاً بسيطاً إلى خطة تقنية JSON من 6–8 خطوات صغيرة، ويحفظها كمشروع جديد.
 */
class PlannerEngine(
    private val client: AiClient,
    private val settingsRepo: SettingsRepository,
    private val projects: ProjectRepository
) {

    suspend fun createProject(description: String): ProjectState {
        val settings = settingsRepo.current()
        if (!settings.isConfigured) {
            throw ApiException(
                ErrorKind.NOT_CONFIGURED,
                "أدخل مفتاح API واسم النموذج والرابط في شاشة الإعدادات أولاً."
            )
        }

        var reminder: String? = null
        var failure: ApiException? = null

        for (attempt in 1..MAX_PLAN_ATTEMPTS) {
            val response = client.complete(
                settings,
                AiRequest(
                    system = Prompts.PLANNER_SYSTEM,
                    user = Prompts.plannerUser(description, reminder),
                    maxTokens = minOf(settings.maxTokens, PLAN_MAX_TOKENS)
                )
            )
            if (response.truncated) {
                throw ApiException(
                    ErrorKind.TRUNCATED,
                    "انقطع رد المخطط قبل اكتماله. ارفع الحد الأقصى للتوكنز من الإعدادات."
                )
            }
            try {
                val plan = PlanParser.parse(response.text)
                return projects.create(description, plan)
            } catch (e: ApiException) {
                failure = e
                reminder = "ملاحظة: ردك السابق لم يكن JSON صالحاً. أعد الخطة كاملة كـ JSON فقط بالصيغة المطلوبة، دون أي نص إضافي."
            }
        }
        throw failure ?: ApiException(ErrorKind.UNKNOWN, "تعذر إنشاء الخطة.")
    }

    /** ثلاثة اقتراحات تطوير بعد اكتمال الخطة. */
    suspend fun suggest(project: ProjectState): List<PlanStepDto> {
        val settings = settingsRepo.current().forProject(project)
        val done = project.steps.joinToString("\n") { "- ${it.title}" }
        val response = client.complete(
            settings,
            AiRequest(
                system = Prompts.SUGGEST_SYSTEM,
                user = "وصف المشروع:\n${project.description}\n\nالمنجز:\n$done",
                maxTokens = minOf(settings.maxTokens, PLAN_MAX_TOKENS)
            )
        )
        return PlanParser.parse(response.text).steps.take(3)
    }

    /** مقترح ترقية لذكاء اللعبة وآلياتها، يُعرض للموافقة قبل التنفيذ. */
    suspend fun enhance(project: ProjectState, code: String, focus: String): PlanStepDto {
        val settings = settingsRepo.current().forProject(project)
        val response = client.complete(
            settings,
            AiRequest(
                system = Prompts.ENHANCER_SYSTEM,
                user = "الترقية المطلوبة: $focus\n\nالكود الحالي:\n$code",
                maxTokens = minOf(settings.maxTokens, PLAN_MAX_TOKENS)
            )
        )
        return PlanParser.parseOne(response.text)
    }

    /** يفهم الأمر الحر: تعديل (يحتاج موافقة)، سؤال، إيقاف، أو متابعة. */
    suspend fun interpret(project: ProjectState, text: String): CommandDto {
        val settings = settingsRepo.current().forProject(project)
        val context = "المشروع: ${project.description}\nالخطوات:\n" +
            project.steps.joinToString("\n") { "${it.id}. ${it.title} [${it.status}]" } +
            "\nالاقتراحات:\n" +
            project.suggestions.mapIndexed { i, s -> "${i + 1}) ${s.title}: ${s.prompt}" }.joinToString("\n") +
            "\nآخر خطأ: ${project.lastError.orEmpty()}"
        val response = client.complete(
            settings,
            AiRequest(
                system = Prompts.COMMAND_SYSTEM,
                user = "$context\n\nرسالة المستخدم: $text",
                maxTokens = minOf(settings.maxTokens, PLAN_MAX_TOKENS)
            )
        )
        return CommandDto.parse(response.text)
    }

    private companion object {
        const val MAX_PLAN_ATTEMPTS = 2
        const val PLAN_MAX_TOKENS = 8_000
    }
}
