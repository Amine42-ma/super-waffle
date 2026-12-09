package com.amine.app.di

import android.content.Context
import com.amine.app.ai.AiClient
import com.amine.app.ai.SmartAiClient
import com.amine.app.data.project.ProjectRepository
import com.amine.app.data.settings.SettingsRepository
import com.amine.app.engine.PlannerEngine
import com.amine.app.engine.ProjectRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** حاوية بسيطة لتجميع المكونات (بديل خفيف عن Hilt). */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsRepository = SettingsRepository(appContext)
    val projectRepository = ProjectRepository(appContext)
    /** مفتاحك أولاً، وإن غاب أو فشل فالذكاء المجاني تلقائياً. */
    val aiClient: AiClient = SmartAiClient()

    val speaker = com.amine.app.voice.Speaker(appContext)
    val events = com.amine.app.data.EventLog(appContext, speaker)

    val notifications = com.amine.app.service.Notifications(appContext)

    val planner = PlannerEngine(aiClient, settingsRepository, projectRepository)
    val runner = ProjectRunner(appScope, projectRepository, settingsRepository, aiClient, events) { id ->
        com.amine.app.service.BuildService.start(appContext, id)
    }

    init {
        appScope.launch { projectRepository.loadAll() }
    }
}
