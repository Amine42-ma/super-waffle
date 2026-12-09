package com.amine.app.ui.settings

import com.amine.app.assistant.AssistantCard
import com.amine.app.service.BackgroundCard
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.AiMode
import com.amine.app.data.model.API_PRESETS
import com.amine.app.data.model.ApiFormat
import com.amine.app.ui.common.LtrTextField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val customs by viewModel.customProviders.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var autoStartTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { message -> snackbar.showSnackbar(message) }
    }
    LaunchedEffect(Unit) {
        viewModel.assistantReady.collect { autoStartTick++ }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إعدادات الـ API") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("إعداد جاهز (يملأ الرابط والنموذج تلقائياً)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                API_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = !form.customMode && form.endpoint.trim() == preset.endpoint && form.format == preset.format,
                        onClick = { viewModel.onPreset(preset) },
                        label = { Text(preset.label) }
                    )
                }
            }

            Text("مزوّد مخصص (أي موقع تختاره أنت)", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                customs.forEach { p ->
                    FilterChip(
                        selected = form.customMode && form.providerName.trim().equals(p.name, ignoreCase = true),
                        onClick = { viewModel.onPickCustom(p) },
                        label = { Text(p.name) }
                    )
                }
                FilterChip(
                    selected = form.customMode &&
                        customs.none { it.name.equals(form.providerName.trim(), ignoreCase = true) },
                    onClick = viewModel::onNewCustom,
                    label = { Text("＋ مزود جديد") }
                )
            }

            if (form.customMode) {
                OutlinedTextField(
                    value = form.providerName,
                    onValueChange = viewModel::onProviderName,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("اسم المزود") },
                    singleLine = true,
                    supportingText = { Text("اكتب أي اسم لتجده في القائمة أعلاه. اتركه فارغاً لاستعماله دون حفظه.") }
                )
            }

            Text("نوع المزود", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ApiFormat.entries.forEach { format ->
                    FilterChip(
                        selected = form.format == format,
                        onClick = { viewModel.onFormat(format) },
                        label = { Text(format.label) }
                    )
                }
            }

            Text(
                "أغلب المواقع الوسيطة تعمل بخيار «متوافق مع OpenAI» حتى مع نماذج Claude.",
                style = MaterialTheme.typography.bodySmall
            )

            LtrTextField(
                value = form.apiKey,
                onValueChange = viewModel::onApiKey,
                label = "مفتاح API",
                secret = true,
                hint = "يمكنك تغييره في أي وقت عند انتهاء الرصيد، ثم المتابعة من نفس الخطوة."
            )

            LtrTextField(
                value = form.model,
                onValueChange = viewModel::onModel,
                label = "اسم النموذج (Model)",
                error = form.modelError,
                hint = "اكتب اسم أي نموذج، أو اختره من قائمة المزود."
            )
            OutlinedButton(
                onClick = viewModel::fetchModels,
                enabled = !form.loadingModels,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (form.loadingModels) "جارٍ جلب النماذج…" else "اختيار نموذج من المزود")
            }
            if (form.models.isNotEmpty()) {
                ModelPickerDialog(form.models, viewModel::pickModel, viewModel::closeModels)
            }

            LtrTextField(
                value = form.endpoint,
                onValueChange = viewModel::onEndpoint,
                label = "رابط الـ API (Endpoint)",
                keyboardType = KeyboardType.Uri,
                error = form.endpointError,
                hint = if (form.customMode) "الرابط الكامل الذي يعطيك إياه موقعك، مثل https://example.com/v1/chat/completions" else null
            )

            LtrTextField(
                value = form.maxTokens,
                onValueChange = viewModel::onMaxTokens,
                label = "الحد الأقصى للتوكنز في الرد",
                keyboardType = KeyboardType.Number,
                error = form.tokensError,
                hint = "حتى 10 ملايين. يتابع الرد الطويل تلقائياً على دفعات، وكلها تُخصم من رصيدك."
            )

            Text("وضع الذكاء", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiMode.entries.forEach { m ->
                    FilterChip(
                        selected = form.mode == m,
                        onClick = { viewModel.onMode(m) },
                        label = { Text(m.label) }
                    )
                }
            }
            Text(
                form.mode.hint + if (form.mode != AiMode.KEY_ONLY) {
                    " الذكاء المجاني خدمات عامة قد تتغير أو تتوقف أو تحدّ الاستخدام، وجودتها أقل من مفتاحك."
                } else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (form.mode != AiMode.KEY_ONLY) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("السماح للمجاني برؤية الشاشة وملفاتك", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "مطفأ افتراضياً: دونه يكتب المجاني ويجيب وينفذ الأوامر البسيطة، لكنه لا يتحكم بالتطبيقات خطوة بخطوة، " +
                                "لأن ذلك يرسل نصوص شاشتك إلى خدمة عامة مجهولة. فعّله فقط إن كنت ترضى بذلك.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = form.freeSeesScreen, onCheckedChange = viewModel::onFreeSeesScreen)
                }
            }

            Button(onClick = viewModel::save, modifier = Modifier.fillMaxWidth()) {
                Text("حفظ الإعدادات")
            }

            if (form.customMode && customs.any { it.name.equals(form.providerName.trim(), ignoreCase = true) }) {
                OutlinedButton(onClick = viewModel::deleteCurrentCustom, modifier = Modifier.fillMaxWidth()) {
                    Text("حذف هذا المزود من القائمة")
                }
            }

            Text(
                "تُحفظ الإعدادات ومفتاح الـ API على جهازك فقط، ولا يُرسل المفتاح إلا إلى الرابط الذي تحدده هنا.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AssistantCard(autoStartTick)

            BackgroundCard()
        }
    }
}

/** نافذة بحث واختيار من كل نماذج المزود، دون أي تقييد باسم شركة. */
@Composable
private fun ModelPickerDialog(models: List<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = models.filter { it.contains(query.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اختر النموذج (${shown.size})") },
        text = {
            Column {
                LtrTextField(value = query, onValueChange = { query = it }, label = "بحث")
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(shown) { name ->
                        TextButton(onClick = { onPick(name) }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                name,
                                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
