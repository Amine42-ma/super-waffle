package com.amine.app.ai

import com.amine.app.data.model.PlanDto
import com.amine.app.data.model.PlanStepDto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

object PlanParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseOne(raw: String): PlanStepDto =
        runCatching {
            json.decodeFromString<PlanStepDto>(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        }.getOrNull()?.takeIf { it.title.isNotBlank() && it.prompt.isNotBlank() }
            ?: throw ApiException(ErrorKind.BAD_RESPONSE, "تعذر قراءة المقترح، حاول مجدداً.")

    /** يحوّل رد المخطط إلى خطة. يرمي ApiException(BAD_RESPONSE) إذا كان الرد غير صالح. */
    fun parse(raw: String): PlanDto {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw ApiException(ErrorKind.BAD_RESPONSE, "لم يرجع المخطط خطة بصيغة JSON.")
        }
        val dto = try {
            json.decodeFromString<PlanDto>(raw.substring(start, end + 1))
        } catch (e: IllegalArgumentException) {
            throw ApiException(ErrorKind.BAD_RESPONSE, "تعذر قراءة الخطة: صيغة JSON غير صحيحة.")
        }
        val steps = dto.steps
            .filter { it.title.isNotBlank() && it.prompt.isNotBlank() }
            .take(10)
        if (steps.size < 3) {
            throw ApiException(ErrorKind.BAD_RESPONSE, "الخطة المُرجَعة قصيرة جداً أو ناقصة.")
        }
        return dto.copy(steps = steps)
    }
}
