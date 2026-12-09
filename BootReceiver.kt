package com.amine.app.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** يتذكر هل يريد المستخدم المساعد شغالاً (يُضبط عند التشغيل ويُمسح عند الإيقاف اليدوي). */
object AssistantPrefs {
    private const val FILE = "amine_assistant"
    private const val KEY = "enabled"
    private const val KEY_WAKE_FREE = "wake_free"
    private const val KEY_BARGE_IN = "barge_in"
    private const val KEY_RELAY_GOAL = "relay_goal"
    private const val KEY_RELAY_PHASE = "relay_phase"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
    }

    /** true (الافتراضي): يستجيب لأي كلام دون قول «يا أمين». false: لا يستجيب إلا بالنداء. */
    fun isWakeFree(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_WAKE_FREE, true)

    fun setWakeFree(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_WAKE_FREE, value).apply()
    }

    /** true (الافتراضي): قل «قف» أثناء كلام المساعد فيتوقف ويسمع تصحيحك. */
    fun isBargeIn(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_BARGE_IN, true)

    fun setBargeIn(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_BARGE_IN, value).apply()
    }

    /** آخر وصف أملاه المستخدم لمهمة «ابدأ». */
    fun relayGoal(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_RELAY_GOAL, "").orEmpty()

    fun setRelayGoal(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_RELAY_GOAL, value).apply()
    }

    /** رقم المرحلة (الملف) التالية التي يبدؤها «ابدأ»، يبدأ من 0. */
    fun relayPhase(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_RELAY_PHASE, 0)

    fun setRelayPhase(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_RELAY_PHASE, value).apply()
    }
}

/**
 * بعد إعادة تشغيل الهاتف أو تحديث التطبيق يحاول إعادة المساعد.
 * أندرويد 15 يمنع تشغيل خدمات الميكروفون من هذا المستقبِل، وعندها يظهر إشعار
 * «اضغط ليعود أمين» بدلاً من تشغيل صامت.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!AssistantPrefs.isEnabled(context)) return
        val started = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, AssistantService::class.java))
        }.isSuccess
        if (!started) AssistantService.notifyTapToStart(context)
    }
}
