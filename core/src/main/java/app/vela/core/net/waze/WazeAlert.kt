package app.vela.core.net.waze

import app.vela.core.model.LatLng

data class WazeAlert(
    val uuid: String,
    val type: Int,
    val subtype: Int?,
    val location: LatLng,
    val reportedAtMillis: Long,
    val thumbsUp: Int,
) {
    enum class Kind { POLICE, CRASH, HAZARD, CAMERA, CONSTRUCTION, CLOSURE }

    val kind: Kind? get() = when (type) {
        2 -> Kind.POLICE
        3 -> Kind.CRASH
        6 -> Kind.HAZARD
        8 -> Kind.CONSTRUCTION
        11 -> Kind.CAMERA
        13 -> Kind.CLOSURE
        else -> null
    }

    val displayName: String get() = when (type) {
        2 -> "Police"
        3 -> "Crash"
        6 -> "Hazard"
        8 -> "Construction"
        11 -> "Fixed speed camera"
        13 -> "Road closed"
        else -> "Alert"
    }

    val subtypeName: String get() = when (subtype) {
        604 -> "Pothole"
        605 -> "Object on road"
        607 -> "Stopped vehicle"
        608 -> "Animal on road"
        621 -> "Missing sign"
        622 -> "Road hazard"
        623 -> "Road hazard"
        625 -> "Road hazard"
        else -> displayName
    }

    fun isVisible(nowMillis: Long): Boolean {
        val ttl = if (type == 6) WazeConstants.HAZARD_TTL_MS else WazeConstants.ALERT_TTL_MS
        val age = nowMillis - reportedAtMillis
        val weakExpired = thumbsUp == 0 && type != 11 && type != 13 && age > WazeConstants.WEAK_TTL_MS
        return WazeConstants.shown(type, subtype) && age in 0..ttl && !weakExpired
    }

    fun opacity(nowMillis: Long): Float {
        val ttl = if (type == 6) WazeConstants.HAZARD_TTL_MS else WazeConstants.ALERT_TTL_MS
        return (1f - ((nowMillis - reportedAtMillis).coerceAtLeast(0L).toFloat() / ttl)).coerceIn(0.2f, 1f)
    }
}
