package app.vela.core.net.waze

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class WazeCodecTest {
    private val policeFixture = hex("ca3e31a2a9012d0a2b121608021a12a806b88ed0c5ffffffffff01b006a0cee4111a082080e2cfaa0648023207616c6572742d31")
    private val unlistedHazardFixture = hex("ca3e2aa2a901260a241210080610e7071a09a80600b006a0cee4111a082080e2cfaa064802320668617a617264")
    private val loginSuccessFixture = hex("ca3e10caab010c0a0a08c0c4071a0434363630")

    @Test fun parsesRawBatchAlertAndConvertsReportSeconds() {
        val parsed = WazeCodec.parse(policeFixture, nowMillis = 1_700_000_100_000L)
        val alert = parsed.alerts.single()
        assertEquals("alert-1", alert.uuid)
        assertEquals(WazeAlert.Kind.POLICE, alert.kind)
        assertEquals(1_700_000_000_000L, alert.reportedAtMillis)
        assertEquals(-122.4194, alert.location.lng, 0.000001)
        assertNull(alert.subtype)
    }

    @Test fun keepsPoliceWithoutSubtypeAndEveryHazardSubtype() {
        val parsed = WazeCodec.parse(
            combineBatches(policeFixture, unlistedHazardFixture),
            nowMillis = 1_700_000_100_000L,
        )
        assertEquals(listOf("alert-1", "hazard"), parsed.alerts.map { it.uuid })
        assertTrue(WazeConstants.shown(6, 999))
    }

    @Test fun countsParsedAlertsBeforeVisibilityFiltering() {
        val parsed = WazeCodec.parse(
            combineBatches(policeFixture, unlistedHazardFixture),
            nowMillis = 1_700_003_000_000L,
        )
        assertEquals(2, parsed.parsedCount)
        assertTrue(parsed.alerts.isEmpty())
    }

    @Test fun cameraConstructionAndClosureTypesAreShown() {
        assertTrue(WazeConstants.shown(11))
        assertTrue(WazeConstants.shown(8))
        assertTrue(WazeConstants.shown(13))
        assertEquals(WazeAlert.Kind.CAMERA, alert(11).kind)
        assertEquals(WazeAlert.Kind.CONSTRUCTION, alert(8).kind)
        assertEquals(WazeAlert.Kind.CLOSURE, alert(13).kind)
    }

    @Test fun weakAlertsExpireAfterTwentyMinutesExceptCameraAndClosure() {
        val now = 1_700_000_000_000L
        assertTrue(alert(3, ageMillis = 19 * 60_000L).isVisible(now))
        assertFalse(alert(3, ageMillis = 21 * 60_000L).isVisible(now))
        assertTrue(alert(11, ageMillis = 44 * 60_000L).isVisible(now))
        assertTrue(alert(13, ageMillis = 44 * 60_000L).isVisible(now))
        assertFalse(alert(3, ageMillis = 46 * 60_000L, thumbs = 2).isVisible(now))
        assertFalse(alert(6, ageMillis = 31 * 60_000L, thumbs = 2).isVisible(now))
    }

    @Test fun stripsRemovalPrefixFromRawCommand() {
        val parsed = WazeCodec.parse(hex("ca3e128a7d0f526d416c6572742c6162632d313233"))
        assertEquals(setOf("abc-123"), parsed.removals)
    }

    @Test fun classifiesRetry504AsTransientAndReloginDescriptionAsExpired() {
        val retry = WazeCodec.parse(hex("ca3e119a7d0ea8f704f803b2f704055265747279")).failure
        val expired = WazeCodec.parse(hex("ca3e139a7d10a8f7049303b2f7040772656c6f67696e")).failure
        assertTrue(retry is WazeCodec.Failure.Transient)
        assertTrue(expired is WazeCodec.Failure.Relogin)
    }

    @Test fun parsesLoginSessionAndSecret() {
        val auth = WazeCodec.parseLogin(loginSuccessFixture)
        assertEquals(123456L, auth?.first)
        assertEquals("4660", auth?.second)
    }

    @Test fun clientInfoUsesTheSuppliedFieldNumbers() {
        val position = LatLng(37.5, -121.5)
        val info = WazeWire.read(WazeCodec.clientInfo(testDevice, position))
        assertEquals(234L, WazeWire.first(info, 1)?.value)
        assertNull(WazeWire.first(info, 2))
        assertEquals(WazeConstants.VERSION, WazeWire.string(WazeWire.first(info, 3)))
        assertNotNull(WazeWire.first(info, 4))
        assertEquals("maker", WazeWire.string(WazeWire.first(info, 5)))
        assertEquals("model", WazeWire.string(WazeWire.first(info, 6)))
        assertEquals(100L, WazeWire.first(info, 8)?.value)
        assertEquals(100L, WazeWire.first(info, 9)?.value)
        assertEquals("1", WazeWire.string(WazeWire.first(info, 11)))
        assertEquals("en", WazeWire.string(WazeWire.first(info, 16)))
        assertEquals("install", WazeWire.string(WazeWire.first(info, 17)))
        assertEquals(50L, WazeWire.first(info, 18)?.value)
        assertEquals(1L, WazeWire.first(info, 19)?.value)
        assertEquals(2, WazeWire.first(WazeWire.nested(WazeWire.first(info, 24)), 1)?.value?.toInt())
        assertEquals("en", WazeWire.string(WazeWire.first(info, 25)))
        assertEquals("session", WazeWire.string(WazeWire.first(info, 26)))
        assertEquals(0L, WazeWire.first(info, 28)?.value)
        assertEquals(5L, WazeWire.first(info, 31)?.value)
        assertNull(WazeWire.first(info, 12))
    }

    @Test fun registrationAndLoginContainClientInfoAndExpectedElements() {
        val pos = LatLng(37.0, -122.0)
        val registration = WazeCodec.registerLines(testDevice, pos)
        assertEquals(
            listOf(WazeConstants.FieldNumber.CLIENT_INFO, WazeConstants.FieldNumber.REGISTER),
            registration.map(::requestElementNumber),
        )
        val login = WazeCodec.loginLines(testDevice, pos, "user", "pass")
        assertEquals(
            listOf(
                WazeConstants.FieldNumber.CLIENT_INFO,
                WazeConstants.FieldNumber.LOGIN_REQUEST,
                WazeConstants.FieldNumber.REPORT_ADS_SETTING,
            ),
            login.map(::requestElementNumber),
        )
        val loginRequest = requestElement(login[1])
        val reason = WazeWire.first(loginRequest, 3)
        assertEquals(0L, reason?.value)
    }

    @Test fun handshakeUsesRawCommandsAndQueriesOnlyMapDisplayedBoxes() {
        val position = LatLng(37.0, -122.0)
        val view = doubleArrayOf(36.9, -122.2, 37.1, -121.8, 12.0)
        val handshake = WazeCodec.handshakeLines(position, view)
        assertEquals("SeeMe,1,2,T,T,T,1,-1,1,7", handshake[0])
        assertEquals("SetMood,1", handshake[1])
        assertEquals("Location,-122.0,37.0", handshake[2])
        assertTrue(handshake[3].startsWith("MapDisplayed,"))

        val queries = WazeCodec.queryLines(view)
        assertEquals(1, queries.size)
        assertTrue(queries.all { it.startsWith("MapDisplayed,") })
        val fields = queries.single().split(',')
        assertEquals(-122.2, fields[1].toDouble(), 0.000001)
        assertEquals(0.4, fields[3].toDouble() - fields[1].toDouble(), 0.000001)
        assertEquals(0.2, fields[6].toDouble() - fields[2].toDouble(), 0.000001)
        assertTrue(handshake[3].contains("-122.2,36.9,-121.8,36.9,-121.8,37.1,-122.2,37.1"))
    }

    @Test fun routeSamplesAreTenKilometersApartAndCappedAtTwelveBoxes() {
        val route = (0..20).map { LatLng(it * 0.1, -122.0) }
        val samples = WazeCodec.sampleRoute(route)
        assertEquals(WazeConstants.MAX_ROUTE_SAMPLES, samples.size)
        assertTrue(samples.zipWithNext().all { (a, b) -> a.distanceTo(b) in 9_900.0..10_100.0 })
        val commands = WazeCodec.queryLines(doubleArrayOf(36.9, -122.2, 37.1, -121.8, 12.0), samples)
        assertEquals(WazeConstants.MAX_ROUTE_SAMPLES, commands.size)
        assertTrue(commands.all { it.startsWith("MapDisplayed,") })
        assertTrue(commands.zip(samples).all { (command, sample) ->
            val fields = command.split(',')
            fields[9].toDouble() == sample.lng && fields[10].toDouble() == sample.lat
        })
        val viewportOnly = WazeCodec.queryLines(doubleArrayOf(36.9, -122.2, 37.1, -121.8, 12.0))
        assertEquals(1, viewportOnly.size)
    }

    @Test fun uidHeaderIsBase64Protobuf() {
        val encoded = Base64.getDecoder().decode(WazeCodec.uidHeader(1, "s"))
        assertEquals("0801120173", encoded.toHex())
    }

    @Test fun encoderMatchesHandBuiltSchemaBytes() {
        val handBuilt = hex("080210dc04")
        assertEquals(handBuilt.toHex(), WazeWire.Writer().int32(1, 2).int32(2, 604).build().toHex())
    }

    @Test fun passBudgetIsCapped() {
        val store = TestStore().apply { incrementPassCount(WazeClient.utcDay(10_000L)); incrementPassCount(WazeClient.utcDay(10_000L)) }
        val client = WazeClient(
            store = store,
            device = testDevice,
            rotate = {},
            nowMillis = { 10_000L },
            onError = {},
        )
        val result = client.poll(doubleArrayOf(37.0, -122.0, 38.0, -121.0), LatLng(37.5, -121.5))
        assertTrue(result is WazeResult.Error && result.error == WazeError.PassBudgetExceeded)
    }

    @Test fun dailyRotationRunsOncePerDay() {
        val store = TestStore()
        var rotations = 0
        val rotation = WazeDailyRotation(store) { rotations++ }
        assertTrue(rotation.check(20000))
        assertFalse(rotation.check(20000))
        assertTrue(rotation.check(20001))
        assertEquals(2, rotations)
    }

    @Test fun cloakHoldsCellWithinHysteresisAndChangesAfterLeavingIt() {
        val cloak = LocationCloak(123)
        val first = cloak.apply(LatLng(37.0, -122.0))
        val smallMove = cloak.apply(LatLng(37.0001, -122.0))
        val farMove = cloak.apply(LatLng(37.02, -122.0))
        assertTrue(first != LatLng(37.0, -122.0))
        assertEquals(first, smallMove)
        assertTrue(first != farMove)
    }

    @Test fun northAmericanHostChoiceIsAnAssumption() {
        // Assumption: host selection follows broad geographic regions supplied in the task.
        assertEquals("rt-xlb-am.waze.com", WazeConstants.host(LatLng(37.0, -122.0)))
        assertEquals("rt-xlb-il.waze.com", WazeConstants.host(LatLng(31.8, 35.2)))
        assertEquals("rt-xlb-row.waze.com", WazeConstants.host(LatLng(48.8, 2.3)))
    }

    private fun requestElementNumber(line: String): Int = WazeWire.all(
        WazeWire.read(Base64.getDecoder().decode(line.removePrefix("ProtoBase64,"))),
        WazeConstants.FieldNumber.BATCH_ELEMENT,
    ).single().let { WazeWire.read(it.bytes!!).single().number }

    private fun requestElement(line: String): List<WazeWire.Field> {
        val batch = WazeWire.read(Base64.getDecoder().decode(line.removePrefix("ProtoBase64,")))
        val element = WazeWire.all(batch, WazeConstants.FieldNumber.BATCH_ELEMENT).single()
        return WazeWire.read(element.bytes!!).single().let { WazeWire.nested(it) }
    }

    private fun combineBatches(vararg batches: ByteArray): ByteArray {
        val out = WazeWire.Writer()
        batches.forEach { batch ->
            WazeWire.all(WazeWire.read(batch), WazeConstants.FieldNumber.BATCH_ELEMENT)
                .forEach { element -> out.message(WazeConstants.FieldNumber.BATCH_ELEMENT, element.bytes!!) }
        }
        return out.build()
    }

    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun alert(type: Int, subtype: Int? = null, ageMillis: Long = 0L, thumbs: Int = 0): WazeAlert {
        val now = 1_700_000_000_000L
        return WazeAlert("test", type, subtype, LatLng(0.0, 0.0), now - ageMillis, thumbs)
    }

    private val testDevice = Device.real("maker", "model", "1", 100, 100, 0, "install", "session")

    private class TestStore : WazeStore {
        var pass: WazeSession.Pass? = null
        var count = 0
        var day = Long.MIN_VALUE
        var storedRotationDay = Long.MIN_VALUE
        var alerts = emptyList<WazeAlert>()
        override fun readPass() = pass
        override fun writePass(pass: WazeSession.Pass?) { this.pass = pass }
        override fun passCount(day: Long) = if (this.day == day) count else 0
        override fun incrementPassCount(day: Long) {
            if (this.day != day) { this.day = day; count = 0 }
            count++
        }
        override fun rotationDay() = storedRotationDay
        override fun setRotationDay(day: Long) { storedRotationDay = day }
        override fun cachedAlerts() = alerts
        override fun writeCachedAlerts(alerts: List<WazeAlert>) { this.alerts = alerts }
    }
}
