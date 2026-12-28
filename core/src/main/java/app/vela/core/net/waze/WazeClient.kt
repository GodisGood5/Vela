package app.vela.core.net.waze

import app.vela.core.model.LatLng
import java.util.Random

interface WazeStore {
    fun readPass(): WazeSession.Pass?
    fun writePass(pass: WazeSession.Pass?)
    fun passCount(day: Long): Int
    fun incrementPassCount(day: Long)
    fun rotationDay(): Long
    fun setRotationDay(day: Long)
    fun cachedAlerts(): List<WazeAlert>
    fun writeCachedAlerts(alerts: List<WazeAlert>)
}

sealed interface WazeError {
    data class Protocol(val detail: String) : WazeError
    data class PassRejected(val detail: String) : WazeError
    data class ReloginRequired(val detail: String) : WazeError
    data class Transient(val detail: String, val code: Int? = null) : WazeError
    data object PassBudgetExceeded : WazeError
}

sealed interface WazeResult<out T> {
    data class Success<T>(val value: T) : WazeResult<T>
    data class Error(val error: WazeError) : WazeResult<Nothing>
}

class WazeClient(
    private val store: WazeStore,
    private val device: Device,
    private val rotate: () -> Unit,
    private val session: WazeSession = WazeSession(device = device),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val onError: (WazeError) -> Unit = {},
    private val onParsedAlerts: (Int) -> Unit = {},
) {
    private val cloak = LocationCloak(defaultCloakSeed(device.installationId))
    private val dailyRotation = WazeDailyRotation(store) { rotate() }

    @Synchronized
    fun poll(
        viewport: DoubleArray,
        location: LatLng,
        routeSamples: List<LatLng> = emptyList(),
    ): WazeResult<List<WazeAlert>> {
        if (viewport.size < 4) return error(WazeError.Protocol("Invalid viewport"))
        rotateIfDue()
        var pass = store.readPass()
        if (pass == null) {
            val day = utcDay(nowMillis())
            if (store.passCount(day) >= WazeConstants.PASS_BUDGET_PER_DAY) return error(WazeError.PassBudgetExceeded)
            pass = session.register(cloak.apply(location))
                ?: return error(WazeError.Transient("Could not register a Waze pass"))
            store.incrementPassCount(day)
            store.writePass(pass)
        }
        val result = session.query(pass, viewport, cloak.apply(location), routeSamples)
        onParsedAlerts(result.parsedCount)
        val failure = result.failure
        if (failure != null) {
            val mapped = failure.toClientError()
            if (failure is WazeCodec.Failure.PassRejected) {
                store.writePass(null)
                session.forget()
            }
            if (failure is WazeCodec.Failure.Relogin) {
                session.login(pass, cloak.apply(location)).takeIf { it != null }?.let {
                    if (it is WazeCodec.Failure.PassRejected) {
                        store.writePass(null)
                        session.forget()
                    }
                    return error(it.toClientError())
                }
                val retry = session.query(pass, viewport, cloak.apply(location), routeSamples)
                onParsedAlerts(retry.parsedCount)
                if (retry.failure == null) {
                    val merged = merge(store.cachedAlerts(), retry, nowMillis())
                    store.writeCachedAlerts(merged)
                    return WazeResult.Success(merged)
                }
                return error(retry.failure.toClientError())
            }
            return error(mapped)
        }
        val merged = merge(store.cachedAlerts(), result, nowMillis())
        store.writeCachedAlerts(merged)
        return WazeResult.Success(merged)
    }

    @Synchronized
    fun forgetPass() {
        store.writePass(null)
        session.forget()
    }

    private fun rotateIfDue() {
        if (dailyRotation.check(utcDay(nowMillis()))) {
            store.writePass(null)
            session.forget()
        }
    }

    private fun error(error: WazeError): WazeResult.Error {
        onError(error)
        return WazeResult.Error(error)
    }

    private fun merge(old: List<WazeAlert>, parsed: WazeCodec.Parsed, now: Long): List<WazeAlert> {
        val byId = old.filter { it.isVisible(now) }.associateByTo(LinkedHashMap()) { it.uuid }
        parsed.removals.forEach(byId::remove)
        parsed.alerts.forEach { byId[it.uuid] = it }
        return byId.values.filter { it.isVisible(now) }
    }

    private fun WazeCodec.Failure.toClientError(): WazeError = when (this) {
        is WazeCodec.Failure.Relogin -> WazeError.ReloginRequired(detail)
        is WazeCodec.Failure.PassRejected -> WazeError.PassRejected(detail)
        is WazeCodec.Failure.Transient -> WazeError.Transient(detail, code)
        is WazeCodec.Failure.Other -> WazeError.Protocol(detail)
    }

    companion object {
        fun utcDay(nowMillis: Long): Long = Math.floorDiv(nowMillis, 86_400_000L)
        fun defaultCloakSeed(seed: String): Long = seed.hashCode().toLong() xor 0x57415a45434c4f41L

        fun cloak(point: LatLng, seed: Long): LatLng = LocationCloak(seed).apply(point)
    }
}

class WazeDailyRotation(private val store: WazeStore, private val rotate: () -> Unit) {
    @Synchronized
    fun check(day: Long): Boolean {
        if (store.rotationDay() == day) return false
        rotate()
        store.setRotationDay(day)
        return true
    }
}

/** Coarse 1 km grid cell center with a 250 m hysteresis band to prevent boundary flapping. */
class LocationCloak(seed: Long) {
    private val random = Random(seed)
    private val latitudeGridOffsetM = random.nextDouble() * 1000.0
    private val longitudeGridOffsetM = random.nextDouble() * 1000.0
    private var cellLat: Double? = null
    private var cellLng: Double? = null

    fun apply(point: LatLng): LatLng {
        val currentLat = cellLat
        val currentLng = cellLng
        val latMeters = 111_320.0
        val lngMeters = (111_320.0 * kotlin.math.cos(Math.toRadians(point.lat))).coerceAtLeast(1.0)
        val centerLat = currentLat ?: cellCenter(point.lat, latMeters, latitudeGridOffsetM)
        val centerLng = currentLng ?: cellCenter(point.lng, lngMeters, longitudeGridOffsetM)
        val distance = kotlin.math.hypot(
            (point.lat - centerLat) * latMeters,
            (point.lng - centerLng) * lngMeters,
        )
        if (currentLat == null || currentLng == null || distance > 750.0) {
            cellLat = cellCenter(point.lat, latMeters, latitudeGridOffsetM)
            cellLng = cellCenter(point.lng, lngMeters, longitudeGridOffsetM)
        }
        return LatLng(cellLat ?: centerLat, cellLng ?: centerLng)
    }

    private fun cellCenter(coordinate: Double, metersPerDegree: Double, gridOffsetM: Double): Double =
        (kotlin.math.round((coordinate * metersPerDegree - gridOffsetM) / 1000.0) * 1000.0 + gridOffsetM) /
            metersPerDegree
}
