package com.amine.app.ui.preview

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.latestVersionFile
import com.amine.app.ui.common.rememberExporter
import com.amine.app.ui.monitor.MonitorViewModel
import com.amine.app.ui.monitor.RunStatus
import com.amine.app.voice.MuteButton
import kotlinx.coroutines.delay

private const val MAX_AUTO_FIXES = 3

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(viewModel: MonitorViewModel, onBack: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val project = ui.project ?: return
    val latest = project.latestVersionFile() ?: return
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = selected ?: latest
    var reload by remember { mutableIntStateOf(0) }
    val errors = remember(shown, reload) { mutableStateListOf<String>() }
    var auto by rememberSaveable { mutableStateOf(false) }
    var autoCount by rememberSaveable { mutableIntStateOf(0) }
    var autoTried by rememberSaveable { mutableStateOf("") }
    val running = ui.status == RunStatus.RUNNING
    val canFix = !running && !ui.otherProjectRunning && ui.apiConfigured && shown == latest
    val context = LocalContext.current
    val view = LocalView.current
    val export = rememberExporter()
    val versions = remember(project.updatedAt) { viewModel.versions() }
    val page by produceState<Pair<String, String>?>(null, shown) {
        value = shown to runCatching { viewModel.read(shown) }.getOrDefault("تعذر قراءة الملف")
    }

    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(shown, reload, errors.isNotEmpty()) {
        if (errors.isNotEmpty()) {
            val willFix = auto && canFix && autoTried != shown && autoCount < MAX_AUTO_FIXES
            viewModel.runtimeError(shown, errors.first(), willFix)
        }
    }

    // إصلاح تلقائي: مرة واحدة لكل نسخة، وبحد أقصى حتى لا يُستنزف الرصيد.
    LaunchedEffect(auto, canFix, errors.isNotEmpty(), shown) {
        if (auto && canFix && errors.isNotEmpty() && autoTried != shown && autoCount < MAX_AUTO_FIXES) {
            delay(2000)
            autoTried = shown
            autoCount++
            viewModel.fix(errors.toList())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المعاينة · $shown") },
                navigationIcon = { TextButton(onClick = onBack) { Text("رجوع") } },
                actions = {
                    MuteButton()
                    TextButton(onClick = { reload++ }) { Text("إعادة تشغيل") }
                }
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                versions.forEach { v ->
                    FilterChip(
                        selected = v == shown,
                        onClick = { selected = v.takeIf { it != latest } },
                        label = { Text(v.removeSuffix(".html")) }
                    )
                }
            }
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { export(viewModel.file(shown), project.name) }) { Text("حفظ في التنزيلات") }
                TextButton(onClick = { viewModel.shareLatest(context, shown) }) { Text("مشاركة") }
                if (shown != latest) {
                    TextButton(
                        enabled = !running,
                        onClick = { viewModel.restore(shown); selected = null }
                    ) { Text("استعادة") }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                val current = page
                if (current != null && current.first == shown) {
                    key(shown, reload) {
                        GameWebView("https://p${project.id}.amine.local/", current.second) { message ->
                            if (errors.size < 10 && message !in errors) errors.add(message)
                        }
                    }
                }
            }
            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("جاري البرمجة… ${ui.receivedChars} حرفاً", Modifier.weight(1f))
                    TextButton(onClick = viewModel::stop) { Text("إيقاف") }
                }
            }
            project.lastError?.let {
                Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("إصلاح تلقائي (حتى $MAX_AUTO_FIXES مرات)", Modifier.weight(1f))
                Switch(checked = auto, onCheckedChange = { auto = it; autoCount = 0; autoTried = "" })
            }
            if (errors.isNotEmpty()) {
                Column(
                    Modifier.heightIn(max = 90.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)
                ) {
                    errors.forEach {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(
                    onClick = { viewModel.fix(errors.toList()) },
                    enabled = canFix,
                    modifier = Modifier.fillMaxWidth().padding(8.dp)
                ) { Text("إصلاح الخطأ تلقائياً") }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun GameWebView(baseUrl: String, html: String, onError: (String) -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    // إيقاف الرسوم والصوت عند مغادرة التطبيق.
    LifecycleResumeEffect(web) {
        web?.onResume()
        onPauseOrDispose { web?.onPause() }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = WebViewClient()
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            onError("${message.message()} (السطر ${message.lineNumber()})")
                        }
                        return true
                    }
                }
                loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
                web = this
            }
        },
        onRelease = { it.destroy() }
    )
}
