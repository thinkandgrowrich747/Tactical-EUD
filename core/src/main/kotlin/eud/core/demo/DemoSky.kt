package eud.core.demo

import eud.core.detect.DetectionMonitor
import eud.core.detect.Gdl90
import eud.core.detect.RawObservation
import eud.core.detect.RemoteId
import eud.core.geo.Geo
import eud.core.model.GeoPoint
import kotlin.random.Random

/**
 * Fake radio environment for demo mode: a drone broadcasting Remote ID (over both BLE and
 * Wi-Fi, like a real DJI), a tracking tag that has been "following" you, and background
 * Bluetooth/Wi-Fi devices. Produces raw observations that go through the real decoders.
 */
class DemoSky(private val me: GeoPoint, private val rnd: Random = Random.Default) {
    private val orbitCenter = Geo.destination(me, 700.0, 135.0)
    private val operator = Geo.destination(me, 1_100.0, 150.0).copy(altM = me.altM)
    private val droneId = "1581F5FJD239C00DW22E"
    private val droneMac = "60:60:1F:A2:3C:91"
    private val tagMac = "C8:12:7B:4E:0A:66"
    private var counter = 0
    private val background = listOf(
        "4A:21:0C:11:9E:02" to null, "71:0B:3D:52:AA:10" to "Fitbit Charge", "5C:F3:70:88:12:4B" to null,
        "D0:03:4B:22:19:7E" to "JBL Flip 5", "6E:44:91:0A:B3:2C" to null, "F4:5C:89:61:0D:3A" to "Garmin inReach",
    )
    private val wifi = listOf("A4:2B:B0:11:22:33" to "Ranger Station", "B8:27:EB:44:55:66" to "", "00:1A:2B:3C:4D:5E" to "TrailCam-07")

    /** Drone position: a 400 m orbit, one lap every 4 minutes, 90 m above ground. */
    fun dronePosition(nowMs: Long): Pair<GeoPoint, Double> {
        val bearing = (nowMs % 240_000L) / 240_000.0 * 360
        val p = Geo.destination(orbitCenter, 400.0, bearing)
        return p to (bearing + 90) % 360
    }

    private val start = System.currentTimeMillis()

    /**
     * Pretend ADS-B receiver output (GDL 90 over UDP): a small plane crossing overhead, a
     * medical helicopter flying low nearby, and an airliner at cruise altitude.
     */
    fun adsb(nowMs: Long): ByteArray {
        val t = (nowMs - start) / 1000.0
        val meFt = ((me.altM ?: 2000.0) * 3.28084).toInt()
        fun at(from: GeoPoint, bearing: Double, speedKt: Int) = Geo.destination(from, t * speedKt * 0.514444 % 40_000, bearing)
        val cessna = at(Geo.destination(me, 15_000.0, 250.0), 70.0, 110)
        val heli = Geo.destination(Geo.destination(me, 2_500.0, 20.0), 1_200.0, (t * 3) % 360) // orbiting, like a search pattern
        val jet = at(Geo.destination(me, 30_000.0, 200.0), 20.0, 460)
        return Gdl90.encodeHeartbeat() +
            Gdl90.encodeTraffic(Gdl90.Traffic(0xA1B2C3, "N738GT", cessna, meFt + 3_000, true, 110, 0, 70.0, Gdl90.Category.LIGHT, 0)) +
            Gdl90.encodeTraffic(Gdl90.Traffic(0xA4F00D, "LIFE2", heli, meFt + 800, true, 60, -128, (t * 3 + 90) % 360, Gdl90.Category.ROTORCRAFT, 0)) +
            Gdl90.encodeTraffic(Gdl90.Traffic(0xAB1234, "UAL1472", jet, 36_000, true, 460, 0, 20.0, Gdl90.Category.LARGE, 0))
    }

    /** Called once when demo starts: back-dated tag sightings so the "being followed" alert fires. */
    fun history(nowMs: Long): List<Pair<RawObservation, GeoPoint>> = listOf(
        tag(nowMs - 14 * 60_000, -71) to Geo.destination(me, 650.0, 230.0),
        tag(nowMs - 9 * 60_000, -68) to Geo.destination(me, 320.0, 230.0),
    )

    private fun tag(t: Long, rssi: Int) = RawObservation(RawObservation.Source.BLE, tagMac, rssi, t,
        manufacturerData = mapOf(DetectionMonitor.APPLE to byteArrayOf(0x12, 0x19, 0x10) + ByteArray(24)))

    /** One scan cycle (~every 5 s). */
    fun tick(nowMs: Long): List<RawObservation> {
        val out = ArrayList<RawObservation>()
        val (pos, heading) = dronePosition(nowMs)
        val alt = (me.altM ?: 2000.0) + 90
        val loc = RemoteId.encodeLocation(pos, alt, 90.0, heading, 9.5 + rnd.nextDouble())
        val dist = Geo.distanceM(me, pos)
        val rssi = (-55 - dist / 25).toInt().coerceAtLeast(-100)
        // Legacy BLE carries one message per advertisement, so the drone cycles through them.
        val msg = when (counter % 4) {
            0 -> RemoteId.encodeBasicId(droneId, RemoteId.UaType.MULTIROTOR)
            1 -> loc
            2 -> RemoteId.encodeSystem(operator)
            else -> RemoteId.encodeOperatorId("FA3XYZ12345")
        }
        out += RawObservation(RawObservation.Source.BLE, droneMac, rssi, nowMs,
            serviceData = mapOf(RemoteId.BLE_SERVICE_UUID to RemoteId.bleServiceData(counter, msg)))
        if (counter % 3 == 0) { // Wi-Fi beacon with the full message pack
            val pack = RemoteId.pack(RemoteId.encodeBasicId(droneId, RemoteId.UaType.MULTIROTOR), loc, RemoteId.encodeSystem(operator))
            out += RawObservation(RawObservation.Source.WIFI, "62:60:1F:A2:3C:91", rssi - 3, nowMs, name = "",
                vendorIes = listOf(RemoteId.wifiVendorIe(counter, pack)))
        }
        counter++
        out += tag(nowMs, -60 - rnd.nextInt(10))
        for ((mac, name) in background) if (rnd.nextInt(3) > 0) out += RawObservation(RawObservation.Source.BLE, mac, -70 - rnd.nextInt(25), nowMs, name = name)
        if (counter % 6 == 1) for ((mac, ssid) in wifi) out += RawObservation(RawObservation.Source.WIFI, mac, -65 - rnd.nextInt(25), nowMs, name = ssid)
        return out
    }
}
