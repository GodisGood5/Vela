package app.vela.core.net.waze

import app.vela.core.model.LatLng

object WazeConstants {
    const val VERSION = "5.17.1.0"
    const val STATIC_PATH = "/rtserver/distrib/static"
    const val LOGIN_PATH = "/rtserver/distrib/login"
    const val COMMAND_PATH = "/rtserver/distrib/command"
    const val NETWORK_VERSION = "3"
    const val LOGIN_WAIT_MS = "8500"
    const val COMMAND_WAIT_MS = "10500"
    const val ALERT_TTL_MS = 45 * 60_000L
    const val HAZARD_TTL_MS = 30 * 60_000L
    const val WEAK_TTL_MS = 20 * 60_000L
    const val ROUTE_SAMPLE_INTERVAL_M = 10_000.0
    const val MAX_ROUTE_SAMPLES = 12
    const val ROUTE_QUERY_RADIUS_M = 5_000.0
    const val PASS_BUDGET_PER_DAY = 2

    object FieldNumber {
        const val BATCH_ELEMENT = 1001
        const val OLD_COMMAND = 2001
        const val ERROR = 2003
        const val CLIENT_INFO = 2184
        const val REGISTER = 2219
        const val REGISTER_SUCCESSFUL = 2220
        const val LOGIN_ERROR = 2224
        const val LOGIN_REQUEST = 2744
        const val LOGIN_RESPONSE = 2745
        const val ADD_ALERT_ACTION = 2708
        const val REPORT_ADS_SETTING = 2108
    }

    val HOSTS = listOf("rt-xlb-am.waze.com", "rt-xlb-il.waze.com", "rt-xlb-row.waze.com")

    @Suppress("UNUSED_PARAMETER")
    fun shown(type: Int, subtype: Int? = null): Boolean = type in setOf(2, 3, 6, 8, 11, 13)

    /** Host geography is an observed assumption, not a published Waze contract. */
    fun host(point: LatLng): String = when {
        point.lat in 29.0..34.5 && point.lng in 34.0..36.5 -> HOSTS[1]
        point.lat in 5.0..85.0 && point.lng in -170.0..-50.0 -> HOSTS[0]
        else -> HOSTS[2]
    }
}

/** Platform details supplied by :app. The core module stays free of Android types. */
data class Device(
    val manufacturer: String,
    val model: String,
    val osVersion: String,
    val widthPx: Int,
    val heightPx: Int,
    val currentTimeMillis: Long,
    val installationId: String,
    val sessionUuid: String,
    val locale: String = "en",
) {
    companion object {
        fun real(
            manufacturer: String,
            model: String,
            osVersion: String,
            widthPx: Int,
            heightPx: Int,
            nowMillis: Long,
            installationId: String,
            sessionUuid: String,
        ) = Device(manufacturer, model, osVersion, widthPx, heightPx, nowMillis, installationId, sessionUuid)
    }
}
