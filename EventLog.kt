package com.amine.app.data

import android.content.Context
import com.amine.app.voice.Speaker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AppEvent(val time: Long, val projectId: String, val text: String)

/** سجل آخر 30 حدثاً لكل مشروع، محفوظ على الجهاز، وينطق الأحداث المهمة. */
class EventLog(context: Context, private val speaker: Speaker) {
    private val prefs = context.getSharedPreferences("events", Context.MODE_PRIVATE)
    private val _events = MutableStateFlow(
        runCatching { Json.decodeFromString<List<AppEvent>>(prefs.getString("list", "[]")!!) }
            .getOrDefault(emptyList())
    )
    val events = _events.asStateFlow()

    init {
        // بقاء العلامة يعني أن التطبيق أُغلق أثناء التنفيذ.
        prefs.getString("running", null)?.let {
            add(it, "⚠️ توقفت الجلسة لأن التطبيق أُغلق أثناء التنفيذ")
            setRunning(null)
        }
    }

    @Synchronized
    fun add(projectId: String, text: String, speech: String? = null) {
        var kept = 0
        // لكل مشروع تاريخه المستقل (30 حدثاً).
        val list = (listOf(AppEvent(System.currentTimeMillis(), projectId, text)) + _events.value)
            .filter { it.projectId != projectId || ++kept <= 30 }
        _events.value = list
        prefs.edit().putString("list", Json.encodeToString(list)).apply()
        speech?.let { speaker.speak(it) }
    }

    fun setRunning(projectId: String?) {
        prefs.edit().putString("running", projectId).apply()
    }
}
