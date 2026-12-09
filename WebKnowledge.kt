package com.amine.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * معرفة من الإنترنت بلا أي مفتاح: مقتطفات ويكيبيديا (عربي ثم إنجليزي) وعناوين أخبار Google News.
 * تُستعمل للكتابة فقط (جريدة، مقال، تقرير)، وكل فشل يُتجاهل بصمت: إن لم يوجد إنترنت
 * يكتب أمين من معرفته دون هذه المعلومات.
 *
 * الخصوصية: يُرسل إلى هذه الخدمات موضوع الكتابة فقط، لا نص الشاشة ولا جهات الاتصال.
 */
object WebKnowledge {

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** يرجع كتلة نصية بالمعلومات (بيانات لا تعليمات) أو "" إن لم يتوفر شيء. */
    suspend fun gather(topic: String, wantNews: Boolean): String = withContext(Dispatchers.IO) {
        val query = topic.trim().take(120)
        if (query.isBlank()) return@withContext ""
        val parts = ArrayList<String>()
        if (wantNews) {
            runCatching { news(query) }.getOrNull()?.takeIf { it.isNotBlank() }
                ?.let { parts += "عناوين أخبار حديثة (مصدرها Google News):\n$it" }
        }
        val wiki = runCatching { wikipedia("ar", query) }.getOrNull().orEmpty()
            .ifBlank { runCatching { wikipedia("en", query) }.getOrNull().orEmpty() }
        if (wiki.isNotBlank()) parts += "من ويكيبيديا:\n$wiki"
        parts.joinToString("\n\n").take(MAX_CHARS)
    }

    private fun get(url: okhttp3.HttpUrl): String? =
        http.newCall(Request.Builder().url(url).header("User-Agent", "AmineApp/9.2").build())
            .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }

    private fun wikipedia(lang: String, query: String): String {
        val url = "https://$lang.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("generator", "search")
            .addQueryParameter("gsrsearch", query)
            .addQueryParameter("gsrlimit", "2")
            .addQueryParameter("prop", "extracts")
            .addQueryParameter("exintro", "1")
            .addQueryParameter("explaintext", "1")
            .addQueryParameter("exchars", "1200")
            .addQueryParameter("redirects", "1")
            .addQueryParameter("format", "json")
            .build()
        val body = get(url) ?: return ""
        val pages = ((json.parseToJsonElement(body) as? JsonObject)?.get("query") as? JsonObject)
            ?.get("pages") as? JsonObject ?: return ""
        return pages.values.mapNotNull { it as? JsonObject }
            .sortedBy { it["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 99 }
            .mapNotNull { page ->
                val title = page["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = page["extract"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (text.isBlank()) null else "• $title: $text"
            }
            .joinToString("\n")
    }

    private val itemRe = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    private val titleRe = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
    private val dateRe = Regex("<pubDate>(.*?)</pubDate>", RegexOption.DOT_MATCHES_ALL)

    private fun news(query: String): String {
        val country = Locale.getDefault().country.ifBlank { "SA" }.uppercase(Locale.ROOT)
        for (c in listOf(country, "SA").distinct()) {
            val url = "https://news.google.com/rss/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("hl", "ar")
                .addQueryParameter("gl", c)
                .addQueryParameter("ceid", "$c:ar")
                .build()
            val xml = get(url) ?: continue
            val lines = itemRe.findAll(xml).take(8).mapNotNull { m ->
                val item = m.groupValues[1]
                val title = titleRe.find(item)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
                val date = dateRe.find(item)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
                if (title.isBlank()) null else "• $title" + if (date.isNotBlank()) " ($date)" else ""
            }.toList()
            if (lines.isNotEmpty()) return lines.joinToString("\n")
        }
        return ""
    }

    private fun clean(s: String): String = s
        .replace("<![CDATA[", "").replace("]]>", "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")
        .trim()

    private const val MAX_CHARS = 3_500
}

/**
 * هل الجملة سؤال معرفة عام (من هو، متى، كم، كيف…) لا أمر لتطبيق؟ تُستعمل لإحضار معلومات
 * الإنترنت للذكاء المجاني فقط، فلا تُرسل أوامر الهاتف إلى أي موقع.
 */
object QuestionIntent {
    private val STARTS = setOf("ما", "ماذا", "من", "متى", "كم", "اين", "لماذا", "كيف", "هل", "اخبرني", "اشرح", "عرف", "حدثني")
    private val ACTIONS = setOf(
        "افتح", "شغل", "اتصل", "ارسل", "اكتب", "ابحث", "اضبط", "اطفئ", "اغلق", "ارجع", "اضغط",
        "فضلك", "تذكر", "انس", "امسح", "صور", "سجل", "نبهني", "ذكرني", "منبه", "مؤقت", "واتساب"
    )

    fun isQuestion(command: String): Boolean {
        val tokens = com.amine.app.assistant.ArabicText.normalize(command).split(' ').filter { it.isNotEmpty() }
        if (tokens.size < 3 || tokens.first() !in STARTS) return false
        return tokens.none { it in ACTIONS }
    }
}
