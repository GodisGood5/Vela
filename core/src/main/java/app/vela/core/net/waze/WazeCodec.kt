package app.vela.core.net.waze

import app.vela.core.model.LatLng
import java.util.Base64

object WazeCodec {
    sealed interface Failure {
        data class Relogin(val detail: String) : Failure
        data class PassRejected(val detail: String) : Failure
        data class Transient(val detail: String, val code: Int? = null) : Failure
        data class Other(val detail: String) : Failure
    }

    data class Parsed(val alerts: List<WazeAlert>, val removals: Set<String>, val failure: Failure?)

    fun batch(elementNumber: Int, element: ByteArray): ByteArray =
        WazeWire.Writer().message(WazeConstants.FieldNumber.BATCH_ELEMENT,
            WazeWire.Writer().message(elementNumber, element).build()).build()

    fun protoLine(elementNumber: Int, element: ByteArray): String =
        "ProtoBase64," + Base64.getEncoder().encodeToString(batch(elementNumber, element))

    fun registerLine(): String = protoLine(WazeConstants.FieldNumber.REGISTER, byteArrayOf())

    fun registerSuccessful(username: String, password: String): ByteArray =
        WazeWire.Writer()
            .string(1, username)
            .string(2, password)
            .build()

    fun loginRequest(username: String, password: String): ByteArray {
        val credential = WazeWire.Writer().string(1, username).string(2, password).build()
        return WazeWire.Writer().message(1, credential).int32(3, 1).build()
    }

    fun uidHeader(sessionId: Long, secret: String): String {
        val uid = WazeWire.Writer().int64(1, sessionId).string(2, secret).build()
        return Base64.getEncoder().encodeToString(uid)
    }

    fun clientInfo(device: Device, lastPosition: LatLng): ByteArray {
        // Field ids for ClientInfo are inferred from the reference client; Waze does not publish
        // this message schema. Values and the observed display submessage are kept in one place.
        val display = WazeWire.Writer().int32(1, 2).int32(2, device.widthPx).int32(3, device.heightPx).build()
        return WazeWire.Writer()
            .int32(1, 234)
            .string(2, WazeConstants.VERSION)
            .message(3, coordinate(lastPosition))
            .string(4, device.manufacturer)
            .string(5, device.model)
            .string(6, device.osVersion)
            .string(7, device.locale)
            .string(8, device.installationId)
            .int32(9, 50)
            .int32(10, 1)
            .message(24, display)
            .string(12, "en")
            .string(13, device.sessionUuid)
            .int64(14, device.currentTimeMillis)
            .int32(15, 5)
            .build()
    }

    fun handshakeLines(device: Device, lastPosition: LatLng): List<String> = listOf(
        protoLine(WazeConstants.FieldNumber.CLIENT_INFO, clientInfo(device, lastPosition)),
        protoLine(WazeConstants.FieldNumber.REPORT_ADS_SETTING, WazeWire.Writer().int32(1, 0).build()),
    )

    fun queryLines(view: DoubleArray, location: LatLng): List<String> {
        require(view.size >= 4)
        val out = ArrayList<String>(12)
        for (factor in doubleArrayOf(1.0, 0.5, 0.25)) {
            val centerLat = (view[0] + view[2]) / 2
            val centerLng = (view[1] + view[3]) / 2
            val south = centerLat - 0.018 / 2 * factor
            val north = centerLat + 0.018 / 2 * factor
            val west = centerLng - 0.015 / 2 * factor
            val east = centerLng + 0.015 / 2 * factor
            out += "SeeMe,1,2,T,T,T,1,-1,1,7"
            out += "SetMood,1"
            out += "Location,${location.lng},${location.lat}"
            val corners = doubleArrayOf(west, south, east, south, east, north, west, north)
            out += "MapDisplayed,${corners.joinToString(",")},${(west + east) / 2},${(south + north) / 2},67186,${corners.joinToString(",")}"
        }
        return out
    }

