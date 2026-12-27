package app.vela.core.net.waze

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class WazeCodecTest {
    private val policeFixture = hex("ca3e31a2a9012d0a2b121608021a12a806b88ed0c5ffffffffff01b006a0cee4111a082080e2cfaa0648023207616c6572742d31")
    private val unlistedHazardFixture = hex("ca3e2aa2a901260a241210080610e7071a09a80600b006a0cee4111a082080e2cfaa064802320668617a617264")
    private val loginSuccessFixture = hex("ca3e0dcaab01090a0708c0c40718b424")

    @Test fun parsesWrappedAlertAndConvertsReportSeconds() {
        val parsed = WazeCodec.parse(listOf(proto(policeFixture)), nowMillis = 1_700_000_100_000L)
        val alert = parsed.alerts.single()
        assertEquals("alert-1", alert.uuid)
        assertEquals(WazeAlert.Kind.POLICE, alert.kind)
        assertEquals(1_700_000_000_000L, alert.reportedAtMillis)
        assertEquals(-122.4194, alert.location.lng, 0.000001)
        assertNull(alert.subtype)
    }

    @Test fun keepsPoliceWithoutSubtypeAndDropsUnlistedHazardSubtype() {
        val parsed = WazeCodec.parse(
            listOf(proto(policeFixture), proto(unlistedHazardFixture)),
            nowMillis = 1_700_000_100_000L,
        )
        assertEquals(listOf("alert-1"), parsed.alerts.map { it.uuid })
    }

    @Test fun stripsRemovalPrefixFromRawCommand() {
        val parsed = WazeCodec.parse(listOf(proto(hex("ca3e128a7d0f526d416c6572742c6162632d313233"))))
        assertEquals(setOf("abc-123"), parsed.removals)
    }

    @Test fun classifiesRetry504AsTransientAndReloginDescriptionAsExpired() {
        val retry = WazeCodec.parse(listOf(proto(hex("ca3e119a7d0ea8f704f803b2f704055265747279")))).failure
        val expired = WazeCodec.parse(listOf(proto(hex("ca3e139a7d10a8f7049303b2f7040772656c6f67696e")))).failure
        assertTrue(retry is WazeCodec.Failure.Transient)
        assertTrue(expired is WazeCodec.Failure.Relogin)
    }

    @Test fun parsesLoginSessionAndSecret() {
        val auth = WazeCodec.parseLogin(listOf(proto(loginSuccessFixture)))
        assertEquals(123456L, auth?.first)
        assertEquals("4660", auth?.second)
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
        assertEquals(first, smallMove)
        assertTrue(first != farMove)
    }

    @Test fun northAmericanHostChoiceIsAnAssumption() {
        // Assumption: host selection follows broad geographic regions supplied in the task.
        assertEquals("rt-xlb-am.waze.com", WazeConstants.host(LatLng(37.0, -122.0)))
        assertEquals("rt-xlb-il.waze.com", WazeConstants.host(LatLng(31.8, 35.2)))
        assertEquals("rt-xlb-row.waze.com", WazeConstants.host(LatLng(48.8, 2.3)))
    }

    private fun proto(bytes: ByteArray) = "ProtoBase64," + Base64.getEncoder().encodeToString(bytes)
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private val testDevice = Device.real("maker", "model", "1", 100, 100, 0, "install", "session")

    private class TestStore : WazeStore {
        var pass: WazeSession.Pass? = null
        var count = 0
        var day = Long.MIN_VALUE
        var rotationDay = Long.MIN_VALUE
        var alerts = emptyList<WazeAlert>()
        override fun readPass() = pass
        override fun writePass(pass: WazeSession.Pass?) { this.pass = pass }
        override fun passCount(day: Long) = if (this.day == day) count else 0
        override fun incrementPassCount(day: Long) {
            if (this.day != day) { this.day = day; count = 0 }
            count++
        }
        override fun rotationDay() = rotationDay
        override fun setRotationDay(day: Long) { rotationDay = day }
        override fun cachedAlerts() = alerts
        override fun writeCachedAlerts(alerts: List<WazeAlert>) { this.alerts = alerts }
    }
}
