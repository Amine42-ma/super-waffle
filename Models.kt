package com.amine.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val DEFAULT_MODEL = "claude-sonnet-5-5"
const val DEFAULT_MAX_TOKENS = 32_000

/** صيغة الاتصال بالـ API: Claude الأصلي أو أي مزود متوافق مع OpenAI. */
enum class ApiFormat(val label: String, val defaultEndpoint: String) {
    ANTHROPIC("Claude (Anthropic)", "https://api.anthropic.com/v1/messages"),
    OPENAI("متوافق مع OpenAI", "https://api.openai.com/v1/chat/completions")
}

/** إعداد جاهز بضغطة واحدة: يملأ نوع المزود والرابط واسم النموذج تلقائياً. */
data class ApiPreset(
    val label: String,
    val format: ApiFormat,
    val endpoint: String,
    val model: String
)

val API_PRESETS = listOf(
    ApiPreset("Claude", ApiFormat.ANTHROPIC, ApiFormat.ANTHROPIC.defaultEndpoint, DEFAULT_MODEL),
    // Gemini عبر واجهته المتوافقة مع OpenAI؛ gemini-flash-latest يتبع أحدث Flash تلقائياً.
    ApiPreset(
        "Gemini",
        ApiFormat.OPENAI,
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "gemini-flash-latest"
    )
)

/** وضع الذكاء: مفتاحك وحده، أو الاثنان معاً (مفتاحك أولاً ثم المجاني)، أو المجاني وحده. */
enum class AiMode(val label: String, val hint: String) {
    KEY_ONLY("مفتاحي فقط", "يستعمل مفتاحك وحده. إن فشل يتوقف ويخبرك، ولا يُرسل شيء لأي خدمة مجانية."),
    BOTH("الاثنان معاً", "مفتاحك أولاً، وإن غاب أو فشل ينتقل تلقائياً إلى الذكاء المجاني."),
    FREE_ONLY("المجاني فقط", "يتجاهل مفتاحك ويعمل بالذكاء المجاني والمعلومات من الإنترنت. لا يخصم من رصيدك.")
}

data class ApiSettings(
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val endpoint: String = ApiFormat.ANTHROPIC.defaultEndpoint,
    val format: ApiFormat = ApiFormat.ANTHROPIC,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val mode: AiMode = AiMode.BOTH,
    /**
     * يسمح بإرسال نص الشاشة وملفاتك إلى الذكاء المجاني أيضاً. مطفأ افتراضياً لأن المزود المجاني
     * خدمة عامة مجهولة، بخلاف المزود الذي تختاره أنت. دونه يعمل المجاني للكلام والكتابة والأوامر البسيطة فقط.
     */
    val freeSeesScreen: Boolean = false
) {
    /** هل عندك مزود خاص بمفتاحك؟ */
    val hasOwnKey: Boolean
        get() = apiKey.isNotBlank() && model.isNotBlank() && endpoint.isNotBlank()

    /** هل يُسمح بالذكاء المجاني في هذا الوضع؟ */
    val useFree: Boolean
        get() = mode != AiMode.KEY_ONLY

    /** هل يُستعمل مفتاحك فعلاً؟ (موجود، والوضع لا يتجاهله) */
    val usesOwnKey: Boolean
        get() = hasOwnKey && mode != AiMode.FREE_ONLY

    /** جاهز للعمل: «مفتاحي فقط» يحتاج مفتاحاً، والوضعان الآخران يعملان دونه. */
    val isConfigured: Boolean
        get() = if (mode == AiMode.KEY_ONLY) hasOwnKey else true
}

/**
 * مزوّد API مخصص يضيفه المستخدم بنفسه من أي موقع يختاره: اسم + صيغة + رابط + نموذج + مفتاح.
 * الصيغة تُحفظ كنص (اسم عنصر من [ApiFormat]) ليبقى الحفظ متوافقاً حتى لو أُضيفت صيغ جديدة.
 */
@Serializable
data class CustomProvider(
    val name: String,
    val format: String = ApiFormat.OPENAI.name,
    val endpoint: String,
    val model: String,
    val apiKey: String = ""
)

@Serializable
enum class StepStatus { PENDING, RUNNING, DONE, FAILED }

@Serializable
data class StepState(
    val id: Int,
    val title: String,
    /** البرومبت الهندسي الذي ولّده الذكاء الاصطناعي لهذه الخطوة. */
    val prompt: String,
    val status: StepStatus = StepStatus.PENDING,
    val versionFile: String? = null,
    val error: String? = null,
    val attempts: Int = 0
)

@Serializable
data class ProjectState(
    val id: String,
    val name: String,
    val kind: String,
    val description: String,
    val steps: List<StepState>,
    val createdAt: Long,
    val updatedAt: Long,
    val lastError: String? = null,
    val lastErrorKind: String? = null,
    val activeVersion: String? = null,
    val suggestions: List<PlanStepDto> = emptyList(),
    val proposal: PlanStepDto? = null,
    val testedVersion: String? = null,
    val testReport: String? = null,
    val autoFixes: Int = 0,
    val autoTest: Boolean = true,
    val autoFix: Boolean = true,
    /** نموذج خاص بالمشروع؛ الفارغ يعني النموذج العام. */
    val model: String = ""
)

fun ApiSettings.forProject(p: ProjectState): ApiSettings =
    if (p.model.isBlank()) this else copy(model = p.model.trim())

fun ProjectState.firstPendingIndex(): Int = steps.indexOfFirst { it.status != StepStatus.DONE }

fun ProjectState.doneCount(): Int = steps.count { it.status == StepStatus.DONE }

fun ProjectState.latestVersionFile(): String? =
    activeVersion ?: steps.lastOrNull { it.status == StepStatus.DONE && it.versionFile != null }?.versionFile

fun ProjectState.withStep(index: Int, transform: (StepState) -> StepState): ProjectState =
    copy(steps = steps.mapIndexed { i, s -> if (i == index) transform(s) else s })

/** شكل الخطة كما يعيدها المخطط الذكي (JSON). */
@Serializable
data class PlanStepDto(
    val title: String = "",
    val prompt: String = "",
    val what: String = "",
    val why: String = ""
)

@Serializable
data class PlanDto(
    @SerialName("project_name") val projectName: String = "",
    @SerialName("project_type") val projectType: String = "",
    val steps: List<PlanStepDto> = emptyList()
)
