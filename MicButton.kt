package com.amine.app.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.amine.app.AmineApp

/** زر ميكروفون: يحوّل الكلام العربي إلى نص ويمرره إلى [onText]. */
@Composable
fun MicButton(enabled: Boolean = true, onText: (String) -> Unit) {
    val context = LocalContext.current
    val deliver by rememberUpdatedState(onText)
    var listening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var denied by remember { mutableStateOf(false) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    DisposableEffect(Unit) { onDispose { recognizer?.destroy() } }

    fun start() {
        denied = false
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "خدمة التعرف على الصوت غير متوفرة على هذا الهاتف."
            return
        }
        (context.applicationContext as AmineApp).container.speaker.stop()
        recognizer?.destroy()
        val engine = SpeechRecognizer.createSpeechRecognizer(context)
        engine.setRecognitionListener(object : RecognitionListener {
            private fun first(bundle: Bundle?): String? =
                bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

            override fun onResults(results: Bundle?) {
                listening = false
                status = null
                first(results)?.let { deliver(it) }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                first(partialResults)?.takeIf { it.isNotBlank() }?.let { status = it }
            }

            override fun onError(error: Int) {
                listening = false
                status = when (error) {
                    1, 2, 4, 11 -> "انقطع الاتصال بخدمة الصوت. تحقق من الإنترنت وحاول مجدداً."
                    6, 7 -> "لم أسمعك بوضوح، حاول مجدداً."
                    8 -> "خدمة الصوت مشغولة، انتظر لحظة."
                    9 -> "صلاحية الميكروفون غير ممنوحة للتطبيق أو لخدمة الصوت."
                    12, 13 -> "التعرف على العربية غير متاح. ثبّت اللغة من إعدادات الإدخال الصوتي."
                    else -> "تعذر التعرف على الصوت (رمز $error)."
                }
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        engine.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        )
        recognizer = engine
        listening = true
        status = "أستمع إليك…"
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            start()
        } else {
            denied = true
            status = "لم تُمنح صلاحية الميكروفون. اسمح بها لاستخدام الإدخال الصوتي."
        }
    }

    Column {
        FilledTonalButton(
            enabled = enabled,
            onClick = {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                when {
                    listening -> recognizer?.stopListening()
                    granted -> start()
                    else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        ) { Text(if (listening) "⏹ إيقاف الاستماع" else "🎤 تحدث") }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (denied) {
            TextButton(onClick = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
            }) { Text("فتح إعدادات التطبيق") }
        }
    }
}
