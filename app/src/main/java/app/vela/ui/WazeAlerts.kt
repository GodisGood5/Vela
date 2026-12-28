package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.net.waze.WazeAlert
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object WazeAlerts {
    val enabled = mutableStateOf(false)
    val consented = mutableStateOf(false)
    val lastError = mutableStateOf<String?>(null)
    val parsedCount = mutableStateOf(0)
    val cachedCount = mutableStateOf(0)
    val visibleCount = mutableStateOf(0)
    val selectedAlert = mutableStateOf<WazeAlert?>(null)
    private val _alerts = MutableStateFlow<List<WazeAlert>>(emptyList())
    val alerts = _alerts.asStateFlow()

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        consented.value = prefs.getBoolean(CONSENT, false)
        enabled.value = consented.value && prefs.getBoolean(ENABLED, false)
    }

    fun consentAndEnable(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(CONSENT, true).putBoolean(ENABLED, true).apply()
        consented.value = true
        enabled.value = true
    }

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, value).apply()
        enabled.value = value && consented.value
        if (!enabled.value) {
            publish(emptyList())
            selectedAlert.value = null
        }
    }

    internal fun publish(alerts: List<WazeAlert>) {
        _alerts.value = alerts
        val now = System.currentTimeMillis()
        visibleCount.value = alerts.count { it.isVisible(now) }
    }

    private const val PREFS = "vela_settings"
    private const val CONSENT = "waze_alerts_consent"
    private const val ENABLED = "waze_alerts_enabled"
}
