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
    enum class Kind { POLICE, CRASH, HAZARD }

    val kind: Kind? get() = when (type) {
        2 -> Kind.POLICE
        3 -> Kind.CRASH
        6 -> Kind.HAZARD
        13 -> Kind.HAZARD
        else -> null
    }

    fun isVisible(nowMillis: Long): Boolean {
        val ttl = if (type == 6) WazeConstants.HAZARD_TTL_MS else WazeConstants.ALERT_TTL_MS
        val age = nowMillis - reportedAtMillis
        return kind != null && age in 0..ttl &&
            !(thumbsUp == 0 && age > WazeConstants.WEAK_TTL_MS) &&
            (type != 6 || subtype != null && subtype in WazeConstants.HAZARD_SUBTYPES)
    }

    fun opacity(nowMillis: Long): Float {
        val ttl = if (type == 6) WazeConstants.HAZARD_TTL_MS else WazeConstants.ALERT_TTL_MS
        return (1f - ((nowMillis - reportedAtMillis).coerceAtLeast(0L).toFloat() / ttl)).coerceIn(0.2f, 1f)
    }
}
