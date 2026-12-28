package app.vela.core.net.waze

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.distanceTo
import java.util.Base64

object WazeCodec {
    sealed interface Failure {
        data class Relogin(val detail: String) : Failure
        data class PassRejected(val detail: String) : Failure
        data class Transient(val detail: String, val code: Int? = null) : Failure
        data class Other(val detail: String) : Failure
    }

    data class Parsed(
        val alerts: List<WazeAlert>,
        val removals: Set<String>,
        val failure: Failure?,
        val parsedCount: Int = 0,
    )

    fun batch(elementNumber: Int, element: ByteArray): ByteArray =
        WazeWire.Writer().message(WazeConstants.FieldNumber.BATCH_ELEMENT,
            WazeWire.Writer().message(elementNumber, element).build()).build()

    fun protoLine(elementNumber: Int, element: ByteArray): String =
        "ProtoBase64," + Base64.getEncoder().encodeToString(batch(elementNumber, element))

    fun registerLine(): String = protoLine(WazeConstants.FieldNumber.REGISTER, byteArrayOf())

    fun registerLines(device: Device, lastPosition: LatLng): List<String> = listOf(
        protoLine(WazeConstants.FieldNumber.CLIENT_INFO, clientInfo(device, lastPosition)),
        registerLine(),
    )

    fun registerSuccessful(username: String, password: String): ByteArray =
        WazeWire.Writer()
            .string(1, username)
            .string(2, password)
            .build()

    fun loginRequest(username: String, password: String): ByteArray {
        val credential = WazeWire.Writer().string(1, username).string(2, password).build()
        return WazeWire.Writer().message(1, credential).int32(3, 0).build()
    }

    fun loginLines(device: Device, lastPosition: LatLng, username: String, password: String): List<String> = listOf(
        protoLine(WazeConstants.FieldNumber.CLIENT_INFO, clientInfo(device, lastPosition)),
        protoLine(WazeConstants.FieldNumber.LOGIN_REQUEST, loginRequest(username, password)),
        protoLine(WazeConstants.FieldNumber.REPORT_ADS_SETTING, WazeWire.Writer().int32(1, 0).build()),
    )

    fun uidHeader(sessionId: Long, secret: String): String {
        val uid = WazeWire.Writer().int64(1, sessionId).string(2, secret).build()
        return Base64.getEncoder().encodeToString(uid)
    }

    fun clientInfo(device: Device, lastPosition: LatLng): ByteArray {
        val display = WazeWire.Writer().int32(1, 2).int32(2, device.widthPx).int32(3, device.heightPx).build()
        return WazeWire.Writer()
            .int32(1, 234)
            .string(3, WazeConstants.VERSION)
            .message(4, coordinate(lastPosition))
            .string(5, device.manufacturer)
            .string(6, device.model)
            .int32(8, device.widthPx)
            .int32(9, device.heightPx)
            .string(11, device.osVersion)
            .string(16, device.locale)
            .string(17, device.installationId)
            .int32(18, 50)
            .int32(19, 1)
            .message(24, display)
            .string(25, "en")
            .string(26, device.sessionUuid)
            .int64(28, device.currentTimeMillis)
            .int32(31, 5)
            .build()
    }

    fun handshakeLines(location: LatLng, view: DoubleArray): List<String> {
        require(view.size >= 4)
        return listOf(
            "SeeMe,1,2,T,T,T,1,-1,1,7",
            "SetMood,1",
            "Location,${location.lng},${location.lat}",
            mapDisplayed(view[0], view[1], view[2], view[3]),
        )
    }

    fun queryLines(view: DoubleArray, routeSamples: List<LatLng> = emptyList()): List<String> {
        require(view.size >= 4)
        if (routeSamples.isNotEmpty()) {
            return routeSamples.take(WazeConstants.MAX_ROUTE_SAMPLES).map { sample ->
                val bounds = LatLngBounds.around(sample, WazeConstants.ROUTE_QUERY_RADIUS_M)
                mapDisplayed(bounds.south, bounds.west, bounds.north, bounds.east)
            }
        }
        return listOf(mapDisplayed(view[0], view[1], view[2], view[3]))
    }

