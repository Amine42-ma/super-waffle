package com.amine.app.ai

object CodeExtractor {

    /**
     * يستخرج ملف HTML كاملاً من رد النموذج (يتجاهل أي سياج ``` أو شرح حوله).
     * يرجع null إذا لم يوجد ملف مكتمل ينتهي بـ </html>.
     */
    fun extractHtml(raw: String): String? {
        val starts = listOf(
            raw.indexOf("<!doctype", ignoreCase = true),
            raw.indexOf("<html", ignoreCase = true)
        ).filter { it >= 0 }
        val start = starts.minOrNull() ?: return null
        val endTag = raw.lastIndexOf("</html>", ignoreCase = true)
        if (endTag < start) return null
        return raw.substring(start, endTag + "</html>".length).trim()
    }
}
