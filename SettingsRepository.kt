package com.amine.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.amine.app.data.model.AiMode
import com.amine.app.data.model.ApiFormat
import com.amine.app.data.model.ApiSettings
import com.amine.app.data.model.CustomProvider
import com.amine.app.data.model.DEFAULT_MAX_TOKENS
import com.amine.app.data.model.DEFAULT_MODEL
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "amine_settings")

/** حفظ إعدادات الـ API محلياً على الجهاز (DataStore). */
class SettingsRepository(context: Context) {

    private val store = context.applicationContext.settingsStore

    private object Keys {
        val API_KEY = stringPreferencesKey("api_key")
        val MODEL = stringPreferencesKey("model")
        val ENDPOINT = stringPreferencesKey("endpoint")
        val FORMAT = stringPreferencesKey("format")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val CUSTOM_PROVIDERS = stringPreferencesKey("custom_providers")
        val USE_FREE = booleanPreferencesKey("use_free")
        val MODE = stringPreferencesKey("ai_mode")
        val FREE_SEES_SCREEN = booleanPreferencesKey("free_sees_screen")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val customListSerializer = ListSerializer(CustomProvider.serializer())

    private fun decodeCustom(raw: String?): List<CustomProvider> =
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString(customListSerializer, raw) }.getOrDefault(emptyList())

    private fun sameName(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    val settings: Flow<ApiSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            val format = runCatching { ApiFormat.valueOf(p[Keys.FORMAT] ?: "") }
                .getOrDefault(ApiFormat.ANTHROPIC)
            ApiSettings(
                apiKey = p[Keys.API_KEY] ?: "",
                model = p[Keys.MODEL] ?: DEFAULT_MODEL,
                endpoint = p[Keys.ENDPOINT] ?: format.defaultEndpoint,
                format = format,
                maxTokens = p[Keys.MAX_TOKENS] ?: DEFAULT_MAX_TOKENS,
                // الإعداد القديم (use_free) يتحول تلقائياً: مطفأ = «مفتاحي فقط»، وغيره = «الاثنان معاً».
                mode = runCatching { AiMode.valueOf(p[Keys.MODE] ?: "") }
                    .getOrElse { if (p[Keys.USE_FREE] == false) AiMode.KEY_ONLY else AiMode.BOTH },
                freeSeesScreen = p[Keys.FREE_SEES_SCREEN] ?: false
            )
        }

    suspend fun current(): ApiSettings = settings.first()

    /** المزودون المخصصون الذين أضافهم المستخدم (يُحفظون على الجهاز فقط). */
    val customProviders: Flow<List<CustomProvider>> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p -> decodeCustom(p[Keys.CUSTOM_PROVIDERS]) }

    suspend fun customProvidersNow(): List<CustomProvider> = customProviders.first()

    /** يضيف المزود، أو يحدّثه إن وُجد مزود بنفس الاسم. */
    suspend fun saveCustomProvider(provider: CustomProvider) {
        store.edit { p ->
            val list = decodeCustom(p[Keys.CUSTOM_PROVIDERS])
                .filterNot { sameName(it.name, provider.name) } + provider
            p[Keys.CUSTOM_PROVIDERS] = json.encodeToString(customListSerializer, list)
        }
    }

    suspend fun deleteCustomProvider(name: String) {
        store.edit { p ->
            val list = decodeCustom(p[Keys.CUSTOM_PROVIDERS]).filterNot { sameName(it.name, name) }
            p[Keys.CUSTOM_PROVIDERS] = json.encodeToString(customListSerializer, list)
        }
    }

    suspend fun save(s: ApiSettings) {
        store.edit { p ->
            p[Keys.API_KEY] = s.apiKey
            p[Keys.MODEL] = s.model
            p[Keys.ENDPOINT] = s.endpoint
            p[Keys.FORMAT] = s.format.name
            p[Keys.MAX_TOKENS] = s.maxTokens
            p[Keys.MODE] = s.mode.name
            p[Keys.FREE_SEES_SCREEN] = s.freeSeesScreen
        }
    }
}
