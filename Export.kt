package com.amine.app.ui.common

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File

private fun write(context: Context, source: File, target: Uri) {
    context.contentResolver.openOutputStream(target)!!.use { out ->
        source.inputStream().use { it.copyTo(out) }
    }
}

private fun toast(context: Context, ok: Boolean) =
    Toast.makeText(context, if (ok) "تم حفظ الملف" else "تعذر حفظ الملف", Toast.LENGTH_LONG).show()

/** يحفظ مباشرة في «التنزيلات» (أندرويد 10+)، وعلى الأقدم يفتح منتقي الحفظ. */
@Composable
fun rememberExporter(): (File, String) -> Unit {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri ->
        if (uri != null) toast(context, runCatching { write(context, File(pending), uri) }.isSuccess)
    }
    return { source, projectName ->
        val name = projectName.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".html"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/html")
                }
                val uri = context.contentResolver
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                write(context, source, uri)
            }
            toast(context, result.isSuccess)
        } else {
            pending = source.absolutePath
            picker.launch(name)
        }
    }
}
