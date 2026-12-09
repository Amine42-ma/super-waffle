package com.amine.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.amine.app.AmineApp
import com.amine.app.ai.ErrorKind
import com.amine.app.data.model.ProjectState
import com.amine.app.data.model.firstPendingIndex
import com.amine.app.engine.userAction
import com.amine.app.ui.common.toErrorKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * تُبقي التطبيق حياً أثناء عمل ProjectRunner (حلقة الـ API) والشاشة مقفلة،
 * وتعرض التقدم، وتنبّه عند التوقف، ثم تُنهي نفسها.
 */
class BuildService : Service() {
    private val container by lazy { (application as AmineApp).container }
    private val scope = MainScope()
    private var watcher: Job? = null
    private var lastStartId = 0
    private var projectId: String? = null
    private var pausedFromNotification = false
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "amine:build")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val runner = container.runner
        val id = intent?.getStringExtra(EXTRA_PROJECT) ?: runner.live.value.projectId
        projectId = runner.live.value.projectId ?: id
        pausedFromNotification = intent?.action == ACTION_PAUSE

        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                Notifications.PROGRESS_ID,
                container.notifications.progress(projectId.orEmpty(), "أمين", "جاري البناء…"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else 0
            )
        }.isSuccess
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_PAUSE -> runner.stop()
            ACTION_RESUME -> id?.let { runner.launch(it) }
        }
        watcher?.cancel()
        watcher = scope.launch { watch() }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        combine(
            container.runner.live.map { it.copy(receivedChars = 0) }.distinctUntilChanged(),
            container.projectRepository.projects
        ) { live, projects -> live to projects }.collectLatest { (live, projects) ->
            if (live.running) {
                val project = projects.firstOrNull { it.id == live.projectId } ?: return@collectLatest
                projectId = project.id
                wakeLock.acquire(WAKE_TIMEOUT_MS)
                container.notifications.clearAlert()
                val index = if (live.stepIndex >= 0) live.stepIndex else project.firstPendingIndex()
                container.notifications.update(
                    container.notifications.progress(
                        project.id,
                        project.name,
                        "جاري بناء الخطوة ${index + 1} من ${project.steps.size}"
                    )
                )
            } else {
                // مهلة قصيرة: قد يبدأ تنفيذ جديد فوراً (طلب وافقت عليه).
                delay(800)
                finish(projects.firstOrNull { it.id == projectId })
            }
        }
    }

    private fun finish(project: ProjectState?) {
        if (project != null) {
            val hidden = !AppState.visible
            val notify = container.notifications
            val kind = project.lastErrorKind.toErrorKind()
            val proposal = project.proposal
            when {
                project.lastError != null -> if (hidden) {
                    notify.alert(
                        project.id,
                        "أحتاج تدخلك: ${project.name}",
                        if (kind == ErrorKind.NEEDS_USER) project.lastError else userAction(kind),
                        resume = kind != ErrorKind.NEEDS_USER
                    )
                }
                proposal != null -> if (hidden) {
                    notify.alert(project.id, "بانتظار موافقتك: ${project.name}", proposal.title)
                }
                project.firstPendingIndex() < 0 -> if (hidden) {
                    notify.alert(project.id, "اكتمل البناء: ${project.name}", "اضغط لفتح المعاينة.", preview = true)
                }
                hidden || pausedFromNotification ->
                    notify.alert(project.id, "متوقف مؤقتاً: ${project.name}", "اضغط متابعة للإكمال.", resume = true, quiet = true)
            }
        }
        release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    /** أندرويد 15 يحدد خدمات dataSync بنحو 6 ساعات في اليوم. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        container.runner.stop()
        container.notifications.alert(
            projectId.orEmpty(),
            "توقف البناء",
            "بلغ أندرويد حد العمل في الخلفية. افتح أمين ثم اضغط متابعة."
        )
        stopSelf()
    }

    private fun release() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    override fun onDestroy() {
        scope.cancel()
        release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROJECT = "projectId"
        const val ACTION_PAUSE = "com.amine.app.PAUSE"
        const val ACTION_RESUME = "com.amine.app.RESUME"
        private const val WAKE_TIMEOUT_MS = 30 * 60 * 1000L

        fun start(context: Context, projectId: String) {
            // قد يرفض أندرويد البدء من الخلفية؛ يستمر التنفيذ عندها دون الخدمة.
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, BuildService::class.java).putExtra(EXTRA_PROJECT, projectId)
                )
            }
        }
    }
}