    fun parse(lines: Iterable<String>, nowMillis: Long = System.currentTimeMillis()): Parsed {
        val alerts = LinkedHashMap<String, WazeAlert>()
        val removals = LinkedHashSet<String>()
        var failure: Failure? = null
        for (line in lines) {
            if (line.startsWith("RmAlert,")) {
                line.removePrefix("RmAlert,").takeIf(String::isNotBlank)?.let(removals::add)
                continue
            }
            if (!line.startsWith("ProtoBase64,")) continue
            val bytes = try {
                Base64.getDecoder().decode(line.removePrefix("ProtoBase64,"))
            } catch (_: IllegalArgumentException) {
                failure = failure ?: Failure.Other("Malformed Waze base64 reply")
                continue
            }
            val batchFields = try {
                WazeWire.read(bytes)
            } catch (_: IllegalArgumentException) {
                failure = failure ?: Failure.Other("Malformed Waze protobuf reply")
                continue
            }
            for (batchElement in WazeWire.all(batchFields, WazeConstants.FieldNumber.BATCH_ELEMENT)) {
                val element = runCatching { WazeWire.nested(batchElement) }.getOrNull() ?: continue
                val old = WazeWire.string(WazeWire.first(element, WazeConstants.FieldNumber.OLD_COMMAND))
                if (old?.startsWith("RmAlert,") == true) {
                    old.removePrefix("RmAlert,").takeIf(String::isNotBlank)?.let(removals::add)
                }
                WazeWire.first(element, WazeConstants.FieldNumber.ERROR)?.let { err ->
                    failure = failure ?: classifyError(WazeWire.nested(err))
                }
                val login = WazeWire.first(element, WazeConstants.FieldNumber.LOGIN_RESPONSE)
                if (login != null) {
                    val loginError = WazeWire.first(WazeWire.nested(login), 2)
                    if (loginError != null) {
                        val msg = WazeWire.first(WazeWire.nested(loginError), 2)?.value?.toString().orEmpty()
                        failure = failure ?: Failure.PassRejected(msg.ifBlank { "Waze login rejected the pass" })
                    }
                }
                val addAction = WazeWire.first(element, WazeConstants.FieldNumber.ADD_ALERT_ACTION) ?: continue
                val realtime = WazeWire.first(WazeWire.nested(addAction), 1) ?: continue
                parseAlert(WazeWire.nested(realtime))?.let { alert ->
                    if (alert.isVisible(nowMillis)) alerts[alert.uuid] = alert
                }
            }
        }
        removals.forEach(alerts::remove)
        return Parsed(alerts.values.toList(), removals, failure)
    }

    fun parseLogin(lines: Iterable<String>): Pair<Long, String>? {
        for (line in lines) {
            if (!line.startsWith("ProtoBase64,")) continue
            val bytes = runCatching { Base64.getDecoder().decode(line.removePrefix("ProtoBase64,")) }.getOrNull() ?: continue
            val elements = runCatching { WazeWire.all(WazeWire.read(bytes), WazeConstants.FieldNumber.BATCH_ELEMENT) }.getOrNull() ?: continue
            for (element in elements) {
                val response = WazeWire.first(WazeWire.nested(element), WazeConstants.FieldNumber.LOGIN_RESPONSE) ?: continue
                val success = WazeWire.first(WazeWire.nested(response), 1) ?: continue
                val fields = WazeWire.nested(success)
                val id = WazeWire.first(fields, 1)?.value ?: continue
                val secret = WazeWire.string(WazeWire.first(fields, 3)) ?: continue
                return id to secret
            }
        }
        return null
    }

    fun classifyError(fields: List<WazeWire.Field>): Failure? {
        val code = WazeWire.first(fields, 10101)?.value?.toInt()
        val description = WazeWire.string(WazeWire.first(fields, 10102)).orEmpty()
        val lowered = description.lowercase()
        if (listOf("relogin", "unknown userid", "secretkey missing", "secret key missing").any(lowered::contains)) {
            return Failure.Relogin(description)
        }
        if (code != null && code in 400..499) return Failure.PassRejected(description.ifBlank { "Waze rejected the pass ($code)" })
        if (code == 504 || code != null && code >= 500) return Failure.Transient(description.ifBlank { "Waze server error $code" }, code)
        return if (description.isNotBlank()) Failure.Other(description) else null
    }

    private fun parseAlert(fields: List<WazeWire.Field>): WazeAlert? {
        val uuid = WazeWire.string(WazeWire.first(fields, 6)) ?: return null
        val info = WazeWire.nested(WazeWire.first(fields, 2))
        val type = WazeWire.first(info, 1)?.value?.toInt() ?: return null
        val subtype = WazeWire.first(info, 2)?.value?.toInt()
        val position = WazeWire.nested(WazeWire.first(info, 3))
        val lonRaw = WazeWire.first(position, 101)?.value?.toInt() ?: return null
        val latRaw = WazeWire.first(position, 102)?.value?.toInt() ?: return null
        val reporting = WazeWire.nested(WazeWire.first(fields, 3))
        val timeSeconds = WazeWire.first(reporting, 4)?.value ?: return null
        val thumbs = WazeWire.first(reporting, 9)?.value?.toInt() ?: 0
        return WazeAlert(uuid, type, subtype, LatLng(latRaw / 1_000_000.0, lonRaw / 1_000_000.0), timeSeconds * 1000L, thumbs)
    }

    private fun coordinate(point: LatLng): ByteArray = WazeWire.Writer()
        .int32(101, (point.lng * 1_000_000).toInt())
        .int32(102, (point.lat * 1_000_000).toInt())
        .build()
}
