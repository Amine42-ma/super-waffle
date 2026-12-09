package com.amine.app.engine

import com.amine.app.ai.ErrorKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** ما المطلوب من المستخدم حسب سبب التوقف. */
fun userAction(kind: ErrorKind?): String = when (kind) {
    ErrorKind.AUTH -> "سجّل الدخول لحساب مزود الـ API وضع مفتاحاً صالحاً في الإعدادات."
    ErrorKind.QUOTA -> "اشحن الرصيد، أو غيّر الحساب أو المفتاح من الإعدادات."
    ErrorKind.RATE_LIMIT -> "انتظر دقيقة، أو استخدم مفتاحاً آخر."
    ErrorKind.NOT_CONFIGURED -> "أدخل المفتاح واسم النموذج والرابط في الإعدادات."
    ErrorKind.NETWORK, ErrorKind.SERVER -> "تحقق من الإنترنت أو انتظر قليلاً."
    ErrorKind.BAD_REQUEST, ErrorKind.BAD_RESPONSE ->
        "راجع الرابط واسم النموذج. وإن طلب المزود تسجيل دخول أو تحقق CAPTCHA فأكمله من المتصفح."
    ErrorKind.TRUNCATED -> "ارفع الحد الأقصى للتوكنز من الإعدادات."
    ErrorKind.NEEDS_USER -> "نفّذ المطلوب الموضح في رسالة التوقف."
    else -> "راجع التفاصيل واكتب ملاحظة تساعدني على إتمام الخطوة."
}

private fun normalize(text: String): String =
    text.replace(Regex("[\\u064B-\\u0652.!؟،]"), "").replace('أ', 'ا').replace('إ', 'ا').trim()

fun isStopCommand(text: String): Boolean =
    normalize(text) in setOf("توقف", "قف", "ايقاف", "اوقف", "اوقف الخطوة", "ايقاف الخطوة")

fun isResumeCommand(text: String): Boolean =
    normalize(text) in setOf(
        "اكمل", "اكمل الان", "تابع", "متابعة", "استمر", "نفذت المطلوب", "لقد نفذت المطلوب"
    )

@Serializable
data class CommandDto(
    val action: String = "answer",
    val reply: String = "",
    val title: String = "",
    val what: String = "",
    val why: String = "",
    val prompt: String = ""
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** إذا لم يكن الرد JSON صالحاً يُعرض كإجابة نصية ولا يغيّر شيئاً. */
        fun parse(raw: String): CommandDto = runCatching {
            json.decodeFromString<CommandDto>(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        }.getOrElse { CommandDto(reply = raw.take(600)) }
    }
}