    fun sampleRoute(polyline: List<LatLng>): List<LatLng> {
        if (polyline.isEmpty()) return emptyList()
        val samples = ArrayList<LatLng>(WazeConstants.MAX_ROUTE_SAMPLES)
        samples += polyline.first()
        var target = WazeConstants.ROUTE_SAMPLE_INTERVAL_M
        var traversed = 0.0
        for (index in 1 until polyline.size) {
            val start = polyline[index - 1]
            val end = polyline[index]
            val segmentLength = start.distanceTo(end)
            while (segmentLength > 0.0 &&
                target <= traversed + segmentLength &&
                samples.size < WazeConstants.MAX_ROUTE_SAMPLES
            ) {
                val fraction = ((target - traversed) / segmentLength).coerceIn(0.0, 1.0)
                samples += LatLng(
                    start.lat + (end.lat - start.lat) * fraction,
                    start.lng + (end.lng - start.lng) * fraction,
                )
                target += WazeConstants.ROUTE_SAMPLE_INTERVAL_M
            }
            traversed += segmentLength
            if (samples.size == WazeConstants.MAX_ROUTE_SAMPLES) break
        }
        return samples
    }

    fun parse(batchBytes: ByteArray, nowMillis: Long = System.currentTimeMillis()): Parsed {
        val alerts = LinkedHashMap<String, WazeAlert>()
        val removals = LinkedHashSet<String>()
        var failure: Failure? = null
        var parsedCount = 0
        val batchFields = try {
            WazeWire.read(batchBytes)
        } catch (_: IllegalArgumentException) {
            return Parsed(emptyList(), emptySet(), Failure.Other("Malformed Waze protobuf reply"))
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
                parsedCount++
                if (alert.isVisible(nowMillis)) alerts[alert.uuid] = alert
            }
        }
        removals.forEach(alerts::remove)
        return Parsed(alerts.values.toList(), removals, failure, parsedCount)
    }

    fun parseRegister(batchBytes: ByteArray): WazeSession.Pass? {
        val elements = runCatching { WazeWire.all(WazeWire.read(batchBytes), WazeConstants.FieldNumber.BATCH_ELEMENT) }.getOrNull()
            ?: return null
        for (element in elements) {
            val success = WazeWire.first(WazeWire.nested(element), WazeConstants.FieldNumber.REGISTER_SUCCESSFUL) ?: continue
            val fields = WazeWire.nested(success)
            val username = WazeWire.string(WazeWire.first(fields, 1)) ?: continue
            val password = WazeWire.string(WazeWire.first(fields, 2)) ?: continue
            return WazeSession.Pass(username, password)
        }
        return null
    }

    fun parseLogin(batchBytes: ByteArray): Pair<Long, String>? {
        val elements = runCatching { WazeWire.all(WazeWire.read(batchBytes), WazeConstants.FieldNumber.BATCH_ELEMENT) }.getOrNull()
            ?: return null
        for (element in elements) {
            val response = WazeWire.first(WazeWire.nested(element), WazeConstants.FieldNumber.LOGIN_RESPONSE) ?: continue
            val success = WazeWire.first(WazeWire.nested(response), 1) ?: continue
            val fields = WazeWire.nested(success)
            val id = WazeWire.first(fields, 1)?.value ?: continue
            val secret = WazeWire.string(WazeWire.first(fields, 3)) ?: continue
            return id to secret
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

    private fun mapDisplayed(south: Double, west: Double, north: Double, east: Double): String {
        val centerLat = (south + north) / 2
        val centerLng = (west + east) / 2
        val corners = doubleArrayOf(west, south, east, south, east, north, west, north)
        return "MapDisplayed,${corners.joinToString(",")},$centerLng,$centerLat,67186,${corners.joinToString(",")}"
    }
}
