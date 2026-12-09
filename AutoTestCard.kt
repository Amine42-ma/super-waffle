package com.amine.app.ui.monitor

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amine.app.data.model.ProjectState
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val TAG = "AMINE_TEST:"

/** يُحقن في سطر واحد حتى تبقى أرقام أسطر الأخطاء مطابقة للملف (لذلك لا تعليقات داخله). */
private val HARNESS = """
<script>(function(){
var raf = window.requestAnimationFrame.bind(window); var loops = 0;
window.requestAnimationFrame = function(f){ return raf(function(t){ loops++; f(t); }); };
window.alert = function(){}; window.confirm = function(){ return true; }; window.prompt = function(){ return ''; };
function wait(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
function snap(){ var s = document.body.innerHTML; document.querySelectorAll('canvas').forEach(function(c){ try { s += c.toDataURL(); } catch(e){} }); return s; }
function measure(ms){ return new Promise(function(done){ var n = 0; var start = performance.now(); function tick(){ n++; var t = performance.now() - start; if (t < ms) raf(tick); else done(Math.round(n * 1000 / t)); } raf(tick); }); }
async function run(){
await wait(1200);
var controls = document.querySelectorAll('button,input,select,textarea,a[href],[onclick],[role=button]').length;
var canvas = document.querySelector('canvas');
var before = snap();
Array.from(document.querySelectorAll('button,[role=button],input[type=button]')).slice(0, 3).forEach(function(b){ b.click(); });
await wait(300);
var keys = [['ArrowLeft',37],['ArrowRight',39],['ArrowUp',38],['ArrowDown',40],[' ',32]];
for (var i = 0; i < keys.length; i++) {
var o = { key: keys[i][0], code: keys[i][0] === ' ' ? 'Space' : keys[i][0], keyCode: keys[i][1], which: keys[i][1], bubbles: true };
document.body.dispatchEvent(new KeyboardEvent('keydown', o)); await wait(150); document.body.dispatchEvent(new KeyboardEvent('keyup', o));
}
var el = canvas || document.body; var box = el.getBoundingClientRect();
var x = box.left + box.width / 2; var y = box.top + Math.min(box.height, innerHeight) / 2;
var p = { clientX: x, clientY: y, bubbles: true, pointerId: 1 };
el.dispatchEvent(new PointerEvent('pointerdown', p)); el.dispatchEvent(new MouseEvent('mousedown', p));
try { var touch = new Touch({ identifier: 1, target: el, clientX: x, clientY: y });
el.dispatchEvent(new TouchEvent('touchstart', { touches: [touch], changedTouches: [touch], bubbles: true })); await wait(150);
el.dispatchEvent(new TouchEvent('touchend', { touches: [], changedTouches: [touch], bubbles: true })); } catch(e){}
el.dispatchEvent(new PointerEvent('pointerup', p)); el.dispatchEvent(new MouseEvent('mouseup', p)); el.dispatchEvent(new MouseEvent('click', p));
await wait(400);
var changed = snap() !== before; var mark = loops;
var fps = await measure(2000);
console.log('$TAG' + JSON.stringify({ fps: fps, canvas: !!canvas, controls: controls, changed: changed, frozen: mark > 10 && loops === mark }));
}
window.addEventListener('load', function(){ run().catch(function(e){ console.log('$TAG' + JSON.stringify({ failed: String(e) })); }); });
})();</script>
""".trim().replace("\n", " ")

private fun inject(html: String): String {
    val head = Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
    val at = head?.range?.last?.plus(1) ?: 0
    return html.substring(0, at) + HARNESS + html.substring(at)
}

@Composable
fun AutoTestCard(viewModel: MonitorViewModel, ui: MonitorUi, project: ProjectState, latest: String) {
    var manual by remember(latest) { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val due = project.autoTest && ui.status == RunStatus.COMPLETED && project.testedVersion != latest
    val testing = ui.status != RunStatus.RUNNING && (manual || due) &&
        lifecycle.isAtLeast(Lifecycle.State.RESUMED)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("الاختبار التلقائي · $latest", style = MaterialTheme.typography.titleSmall)
            if (testing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                val html by produceState<String?>(null, latest) {
                    value = runCatching { inject(viewModel.read(latest)) }.getOrNull()
                }
                html?.let { page ->
                    key(latest) {
                        TestWebView(page, project.kind == "game") { report, errors, issues ->
                            manual = false
                            viewModel.onTest(latest, report, errors, issues)
                        }
                    }
                }
            } else {
                project.testReport?.takeIf { project.testedVersion == latest }?.let { Text(it) }
                TextButton(
                    onClick = { manual = true },
                    enabled = ui.status != RunStatus.RUNNING
                ) { Text("اختبار الآن") }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun TestWebView(
    html: String,
    isGame: Boolean,
    onDone: (String, List<String>, List<String>) -> Unit
) {
    val done by rememberUpdatedState(onDone)
    val errors = remember { mutableListOf<String>() }
    var result by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        delay(20_000)
        if (result == null) result = ""
    }
    LaunchedEffect(result) {
        val raw = result ?: return@LaunchedEffect
        val issues = mutableListOf<String>()
        var fps = 0
        val json = runCatching { JSONObject(raw) }.getOrNull()
        if (json == null || json.has("failed")) {
            issues += "تجمدت الصفحة أو تعذر إكمال الاختبار"
        } else {
            fps = json.optInt("fps")
            if (fps < 30) issues += "بطء في الأداء"
            if (json.optBoolean("frozen")) issues += "حلقة اللعبة توقفت بعد المدخلات"
            if (!json.optBoolean("canvas") && json.optInt("controls") == 0) {
                if (isGame) issues += "لا توجد عناصر لعب أو تحكم"
            }
            if (isGame && !json.optBoolean("changed")) issues += "لا استجابة للنقر واللمس والأسهم"
        }
        val found = errors.toList()
        val report = if (issues.isEmpty() && found.isEmpty()) {
            "✅ نجح الاختبار · $fps FPS"
        } else {
            "⚠️ " + (issues + found.take(2)).joinToString("، ") + " · $fps FPS"
        }
        done(report, found, issues)
    }

    AndroidView(
        modifier = Modifier.fillMaxWidth().height(220.dp).clipToBounds(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = WebViewClient()
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        val text = message.message()
                        if (text.startsWith(TAG)) {
                            if (result == null) result = text.removePrefix(TAG)
                        } else if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR &&
                            // أخطاء سببها المدخلات المصطنعة وليست أعطالاً في المشروع.
                            "NotAllowedError" !in text && "PointerCapture" !in text && errors.size < 8
                        ) {
                            errors.add("$text (السطر ${message.lineNumber()})")
                        }
                        return true
                    }
                }
                // نطاق منفصل حتى لا يغيّر الاختبار أعلى نتيجة أو بيانات المستخدم.
                loadDataWithBaseURL("https://test.amine.local/", html, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() }
    )
}
