package edu.jnu.voicehome

import edu.jnu.voicehome.data.HealthResponse
import edu.jnu.voicehome.data.NtcHelper
import edu.jnu.voicehome.data.StatusResponse
import edu.jnu.voicehome.data.UrlHelper
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHomeModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun normalizeBaseUrl_handlesManualLanFormats() {
        assertEquals("http://192.168.1.4:8765", UrlHelper.normalizeBaseUrl("192.168.1.4", "8765"))
        assertEquals("http://192.168.10.201:8765", UrlHelper.normalizeBaseUrl("  192.168.10.201/ ", "8765"))
        assertEquals("http://192.168.10.201:9000", UrlHelper.normalizeBaseUrl("192.168.10.201:9000", "8765"))
        assertEquals("http://192.168.1.8:8765", UrlHelper.normalizeBaseUrl("http://192.168.1.8:8765/", "8765"))
    }

    @Test
    fun ntcHelper_matchesPhysicalCalibration() {
        val roomTemp = NtcHelper.voltageToTempC(2.04)
        assertNotNull(roomTemp)
        assertTrue(roomTemp!! in 13.5..15.5)

        val midTemp = NtcHelper.voltageToTempC(1.65)
        assertNotNull(midTemp)
        assertEquals(25.0, midTemp!!, 0.2)

        assertNull(NtcHelper.voltageToTempC(0.05))
        assertNull(NtcHelper.voltageToTempC(3.25))
    }

    @Test
    fun parsesLivePi5HealthAndStatusPayloads() {
        val healthJson = """
            {"ok":true,"service":"voicehome-pi5","version":"2.0","storage":"mysql+redis","mysql_ok":true,"redis_ok":true}
        """.trimIndent()
        val health = json.decodeFromString<HealthResponse>(healthJson)
        assertTrue(health.ok && health.mysqlOk && health.redisOk)
        assertEquals("mysql+redis", health.storage)

        val statusJson = """
            {
              "state":{"light":true,"fan":false,"curtain":"open","scene":"home"},
              "sensor":{"light_v":1.58,"thermistor_v":2.04,"slot_blocked":false},
              "calibration":{"light_pct":52.1,"temp_c":14.5},
              "rules":{"dark":{"enabled":true,"threshold":2.45,"above":true}},
              "shadow":{"version":120,"updated_at":"2026-12-23 11:57:16","sync_status":"synced","mqtt_connected":true},
              "cooldowns":{"dark":45,"hot":0},
              "telemetry":[{"at":"11:57:18","light_v":2.3676,"thermistor_v":2.0685,"temp_c":13.8,"slot_blocked":false}],
              "storage":{"backend":"mysql+redis","mysql_ok":true,"redis_ok":true,"tables":5,"telemetry_rows":12,"action_rows":120,"redis_keys":4}
            }
        """.trimIndent()
        val status = json.decodeFromString<StatusResponse>(statusJson)
        assertTrue(status.state.light)
        assertEquals("open", status.state.curtain)
        assertEquals(120L, status.shadow.version)
        assertEquals(45, status.cooldowns["dark"])
        assertEquals(1, status.telemetry.size)
        assertTrue(status.storage.mysqlOk && status.storage.redisOk)
    }
}
