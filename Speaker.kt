package com.amine.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.AmineApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** نطق رسائل الحالة بالعربية. */
class Speaker(context: Context) {
    private val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private val _muted = MutableStateFlow(prefs.getBoolean("muted", false))
    val muted = _muted.asStateFlow()

    /** null أثناء التهيئة، false إذا لم يتوفر صوت عربي. */
    @Volatile var available: Boolean? = null
        private set
    @Volatile private var pending: String? = null
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context) { status ->
            val ok = status == TextToSpeech.SUCCESS &&
                (tts?.setLanguage(Locale("ar")) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
            available = ok
            if (ok) pending?.let(::speak)
            pending = null
        }
    }

    fun speak(text: String) {
        if (_muted.value) return
        when (available) {
            null -> pending = text
            true -> tts?.speak(text, TextToSpeech.QUEUE_ADD, null, text.hashCode().toString())
            false -> Unit
        }
    }

    fun stop() {
        pending = null
        tts?.stop()
    }

    fun toggle() {
        _muted.value = !_muted.value
        prefs.edit().putBoolean("muted", _muted.value).apply()
        if (_muted.value) stop()
    }
}

@Composable
fun MuteButton() {
    val context = LocalContext.current
    val speaker = (context.applicationContext as AmineApp).container.speaker
    val muted by speaker.muted.collectAsStateWithLifecycle()
    TextButton(onClick = {
        speaker.toggle()
        val message = when {
            speaker.muted.value -> "تم كتم الصوت"
            speaker.available == false -> "الصوت العربي غير مثبت. ثبّته من إعدادات «تحويل النص إلى كلام»."
            else -> "الصوت يعمل"
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }) { Text(if (muted) "🔇" else "🔊") }
}
