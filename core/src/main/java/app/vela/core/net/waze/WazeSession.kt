package app.vela.core.net.waze

import app.vela.core.model.LatLng
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class WazeSession(
    private val client: OkHttpClient = privateClient(),
    private val device: Device,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    data class Pass(val username: String, val password: String)
    data class Identity(val sessionId: Long, val secret: String)
    data class Reply(val status: Int, val lines: List<String>)

    private var sequence = 0L
    private var identity: Identity? = null
    private var host: String? = null
    private var handshaken = false

    @Synchronized
    fun forget() {
        identity = null
        handshaken = false
    }

    @Synchronized
    fun register(at: LatLng): Pass? {
        host = WazeConstants.host(at)
        val reply = request(WazeConstants.STATIC_PATH, listOf(WazeCodec.registerLine()), "5.17.1.0", null, null)
            ?: return null
        if (reply.status !in 200..299) return null
        for (line in reply.lines) {
            if (!line.startsWith("ProtoBase64,")) continue
            val bytes = runCatching { java.util.Base64.getDecoder().decode(line.removePrefix("ProtoBase64,")) }.getOrNull() ?: continue
            val elems = runCatching { WazeWire.all(WazeWire.read(bytes), WazeConstants.FieldNumber.BATCH_ELEMENT) }.getOrNull() ?: continue
            for (elem in elems) {
                val success = WazeWire.first(WazeWire.nested(elem), WazeConstants.FieldNumber.REGISTER_SUCCESSFUL) ?: continue
                val fields = WazeWire.nested(success)
                val username = WazeWire.string(WazeWire.first(fields, 1)) ?: continue
                val password = WazeWire.string(WazeWire.first(fields, 2)) ?: continue
                return Pass(username, password)
            }
        }
        return null
    }

    @Synchronized
    fun login(pass: Pass, at: LatLng): WazeCodec.Failure? {
        host = WazeConstants.host(at)
        identity = null
        handshaken = false
        val req = WazeCodec.loginRequest(pass.username, pass.password)
        val reply = request(WazeConstants.LOGIN_PATH, listOf(WazeCodec.protoLine(WazeConstants.FieldNumber.LOGIN_REQUEST, req)), "waze/5.17.1.0", WazeConstants.LOGIN_WAIT_MS, null)
            ?: return WazeCodec.Failure.Transient("Waze login request failed")
        if (reply.status in 400..499) return WazeCodec.Failure.PassRejected("Waze login rejected the pass")
        if (reply.status >= 500) return WazeCodec.Failure.Transient("Waze login returned HTTP ${reply.status}", reply.status)
        if (reply.status !in 200..299) return WazeCodec.Failure.Other("Waze login returned HTTP ${reply.status}")
        WazeCodec.parse(reply.lines).failure?.let { return it }
        val auth = WazeCodec.parseLogin(reply.lines) ?: return WazeCodec.Failure.Other("Waze login response had no session")
        identity = Identity(auth.first, auth.second)
        handshaken = false
        return null
    }

    @Synchronized
    fun query(pass: Pass, view: DoubleArray, location: LatLng): WazeCodec.Parsed {
        val currentHost = WazeConstants.host(location)
        if (host != currentHost) {
            host = currentHost
            identity = null
            handshaken = false
        }
        if (identity == null) {
            val error = login(pass, location)
            if (error != null) return WazeCodec.Parsed(emptyList(), emptySet(), error)
        }
        val id = identity ?: return WazeCodec.Parsed(emptyList(), emptySet(), WazeCodec.Failure.Other("Missing Waze session"))
        if (!handshaken) {
            val position = WazeClient.cloak(location, WazeClient.defaultCloakSeed(device.installationId))
            val lines = WazeCodec.handshakeLines(device.copy(currentTimeMillis = nowMillis()), position)
            val reply = command(lines, id) ?: return WazeCodec.Parsed(emptyList(), emptySet(), WazeCodec.Failure.Transient("Waze handshake failed"))
            val parsed = WazeCodec.parse(reply.lines)
            if (parsed.failure != null) return parsed
            handshaken = true
        }
        val queries = WazeCodec.queryLines(view, location)
        val reply = command(queries, id) ?: return WazeCodec.Parsed(emptyList(), emptySet(), WazeCodec.Failure.Transient("Waze command failed"))
        if (reply.status in 400..499) return WazeCodec.Parsed(emptyList(), emptySet(), WazeCodec.Failure.PassRejected("Waze command returned HTTP ${reply.status}"))
        if (reply.status >= 500) return WazeCodec.Parsed(emptyList(), emptySet(), WazeCodec.Failure.Transient("Waze command returned HTTP ${reply.status}", reply.status))
        return WazeCodec.parse(reply.lines, nowMillis())
    }

    private fun command(lines: List<String>, id: Identity): Reply? =
        request(WazeConstants.COMMAND_PATH, lines, "5.17.1.0", WazeConstants.COMMAND_WAIT_MS, WazeCodec.uidHeader(id.sessionId, id.secret))

    private fun request(path: String, lines: List<String>, userAgent: String, wait: String?, uid: String?): Reply? {
        val root = host ?: WazeConstants.HOSTS[2]
        val builder = Request.Builder()
            .url("https://$root$path")
            .header("User-Agent", userAgent)
            .header("x-waze-network-version", WazeConstants.NETWORK_VERSION)
            .header("sequence-number", (++sequence).toString())
            .post(lines.joinToString("\n").toRequestBody(null))
        if (wait != null) builder.header("x-waze-wait-timeout", wait)
        if (wait != null) builder.header("cache-control", "no-cache")
        if (uid != null) builder.header("uid", uid)
        return try {
            client.newCall(builder.build()).execute().use { response ->
                Reply(response.code, response.body?.string().orEmpty().lineSequence().filter(String::isNotEmpty).toList())
            }
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        private fun privateClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }
}
