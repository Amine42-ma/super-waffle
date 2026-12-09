package com.amine.app.ai

import com.amine.app.data.model.ApiFormat
import com.amine.app.data.model.ApiSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * عميل HTTP يدعم صيغتين عبر البث (SSE):
 *  - Anthropic:  POST /v1/messages  (x-api-key)
 *  - OpenAI-compatible: POST /chat/completions  (Authorization: Bearer)
 */
class HttpAiClient : AiClient {

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        // إبقاء الاتصال مفتوحاً بين الطلبات (بدل إعادة DNS+TLS في كل مرة) وتفضيل HTTP/2.
        .connectionPool(ConnectionPool(8, 10, TimeUnit.MINUTES))
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .build()

    /** نفس العميل ونفس مجمّع الاتصالات، لكن بمهلة قصيرة لطلب التجهيز المسبق. */
    private val warmHttp: OkHttpClient by lazy { http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }

    @Volatile private var lastTouch = 0L

    /**
     * يفتح الاتصال (DNS + TLS) مع المزود مسبقاً، فيجد الطلب الحقيقي اتصالاً جاهزاً.
     * لا يرسل المفتاح ولا أي بيانات، ولا يحجب الخيط، ويُتجاهل فشله تماماً، ولا يتكرر أكثر من مرة كل 45 ثانية.
     */
    override fun warmUp(settings: ApiSettings) {
        if (!settings.isConfigured) return
        val now = System.currentTimeMillis()
        if (now - lastTouch < WARM_INTERVAL_MS) return
        lastTouch = now
        try {
            val root = normalizeEndpoint(settings.endpoint.trim(), settings.format)
                .toHttpUrlOrNull()
                ?.newBuilder()?.encodedPath("/")?.query(null)?.build()
                ?: return
            warmHttp.newCall(Request.Builder().url(root).head().build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) {
                    response.close()
                }
            })
        } catch (e: Exception) {
            // التجهيز المسبق تحسين اختياري؛ لا يجوز أن يؤثر على أي شيء.
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** إن انقطع الرد يتابعه تلقائياً حتى يكتمل أو تنفد ميزانية التوكنز المضبوطة. */
    override suspend fun complete(
        settings: ApiSettings,
        request: AiRequest,
        onDelta: (String) -> Unit
    ): AiResponse {
        val full = StringBuilder()
        var budget = request.maxTokens
        var cap = request.chunk.coerceAtLeast(1_000)
        while (true) {
            val ask = minOf(budget, cap)
            val part = try {
                once(settings, request.copy(maxTokens = ask, previous = full.toString()), onDelta)
            } catch (e: ApiException) {
                val msg = e.message.orEmpty()
                if (e.kind != ErrorKind.BAD_REQUEST || "max_tokens" !in msg || ask <= 4096) throw e
                cap = Regex(">\\s*(\\d+)").find(msg)?.groupValues?.get(1)?.toIntOrNull()
                    ?.takeIf { it < ask } ?: (ask / 2)
                continue
            }
            full.append(part.text)
            budget -= ask
            if (!part.truncated || budget <= 0) return AiResponse(full.toString(), part.truncated)
        }
    }

    private suspend fun once(
        settings: ApiSettings,
        request: AiRequest,
        onDelta: (String) -> Unit
    ): AiResponse = withContext(Dispatchers.IO) {
        lastTouch = System.currentTimeMillis()
        val call = http.newCall(buildRequest(settings, request))
        coroutineScope {
            // عند إلغاء العملية (زر إيقاف) نلغي الاتصال ليتوقف القراءة الحاجزة فوراً.
            val watcher = launch {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                executeAndRead(call, settings, onDelta)
            } catch (e: IOException) {
                ensureActive()
                throw ApiException(ErrorKind.NETWORK, networkMessage(e))
            } finally {
                watcher.cancel()
            }
        }
    }

    // ───────────────────────── بناء الطلب ─────────────────────────

    private fun buildRequest(settings: ApiSettings, request: AiRequest): Request {
        val model = settings.model.trim()
        val bodyJson: JsonObject = when (settings.format) {
            ApiFormat.ANTHROPIC -> buildJsonObject {
                put("model", model)
                put("max_tokens", request.maxTokens)
                put("stream", true)
                put("system", request.system)
                putJsonArray("messages") {
                    addJsonObject {
                        put("role", "user")
                        put("content", request.user)
                    }
                    if (request.previous.isNotEmpty()) {
                        addJsonObject {
                            put("role", "assistant")
                            put("content", request.previous)
                        }
                        addJsonObject {
                            put("role", "user")
                            put("content", "تابع من الحرف الذي توقفت عنده بالضبط، دون تكرار أو مقدمة أو علامات جديدة.")
                        }
                    }
                }
            }
            ApiFormat.OPENAI -> buildJsonObject {
                put("model", model)
                put("max_tokens", request.maxTokens)
                put("stream", true)
                putJsonArray("messages") {
                    addJsonObject {
                        put("role", "system")
                        put("content", request.system)
                    }
                    addJsonObject {
                        put("role", "user")
                        put("content", request.user)
                    }
                    if (request.previous.isNotEmpty()) {
                        addJsonObject {
                            put("role", "assistant")
                            put("content", request.previous)
                        }
                        addJsonObject {
                            put("role", "user")
                            put("content", "تابع من الحرف الذي توقفت عنده بالضبط، دون تكرار أو مقدمة أو علامات جديدة.")
                        }
                    }
                }
            }
        }
        val body = bodyJson.toString().toRequestBody(JSON_MEDIA)
        try {
            val endpoint = normalizeEndpoint(settings.endpoint.trim(), settings.format)
            val builder = Request.Builder()
                .url(endpoint)
                .post(body)
                .header("Accept", "text/event-stream")
            when (settings.format) {
                ApiFormat.ANTHROPIC -> builder
                    .header("x-api-key", settings.apiKey.trim())
                    .header("anthropic-version", "2023-06-01")
                // المزودون المجانيون بلا مفتاح: لا نرسل ترويسة Authorization إطلاقاً (بعضهم يرفض مفتاحاً وهمياً).
                ApiFormat.OPENAI -> if (settings.apiKey.isNotBlank()) {
                    builder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
                } else {
                    builder
                }
            }
            val built = builder.build()
            // إن كنا قد "تعلّمنا" سابقاً الشكل الصحيح لهذا الرابط بالذات (نفس الإعداد)، نطبّقه مباشرة
            // بدل المرور بسلسلة المحاولات من جديد.
            return applyLearnedVariant(built, settings.format) ?: built
        } catch (e: IllegalArgumentException) {
            throw ApiException(
                ErrorKind.BAD_REQUEST,
                "رابط الـ Endpoint أو المفتاح غير صالح. تحقق منهما في الإعدادات."
            )
        }
    }

    // ───────────────────────── التنفيذ والقراءة ─────────────────────────

    private fun executeAndRead(call: Call, settings: ApiSettings, onDelta: (String) -> Unit): AiResponse =
        executeWithRecovery(call, settings).use { response ->
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, response.body?.string().orEmpty())
            }
            val source = response.body?.source()
                ?: throw ApiException(ErrorKind.BAD_RESPONSE, "رد فارغ من الخادم.")
            when (settings.format) {
                ApiFormat.ANTHROPIC -> readAnthropic(source, onDelta)
                ApiFormat.OPENAI -> readOpenAi(source, onDelta)
            }
        }

    private fun readAnthropic(source: BufferedSource, onDelta: (String) -> Unit): AiResponse {
        val text = StringBuilder()
        val stray = StringBuilder()
        var stopReason: String? = null
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) {
                collectStray(line, stray)
                continue
            }
            val data = line.substring(5).trim()
            if (data.isEmpty()) continue
            val obj = parseObject(data) ?: continue
            when (obj.str("type")) {
                "content_block_delta" -> {
                    val delta = obj["delta"] as? JsonObject
                    if (delta?.str("type") == "text_delta") {
                        val piece = delta?.str("text").orEmpty()
                        if (piece.isNotEmpty()) {
                            text.append(piece)
                            onDelta(piece)
                        }
                    }
                }
                "message_delta" -> {
                    val reason = (obj["delta"] as? JsonObject)?.str("stop_reason")
                    if (reason != null) stopReason = reason
                }
                "error" -> {
                    val err = obj["error"] as? JsonObject
                    throw streamError(err?.str("type"), err?.str("message"))
                }
            }
        }
        return finish(text, stray, stopReason == "max_tokens", onDelta)
    }

    private fun readOpenAi(source: BufferedSource, onDelta: (String) -> Unit): AiResponse {
        val text = StringBuilder()
        val stray = StringBuilder()
        var finishReason: String? = null
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) {
                collectStray(line, stray)
                continue
            }
            val data = line.substring(5).trim()
            if (data.isEmpty()) continue
            if (data == "[DONE]") break
            val obj = parseObject(data) ?: continue
            val err = obj["error"]
            if (err != null && err !is kotlinx.serialization.json.JsonNull) {
                val errObj = err as? JsonObject
                throw streamError(errObj?.str("type") ?: errObj?.str("code"), errObj?.str("message"))
            }
            val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: continue
            val piece = (choice["delta"] as? JsonObject)?.str("content").orEmpty()
            if (piece.isNotEmpty()) {
                text.append(piece)
                onDelta(piece)
            }
            val reason = choice.str("finish_reason")
            if (reason != null) finishReason = reason
        }
        return finish(text, stray, finishReason == "length", onDelta)
    }

    private fun finish(text: StringBuilder, stray: StringBuilder, truncated: Boolean, onDelta: (String) -> Unit): AiResponse {
        if (text.isEmpty()) {
            // بعض المزودين يتجاهلون البث ويرسلون الرد كاملاً دفعة واحدة.
            parseWhole(stray.toString())?.let { onDelta(it.text); return it }
            val detail = if (stray.isNotEmpty()) " التفاصيل: ${stray.take(400)}" else ""
            throw ApiException(
                ErrorKind.BAD_RESPONSE,
                "لم يرجع النموذج أي نص (أو أن الخادم لا يدعم البث).$detail"
            )
        }
        return AiResponse(text.toString(), truncated)
    }

    private fun collectStray(line: String, stray: StringBuilder) {
        if (line.isBlank() || line.startsWith("event:") || line.startsWith(":")) return
        if (stray.length < 2_000_000) stray.append(line)
    }

    private fun parseWhole(raw: String): AiResponse? {
        val obj = parseObject(raw) ?: return null
        (obj["error"] as? JsonObject)?.let { throw streamError(it.str("type"), it.str("message")) }
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val content = (choice?.get("message") as? JsonObject)?.get("content") ?: obj["content"]
        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.joinToString("") { (it as? JsonObject)?.str("text").orEmpty() }
            else -> ""
        }
        if (text.isEmpty()) return null
        val reason = choice?.str("finish_reason") ?: obj.str("stop_reason")
        return AiResponse(text, reason == "length" || reason == "max_tokens")
    }

    // ───────────────────────── قائمة النماذج ─────────────────────────

    /** يجلب أسماء كل النماذج التي يعرضها المزود (GET /models). */
    suspend fun listModels(settings: ApiSettings): List<String> = withContext(Dispatchers.IO) {
        var failure = "المزود لا يوفر قائمة نماذج. اكتب اسم النموذج يدوياً."
        try {
            val full = normalizeEndpoint(settings.endpoint.trim(), settings.format)
            val path = full.substringBefore('?').trimEnd('/')
                .removeSuffix("/chat/completions").removeSuffix("/completions").removeSuffix("/messages")
            val anthropic = settings.format == ApiFormat.ANTHROPIC
            val query = full.substringAfter('?', if (anthropic) "limit=1000" else "")
            val other = if (path.endsWith("/v1")) path.removeSuffix("/v1") else "$path/v1"
            for (base in listOf(path, other)) {
                val builder = Request.Builder()
                    .url("$base/models" + if (query.isEmpty()) "" else "?$query")
                if (anthropic) {
                    builder.header("x-api-key", settings.apiKey.trim())
                        .header("anthropic-version", "2023-06-01")
                } else {
                    builder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
                }
                http.newCall(builder.build()).execute().use { r ->
                    val body = r.body?.string().orEmpty()
                    if (r.code == 401 || r.code == 403) throw mapHttpError(r.code, body)
                    if (r.isSuccessful) {
                        val ids = parseModels(body)
                        if (ids.isNotEmpty()) return@withContext ids
                    } else {
                        failure = "تعذر جلب النماذج (HTTP ${r.code}). اكتب اسم النموذج يدوياً."
                    }
                }
            }
        } catch (e: IOException) {
            throw ApiException(ErrorKind.NETWORK, networkMessage(e))
        } catch (e: IllegalArgumentException) {
            throw ApiException(ErrorKind.BAD_REQUEST, "الرابط أو المفتاح غير صالح.")
        }
        throw ApiException(ErrorKind.BAD_RESPONSE, failure)
    }

    private fun parseModels(body: String): List<String> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val array = root as? JsonArray
            ?: (root as? JsonObject)?.let { (it["data"] ?: it["models"]) as? JsonArray }
            ?: return emptyList()
        return array.mapNotNull { item ->
            val id = when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> item.str("id") ?: item.str("name")
                else -> null
            }
            id?.removePrefix("models/")?.takeIf { it.isNotBlank() }
        }.distinct().sorted()
    }

    // ───────────────────────── التوافق مع مزوّدات غير معروفة ─────────────────────────
    //
    // لا نفترض أن المستخدم كتب الرابط بالشكل الدقيق الذي يتوقعه مزوّده (OpenAI-compatible خصوصاً
    // فيه اختلافات كثيرة: وجود/غياب "/v1/"، أو اسم حقل الحد الأقصى للتوكنز). بدل رفض الإعداد فوراً
    // بسبب هذا الاختلاف الشكلي رغم أن الرابط والمفتاح والنموذج صحيحون:
    //  1) نطبّع الرابط تلقائياً حسب الصيغة المختارة قبل الإرسال.
    //  2) إن فشلت المحاولة الأولى بكود يوحي بخلل في شكل الطلب (400/404/405/415/422)، نجرّب أشكالاً
    //     بديلة للرابط والجسم، ونتذكر أيها نجح لنستعمله مباشرة في الطلبات التالية لنفس الرابط.

    private fun normalizeEndpoint(raw: String, format: ApiFormat): String {
        val trimmed = raw.replace(Regex("/+$"), "")
        if (trimmed.contains("?")) return raw // رابط فيه معاملات (مثل مفتاح في الـ query)؛ لا نلمسه
        val bareHost = Regex("^https?://[^/]+$")
        return when (format) {
            ApiFormat.ANTHROPIC -> when {
                trimmed.contains("/messages") -> trimmed
                bareHost.matches(trimmed) -> "$trimmed/v1/messages"
                trimmed.endsWith("/v1") -> "$trimmed/messages"
                else -> "$trimmed/v1/messages"
            }
            ApiFormat.OPENAI -> when {
                trimmed.contains("/completions") -> trimmed
                bareHost.matches(trimmed) -> "$trimmed/v1/chat/completions"
                else -> "$trimmed/chat/completions"
            }
        }
    }

    /** يبدّل وجود "/v1/" في المسار (إضافة أو حذف)، أو null إن لم يكن هناك شكل معروف لتبديله. */
    private fun toggleV1(url: String): String? = when {
        url.contains("/v1/") -> url.replace("/v1/", "/")
        url.contains("/chat/completions") -> url.replace("/chat/completions", "/v1/chat/completions")
        url.contains("/messages") -> url.replace("/messages", "/v1/messages")
        else -> null
    }

    private fun bodyText(req: Request): String {
        val buffer = Buffer()
        req.body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    /**
     * يبني نسخة بديلة من الطلب الأصلي حسب رقم المحاولة:
     *  1: (OpenAI فقط) "max_tokens" → "max_completion_tokens" في الجسم.
     *  2: (OpenAI فقط) حذف "max_tokens" من الجسم نهائياً.
     *  3: تبديل وجود "/v1/" في الرابط، مع إبقاء الجسم الأصلي كما هو.
     * يرجع null إن لم تكن هذه المحاولة قابلة للتطبيق (مثلاً 1 و2 لا يصلحان لصيغة Anthropic).
     */
    private fun deriveRequest(orig: Request, attempt: Int, format: ApiFormat): Request? {
        val originalBody = bodyText(orig)
        val (url, newBody) = when {
            attempt == 3 -> (toggleV1(orig.url.toString()) ?: return null) to originalBody
            format == ApiFormat.OPENAI && attempt == 1 ->
                orig.url.toString() to originalBody.replace("\"max_tokens\"", "\"max_completion_tokens\"")
            format == ApiFormat.OPENAI && attempt == 2 ->
                orig.url.toString() to originalBody.replace(Regex("\"max_tokens\":\\d+,?"), "")
            else -> return null
        }
        val contentType = orig.body?.contentType()
        return orig.newBuilder()
            .url(url)
            .post(newBody.toRequestBody(contentType))
            .build()
    }

    /** إن كان قد سبق أن تعلّمنا تحويلاً ناجحاً لنفس هذا الرابط بالضبط، نطبّقه فوراً. */
    private fun applyLearnedVariant(built: Request, format: ApiFormat): Request? {
        val attempt = learnedAttempt
        if (attempt == 0 || built.url.toString() != learnedBaselineUrl) return null
        return deriveRequest(built, attempt, format)
    }

    /** ينفّذ الطلب؛ إن فشل بكود يوحي بخلل في الشكل، يجرّب بدائل ويتذكر أيها نجح. */
    private fun executeWithRecovery(call: Call, settings: ApiSettings): okhttp3.Response {
        val first = call.execute()
        if (first.isSuccessful || first.code !in RETRYABLE_CODES) return first
        val origReq = call.request()
        for (attempt in 1..3) {
            val candidate = deriveRequest(origReq, attempt, settings.format) ?: continue
            val response = http.newCall(candidate).execute()
            if (response.isSuccessful) {
                first.close()
                learnedAttempt = attempt
                learnedBaselineUrl = origReq.url.toString()
                return response
            }
            response.close()
        }
        return first
    }

    // ───────────────────────── الأخطاء ─────────────────────────

    private fun mapHttpError(code: Int, body: String): ApiException {
        val detail = extractErrorMessage(body)
        val lower = "$detail $body".lowercase()
        val looksLikeQuota = QUOTA_WORDS.any { it in lower }
        val kind = when {
            code == 401 || code == 403 -> ErrorKind.AUTH
            code == 402 -> ErrorKind.QUOTA
            looksLikeQuota && (code == 400 || code == 429) -> ErrorKind.QUOTA
            code == 429 -> ErrorKind.RATE_LIMIT
            code == 404 -> ErrorKind.BAD_REQUEST
            code in 500..599 -> ErrorKind.SERVER
            code == 400 || code == 413 || code == 422 -> ErrorKind.BAD_REQUEST
            else -> ErrorKind.UNKNOWN
        }
        val summary = when (kind) {
            ErrorKind.AUTH -> "مفتاح الـ API غير صالح أو لا يملك صلاحية (HTTP $code)."
            ErrorKind.QUOTA -> "انتهى الرصيد أو الحصة المتاحة لهذا المفتاح (HTTP $code)."
            ErrorKind.RATE_LIMIT -> "تم تجاوز الحد المسموح من الطلبات مؤقتاً (HTTP $code). انتظر قليلاً ثم تابع."
            ErrorKind.SERVER -> "الخادم مشغول أو متعطل مؤقتاً (HTTP $code). حاول المتابعة بعد قليل."
            ErrorKind.BAD_REQUEST -> "الطلب مرفوض (HTTP $code). تحقق من الـ Endpoint واسم النموذج والحد الأقصى للتوكنز."
            else -> "خطأ من الخادم (HTTP $code)."
        }
        return ApiException(kind, "$summary\n$detail".trim(), code)
    }

    private fun streamError(type: String?, message: String?): ApiException {
        val t = (type ?: "").lowercase()
        val m = (message ?: "").lowercase()
        val kind = when {
            "authentication" in t || "permission" in t || "invalid_api_key" in t -> ErrorKind.AUTH
            "billing" in t || "quota" in t || QUOTA_WORDS.any { it in m } -> ErrorKind.QUOTA
            "rate_limit" in t -> ErrorKind.RATE_LIMIT
            "overloaded" in t || "api_error" in t || "server" in t -> ErrorKind.SERVER
            else -> ErrorKind.UNKNOWN
        }
        return ApiException(kind, "خطأ أثناء استقبال الرد: ${message ?: type ?: "غير معروف"}")
    }

    private fun networkMessage(e: IOException): String = when (e) {
        is SocketTimeoutException -> "انتهت مهلة الاتصال بالخادم. حاول المتابعة."
        is UnknownHostException -> "تعذر الوصول إلى الخادم. تحقق من الإنترنت ومن رابط الـ Endpoint."
        else -> "خطأ في الاتصال: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun extractErrorMessage(body: String): String {
        val obj = parseObject(body) ?: return body.take(300)
        return when (val err = obj["error"]) {
            is JsonObject -> err.str("message") ?: body.take(300)
            is JsonPrimitive -> err.contentOrNull ?: body.take(300)
            else -> obj.str("message") ?: body.take(300)
        }
    }

    // ───────────────────────── أدوات JSON ─────────────────────────

    private fun parseObject(data: String): JsonObject? =
        try {
            json.parseToJsonElement(data) as? JsonObject
        } catch (e: Exception) {
            null
        }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        const val WARM_INTERVAL_MS = 45_000L
        val QUOTA_WORDS = listOf(
            "credit balance", "insufficient", "quota", "billing", "payment", "exceeded your current"
        )
        /** أكواد HTTP التي تُعتبر على الأرجح خللاً في شكل الرابط/الجسم لا في المفتاح أو الرصيد. */
        val RETRYABLE_CODES = setOf(400, 404, 405, 415, 422)
        // تُحفظ على مستوى الكلاس (وليس الكائن) لتبقى صالحة طوال عمر التطبيق لنفس الرابط.
        @Volatile var learnedAttempt: Int = 0
        @Volatile var learnedBaselineUrl: String? = null
    }
}
