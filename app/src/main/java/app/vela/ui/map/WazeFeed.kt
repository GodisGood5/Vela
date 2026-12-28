package app.vela.ui.map

import android.content.Context
import android.util.DisplayMetrics
import app.vela.core.model.LatLng
import app.vela.core.net.waze.Device
import app.vela.core.net.waze.WazeAlert
import app.vela.core.net.waze.WazeClient
import app.vela.core.net.waze.WazeResult
import app.vela.core.net.waze.WazeSession
import app.vela.core.net.waze.WazeStore
import app.vela.ui.WazeAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.random.Random

object WazeFeed {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    @Volatile private var visible = false
    private var viewport: DoubleArray? = null
    private var location: LatLng? = null
    private var routeSamples: List<LatLng> = emptyList()
    private var client: WazeClient? = null
    private var store: WazeStore? = null

    @Synchronized
    fun init(appContext: Context) {
        if (client != null) return
        val prefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        val backingStore = PrefsWazeStore(prefs)
        store = backingStore
        val device = realDevice(appContext)
        client = WazeClient(
            store = backingStore,
            device = device,
            rotate = { app.vela.core.diag.DiagLog.shared?.record("waze_rotation", "Daily Waze pass rotation") },
            onParsedAlerts = { WazeAlerts.parsedCount.value += it },
            onError = { error ->
                val text = error.toString()
                WazeAlerts.lastError.value = text
                app.vela.core.diag.DiagLog.shared?.record("waze_error", error.javaClass.simpleName, text.take(160))
            },
        )
        val cached = backingStore.cachedAlerts()
        WazeAlerts.cachedCount.value = cached.size
        if (WazeAlerts.enabled.value) WazeAlerts.publish(cached)
    }

    @Synchronized
    fun setMapVisible(value: Boolean) {
        visible = value
        if (value) startPoller() else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    @Synchronized
    fun setViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        viewport = doubleArrayOf(south, west, north, east, zoom)
    }

    @Synchronized
    fun setLocation(point: LatLng?) {
        location = point
    }

    @Synchronized
    fun setRouteSamples(samples: List<LatLng>) {
        routeSamples = samples.take(app.vela.core.net.waze.WazeConstants.MAX_ROUTE_SAMPLES)
    }

    @Synchronized
    fun forgetPass() {
        client?.forgetPass()
    }

    private fun startPoller() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                if (visible && WazeAlerts.enabled.value && WazeAlerts.consented.value) {
                    val v = synchronized(this@WazeFeed) { viewport?.copyOf() }
                    val loc = synchronized(this@WazeFeed) { location }
                    val route = synchronized(this@WazeFeed) { routeSamples.toList() }
                    val activeClient = synchronized(this@WazeFeed) { client }
                    val activeStore = synchronized(this@WazeFeed) { store }
                    if (v != null && loc != null && activeClient != null && activeStore != null) {
                        WazeAlerts.parsedCount.value = 0
                        when (val result = activeClient.poll(v, loc, route)) {
                            is WazeResult.Success -> {
                                WazeAlerts.lastError.value = null
                                WazeAlerts.publish(result.value)
                            }
                            is WazeResult.Error -> Unit
                        }
                        val cachedCount = activeStore.cachedAlerts().size
                        WazeAlerts.cachedCount.value = cachedCount
                        val now = System.currentTimeMillis()
                        val visibleCount = WazeAlerts.alerts.value.count { it.isVisible(now) }
                        WazeAlerts.visibleCount.value = visibleCount
                        android.util.Log.i(
                            "WazeRT",
                            "poll: parsed=${WazeAlerts.parsedCount.value} cache=$cachedCount visible=$visibleCount",
                        )
                        delay(Random.nextLong(45_000L, 75_001L))
                    } else delay(1_000L)
                } else {
                    if (!WazeAlerts.enabled.value) WazeAlerts.publish(emptyList())
                    delay(1_000L)
                }
            }
        }
    }

    private fun realDevice(context: Context): Device {
        val metrics: DisplayMetrics = context.resources.displayMetrics
        return Device.real(
            android.os.Build.MANUFACTURER.orEmpty(),
            android.os.Build.MODEL.orEmpty(),
            android.os.Build.VERSION.RELEASE.orEmpty(),
            metrics.widthPixels,
            metrics.heightPixels,
            System.currentTimeMillis(),
            UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),
        )
    }
}

class PrefsWazeStore(private val prefs: android.content.SharedPreferences) : WazeStore {
    override fun readPass(): WazeSession.Pass? {
        val username = prefs.getString(PASS_USER, null) ?: return null
        val password = prefs.getString(PASS_SECRET, null) ?: return null
        return WazeSession.Pass(username, password)
    }

    override fun writePass(pass: WazeSession.Pass?) {
        prefs.edit().apply {
            if (pass == null) remove(PASS_USER).remove(PASS_SECRET)
            else putString(PASS_USER, pass.username).putString(PASS_SECRET, pass.password)
        }.apply()
    }

    override fun passCount(day: Long): Int =
        if (prefs.getLong(PASS_DAY, Long.MIN_VALUE) == day) prefs.getInt(PASS_COUNT, 0) else 0

    override fun incrementPassCount(day: Long) {
        val count = passCount(day)
        prefs.edit().putLong(PASS_DAY, day).putInt(PASS_COUNT, count + 1).apply()
    }

    override fun rotationDay(): Long = prefs.getLong(ROTATION_DAY, Long.MIN_VALUE)
    override fun setRotationDay(day: Long) { prefs.edit().putLong(ROTATION_DAY, day).apply() }
    override fun cachedAlerts(): List<WazeAlert> =
        prefs.getString(ALERTS, null)?.lineSequence()?.mapNotNull(::decodeAlert)?.toList().orEmpty()

    override fun writeCachedAlerts(alerts: List<WazeAlert>) {
        val text = alerts.joinToString("\n") {
            listOf(it.uuid, it.type, it.subtype ?: -1, it.location.lat, it.location.lng, it.reportedAtMillis, it.thumbsUp).joinToString("|")
        }
        prefs.edit().putString(ALERTS, text).apply()
    }

    private fun decodeAlert(line: String): WazeAlert? {
        val p = line.split('|')
        if (p.size != 7) return null
        return runCatching {
            WazeAlert(p[0], p[1].toInt(), p[2].toInt().takeIf { it >= 0 }, LatLng(p[3].toDouble(), p[4].toDouble()), p[5].toLong(), p[6].toInt())
        }.getOrNull()
    }

    private companion object {
        const val PASS_USER = "waze_pass_user"
        const val PASS_SECRET = "waze_pass_secret"
        const val PASS_DAY = "waze_pass_day"
        const val PASS_COUNT = "waze_pass_count"
        const val ROTATION_DAY = "waze_rotation_day"
        const val ALERTS = "waze_alerts_cache"
    }
}
