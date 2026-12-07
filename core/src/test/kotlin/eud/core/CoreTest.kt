package eud.core

import eud.core.demo.DemoSky
import eud.core.geo.Geo
import eud.core.geo.Mgrs
import eud.core.io.GpxKml
import eud.core.mesh.MeshCodec
import eud.core.mesh.Meshtastic
import eud.core.mesh.PortNum
import eud.core.mesh.RadioEvent
import eud.core.model.GeoPoint
import eud.core.model.WaypointType
import eud.core.proto.ProtoReader
import eud.core.proto.ProtoWriter
import eud.core.sun.SunTimes
import eud.core.team.TeamState
import eud.core.wire.EudCodec
import eud.core.wire.EudMessage
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.*

class ProtoTest {
    @Test fun varintAndNegativeRoundTrip() {
        val b = ProtoWriter().uint32(1, 300).int32(2, -5).sint32(3, -1234).fixed32(4, -123456789).string(5, "hé").toByteArray()
        val f = ProtoReader(b).toList()
        assertEquals(300, f[0].asInt)
        assertEquals(-5, f[1].asInt)
        assertEquals(-1234, f[2].asSInt)
        assertEquals(-123456789, f[3].asInt)
        assertEquals("hé", f[4].asString)
    }

    @Test fun knownEncoding() {
        // field 1 varint 150 -> 08 96 01 (protobuf docs example)
        assertContentEquals(byteArrayOf(0x08, 0x96.toByte(), 0x01), ProtoWriter().uint32(1, 150).toByteArray())
    }
}

class MeshCodecTest {
    @Test fun wantConfigIsField3() {
        assertContentEquals(byteArrayOf(0x18, 0x2A), MeshCodec.wantConfig(42))
    }

    @Test fun decodesFromRadioPacket() {
        // Build what the radio would send: FromRadio{ id=7, packet=MeshPacket{from,to,decoded{TEXT,"hi"},id} }
        val fr = ProtoWriter().uint32(1, 7).message(2) {
            fixed32(1, 0x1234abcd)
            fixed32(2, -1) // broadcast
            message(4) { uint32(1, PortNum.TEXT_MESSAGE_APP); string(2, "hi") }
            fixed32(6, 99)
            fixed32(7, 1_700_000_000)
            float(8, 6.5f)
        }.toByteArray()
        val ev = MeshCodec.decodeFromRadio(fr) as RadioEvent.Packet
        assertEquals(0x1234abcdL, ev.packet.from)
        assertEquals(Meshtastic.BROADCAST, ev.packet.to)
        assertEquals("hi", ev.packet.payload.toString(Charsets.UTF_8))
        assertEquals(99L, ev.packet.id)
        assertEquals(6.5f, ev.packet.rxSnr)
        assertTrue(ev.packet.isBroadcast)
    }

    @Test fun decodesNodeInfo() {
        val fr = ProtoWriter().message(4) {
            uint32(1, 0xdeadbeef.toInt())
            message(2) { string(1, "!deadbeef"); string(2, "Bravo"); string(3, "BRV") }
            bytes(3, MeshCodec.encodePosition(GeoPoint(38.5, -105.25, 2500.0), 1_700_000_000))
        }.toByteArray()
        val ev = MeshCodec.decodeFromRadio(fr) as RadioEvent.Node
        assertEquals(0xdeadbeefL, ev.num)
        assertEquals("Bravo", ev.user!!.longName)
        assertEquals(38.5, ev.position!!.lat, 1e-6)
        assertEquals(-105.25, ev.position!!.lon, 1e-6)
        assertEquals(2500.0, ev.position!!.altM)
    }

    @Test fun sendPacketRoundTripsThroughDecoder() {
        val payload = EudCodec.encode(EudMessage.SyncRequest)
        val toRadio = MeshCodec.sendPacket(5, PortNum.PRIVATE_APP, payload)
        // ToRadio.packet (1) has the same MeshPacket layout as FromRadio.packet (2)
        val inner = ProtoReader(toRadio).first().asBytes
        val asFrom = ProtoWriter().bytes(2, inner).toByteArray()
        val ev = MeshCodec.decodeFromRadio(asFrom) as RadioEvent.Packet
        assertEquals(PortNum.PRIVATE_APP, ev.packet.portnum)
        assertEquals(EudMessage.SyncRequest, EudCodec.decode(ev.packet.payload))
    }
}

class EudCodecTest {
    @Test fun roundTripsAllMessages() {
        val p = GeoPoint(45.123456, -110.987654, 1834.0)
        val msgs = listOf(
            EudMessage.Pli("Alpha", p, 1_765_000_000, 1.4, 270.0, 87, 5),
            EudMessage.WaypointAdd("ab12cd34", "Truck", WaypointType.VEHICLE, p, 1_765_000_000, "north lot"),
            EudMessage.WaypointDelete("ab12cd34"),
            EudMessage.Sos("Alpha", p, "rolled ankle", 1_765_000_000),
            EudMessage.Sos("Alpha", null, "", 1_765_000_000),
            EudMessage.SosCancel("Alpha", 1_765_000_100),
            EudMessage.SyncRequest,
        )
        for (m in msgs) {
            val bytes = EudCodec.encode(m)
            assertTrue(bytes.size <= Meshtastic.MAX_PAYLOAD, "$m is ${bytes.size} bytes")
            val back = EudCodec.decode(bytes)
            if (m is EudMessage.Pli) {
                back as EudMessage.Pli
                assertEquals(m.point.lat, back.point.lat, 1e-7)
                assertEquals(m.speedMps!!, back.speedMps!!, 0.05)
                assertEquals(m.copy(point = back.point, speedMps = back.speedMps), back)
            } else if (m is EudMessage.WaypointAdd) {
                back as EudMessage.WaypointAdd
                assertEquals(m.point.lon, back.point.lon, 1e-7)
                assertEquals(m.copy(point = back.point), back)
            } else if (m is EudMessage.Sos && m.point != null) {
                back as EudMessage.Sos
                assertEquals(m.copy(point = back.point), back)
            } else assertEquals(m, back)
        }
    }

    @Test fun pliIsSmall() {
        val b = EudCodec.encode(EudMessage.Pli("Alpha", GeoPoint(45.1, -110.9, 1800.0), 1_765_000_000, 1.0, 90.0, 80, 4))
        assertTrue(b.size < 40, "PLI is ${b.size} bytes")
    }

    @Test fun rejectsForeignPayloads() {
        assertNull(EudCodec.decode(byteArrayOf()))
        assertNull(EudCodec.decode("hello".toByteArray()))
        assertNull(EudCodec.decode(byteArrayOf(EudCodec.MAGIC, 1, 0x0A, 0x7F)))
    }
}

class GeoTest {
    @Test fun distanceAndBearing() {
        // Denver -> Colorado Springs ~ 102 km, roughly south
        val den = GeoPoint(39.7392, -104.9903); val cos = GeoPoint(38.8339, -104.8214)
        assertEquals(101_600.0, Geo.distanceM(den, cos), 1_000.0)
        val b = Geo.bearingDeg(den, cos)
        assertTrue(b in 165.0..175.0, "bearing $b")
        assertEquals("S", Geo.cardinal(b))
        val back = Geo.destination(den, Geo.distanceM(den, cos), b)
        assertEquals(cos.lat, back.lat, 1e-4); assertEquals(cos.lon, back.lon, 1e-4)
    }

    @Test fun mgrsKnownPoints() {
        // 10 m precision.
        val cases = mapOf(
            GeoPoint(38.8895, -77.0352) to "18S UJ 2348 0648",   // Washington Monument
            GeoPoint(0.0, 0.0) to "31N AA 6602 0000",            // equator / prime meridian (NGA reference)
            GeoPoint(39.7392, -104.9903) to "13S ED 0083 9881",  // Denver (on zone 13 central meridian)
        )
        val wrong = cases.mapNotNull { (p, want) -> Mgrs.toMgrs(p, 4).let { if (it != want) "$p want $want got $it" else null } }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }
}

class SunTest {
    @Test fun denverSolsticeMatchesNoaa() {
        // NOAA: Denver 2025-06-21 sunrise 05:32 MDT, sunset 20:31 MDT
        val d = SunTimes.forDate(LocalDate.of(2025, 6, 21), 39.7392, -104.9903)
        val z = ZoneId.of("America/Denver")
        val rise = d.sunrise!!.atZone(z).toLocalTime()
        val set = d.sunset!!.atZone(z).toLocalTime()
        assertTrue(abs(rise.toSecondOfDay() - (5 * 3600 + 32 * 60)) < 150, "sunrise $rise")
        assertTrue(abs(set.toSecondOfDay() - (20 * 3600 + 31 * 60)) < 150, "sunset $set")
        assertEquals(d.sunrise!!.minusSeconds(1800), d.legalLightStart)
    }

    @Test fun polarNightHasNoSunrise() {
        assertNull(SunTimes.forDate(LocalDate.of(2025, 12, 21), 80.0, 15.0).sunrise)
    }
}

class GpxKmlTest {
    @Test fun importsGpx() {
        val gpx = """<?xml version="1.0"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="45.1" lon="-110.2"><ele>1800</ele><name>Truck parking</name></wpt>
              <wpt lat="45.2" lon="-110.3"><name>Ridge stand</name><desc>east facing</desc></wpt>
              <trk><name>Ridge loop</name><trkseg><trkpt lat="45.1" lon="-110.2"/><trkpt lat="45.2" lon="-110.3"/></trkseg></trk>
            </gpx>"""
        val r = GpxKml.import(gpx.byteInputStream(), "me")
        assertEquals(2, r.waypoints.size)
        assertEquals(WaypointType.VEHICLE, r.waypoints[0].type)
        assertEquals(WaypointType.STAND, r.waypoints[1].type)
        assertEquals("east facing", r.waypoints[1].note)
        assertEquals(1, r.tracks.size)
        // export -> import round trip
        val again = GpxKml.import(GpxKml.exportGpx(r.waypoints, r.tracks).byteInputStream(), "me")
        assertEquals(r.waypoints.map { it.name }, again.waypoints.map { it.name })
    }

    @Test fun importsKmlPropertyLine() {
        val kml = """<kml xmlns="http://www.opengis.net/kml/2.2"><Document>
            <Placemark><name>Spring</name><Point><coordinates>-110.5,45.5,0</coordinates></Point></Placemark>
            <Placemark><name>Lease boundary</name><Polygon><outerBoundaryIs><LinearRing><coordinates>
              -110.1,45.1 -110.2,45.1 -110.2,45.2 -110.1,45.1
            </coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>
            </Document></kml>"""
        val r = GpxKml.import(kml.byteInputStream(), "me")
        assertEquals(WaypointType.WATER, r.waypoints.single().type)
        assertEquals(45.5, r.waypoints.single().point.lat)
        assertEquals(4, r.tracks.single().points.size)
    }

    @Test fun rejectsDoctype() {
        val evil = """<?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY x SYSTEM "file:///etc/passwd">]><gpx>&x;</gpx>"""
        assertFails { GpxKml.import(evil.byteInputStream(), "me") }
    }
}

class TeamStateTest {
    private fun pkt(from: Long, port: Int, payload: ByteArray, id: Int = 1) =
        MeshCodec.decodeFromRadio(ProtoWriter().message(2) {
            fixed32(1, from.toInt()); fixed32(2, -1)
            message(4) { uint32(1, port); bytes(2, payload) }
            fixed32(6, id)
        }.toByteArray())!!

    @Test fun pliChatAndSosFlow() {
        var s = TeamState().reduce(RadioEvent.MyInfo(1), 0).state
        val p = GeoPoint(45.0, -110.0)
        s = s.reduce(pkt(2, PortNum.PRIVATE_APP, EudCodec.encode(EudMessage.Pli("Bravo", p, 100, batteryPct = 50))), 1000).state
        assertEquals("Bravo", s.team.single().callsign)
        assertTrue(s.team.single().isEud)
        assertEquals(50, s.team.single().batteryPct)

        val chat = s.reduce(pkt(2, PortNum.TEXT_MESSAGE_APP, "on the ridge".toByteArray(), id = 9), 2000)
        assertEquals("Bravo", chat.state.chat.single().fromName)
        assertIs<TeamState.Effect.ChatReceived>(chat.effects.single())
        // duplicate delivery is ignored
        assertEquals(1, chat.state.reduce(pkt(2, PortNum.TEXT_MESSAGE_APP, "on the ridge".toByteArray(), id = 9), 2100).state.chat.size)

        val sos = chat.state.reduce(pkt(2, PortNum.PRIVATE_APP, EudCodec.encode(EudMessage.Sos("Bravo", p, "hurt", 200))), 3000)
        assertIs<TeamState.Effect.SosReceived>(sos.effects.single())
        assertEquals(1, sos.state.activeSos.size)
        val cancelled = sos.state.reduce(pkt(2, PortNum.PRIVATE_APP, EudCodec.encode(EudMessage.SosCancel("Bravo", 300))), 4000).state
        assertTrue(cancelled.activeSos.isEmpty())
    }

    @Test fun nodeDbDoesNotOverrideEudCallsign() {
        var s = TeamState(myNodeNum = 1)
        s = s.onEud(2, EudMessage.Pli("Bravo", GeoPoint(1.0, 1.0), 100), 0).state
        s = s.reduce(RadioEvent.Node(2, eud.core.mesh.NodeUser("!2", "Meshtastic 1a2b", "1a2b"), null, null, 50, null), 0).state
        assertEquals("Bravo", s.members[2]!!.callsign)
    }

    @Test fun deletedWaypointIsNotResurrected() {
        var s = TeamState(myNodeNum = 1)
        val add = EudMessage.WaypointAdd("w1", "Camp", WaypointType.CAMP, GeoPoint(1.0, 1.0), 100)
        s = s.onEud(2, add, 0).state
        s = s.onEud(2, EudMessage.WaypointDelete("w1"), 0).state
        s = s.onEud(3, add, 0).state
        assertTrue(s.waypoints.isEmpty())
    }
}

class DemoTeamTest {
    @Test fun demoTeamPopulatesState() {
        val now = 1_765_000_000_000L
        val demo = eud.core.demo.DemoTeam(GeoPoint(40.34, -105.68, 2500.0), kotlin.random.Random(1))
        var s = TeamState()
        for (e in demo.connect(now)) s = s.reduce(e, now).state
        assertEquals(eud.core.demo.DemoTeam.MY_NODE, s.myNodeNum)
        assertEquals(setOf("Bravo", "Charlie", "Delta (Meshtastic)"), s.team.map { it.callsign }.toSet())
        assertEquals(3, s.waypoints.size)
        assertEquals(1, s.chat.size)
        // Outgoing chat gets acked
        s = s.addOutgoingChat(eud.core.model.ChatMessage(4242, eud.core.demo.DemoTeam.MY_NODE, "Me", "hi", now, true, false))
        s = s.reduce(demo.ackFor(4242), now).state
        assertEquals(true, s.chat.last().delivered)
        val sos = s.reduce(demo.charlieSos(now), now)
        assertEquals("Charlie", sos.state.activeSos.single().callsign)
        assertTrue(sos.state.reduce(demo.charlieSosCancel(now), now).state.activeSos.isEmpty())
        // Bravo actually moves
        assertTrue(Geo.distanceM(demo.bravoPosition(now), demo.bravoPosition(now + 300_000)) > 50)
    }
}

class DetectionTest {
    private val here = GeoPoint(40.34, -105.68, 2900.0)

    @Test fun remoteIdRoundTrip() {
        val p = GeoPoint(40.335, -105.672)
        val loc = eud.core.detect.RemoteId.encodeLocation(p, 3000.0, 95.5, 270.0, 12.25, -1.5)
        val m = eud.core.detect.RemoteId.decodeMessage(loc).single() as eud.core.detect.RemoteId.Location
        assertEquals(p.lat, m.point!!.lat, 1e-6); assertEquals(p.lon, m.point!!.lon, 1e-6)
        assertEquals(3000.0, m.altitudeM); assertEquals(95.5, m.heightM)
        assertEquals(270.0, m.directionDeg); assertEquals(12.25, m.speedMps); assertEquals(-1.5, m.verticalSpeedMps)
        val fast = eud.core.detect.RemoteId.decodeMessage(eud.core.detect.RemoteId.encodeLocation(p, 0.0, 0.0, 10.0, 100.0)).single() as eud.core.detect.RemoteId.Location
        assertEquals(100.0, fast.speedMps!!, 0.75)

        val basic = eud.core.detect.RemoteId.decodeMessage(eud.core.detect.RemoteId.encodeBasicId("ABC123", eud.core.detect.RemoteId.UaType.MULTIROTOR)).single() as eud.core.detect.RemoteId.BasicId
        assertEquals("ABC123", basic.uasId); assertEquals(eud.core.detect.RemoteId.UaType.MULTIROTOR, basic.uaType); assertEquals(1, basic.idType)

        val pack = eud.core.detect.RemoteId.pack(eud.core.detect.RemoteId.encodeBasicId("X1", eud.core.detect.RemoteId.UaType.AEROPLANE), loc,
            eud.core.detect.RemoteId.encodeSystem(GeoPoint(40.0, -105.0, 1600.0)), eud.core.detect.RemoteId.encodeOperatorId("OP1"))
        val msgs = eud.core.detect.RemoteId.decodeWifiVendorIe(eud.core.detect.RemoteId.wifiVendorIe(3, pack))
        assertEquals(4, msgs.size)
        val sys = msgs[2] as eud.core.detect.RemoteId.SystemMsg
        assertEquals(40.0, sys.operator!!.lat, 1e-6); assertEquals(1600.0, sys.operatorAltM)
        assertEquals("OP1", (msgs[3] as eud.core.detect.RemoteId.OperatorId).id)
        // BLE wrapper
        assertEquals(1, eud.core.detect.RemoteId.decodeBle(eud.core.detect.RemoteId.bleServiceData(0, loc)).size)
        assertTrue(eud.core.detect.RemoteId.decodeBle(byteArrayOf(1, 2, 3)).isEmpty())
    }

    @Test fun demoSkyProducesDroneTrackerAndAlerts() {
        val now = 1_765_000_000_000L
        val sky = DemoSky(here, kotlin.random.Random(2))
        val mon = eud.core.detect.DetectionMonitor()
        val events = ArrayList<eud.core.detect.ActivityEvent>()
        for ((o, pos) in sky.history(now)) events += mon.observe(o, pos)
        for (i in 0 until 8) for (o in sky.tick(now + i * 5_000L)) events += mon.observe(o, here)
        val snap = mon.snapshot(now + 40_000)
        val drone = snap.drones.single()
        assertEquals("1581F5FJD239C00DW22E", drone.uasId)
        assertEquals(eud.core.detect.RemoteId.UaType.MULTIROTOR, drone.uaType)
        assertNotNull(drone.point); assertNotNull(drone.operator)
        assertEquals("FA3XYZ12345", drone.operatorId)
        assertEquals(90.0, drone.heightM)
        assertTrue(Geo.distanceM(here, drone.point!!) in 200.0..1300.0)
        assertTrue(events.any { it.kind == eud.core.detect.ActivityEvent.Kind.DRONE_NEW })
        assertEquals(1, events.count { it.kind == eud.core.detect.ActivityEvent.Kind.TRACKER_FOLLOWING })
        assertEquals("Apple Find My tag (AirTag or similar)", snap.followers.single().label)
        assertTrue(snap.emitters.count { it.kind == eud.core.detect.EmitterKind.WIFI } >= 3)
        // goes quiet -> lost
        assertTrue(mon.expire(now + 200_000).any { it.kind == eud.core.detect.ActivityEvent.Kind.DRONE_LOST })
    }

    @Test fun droneSightingOverMesh() {
        val m = EudMessage.DroneSighting("1581F5FJD239C00DW22E", 2, GeoPoint(40.3, -105.6, 3000.0), 90.0, 9.5, 135.0, GeoPoint(40.29, -105.61), 1_765_000_000)
        val b = EudCodec.encode(m)
        assertTrue(b.size < 80, "${b.size} bytes")
        val back = EudCodec.decode(b) as EudMessage.DroneSighting
        assertEquals(m.uasId, back.uasId); assertEquals(m.heightM, back.heightM); assertEquals(m.point!!.lat, back.point!!.lat, 1e-6)
        val r = TeamState(myNodeNum = 1).onEud(2, m, 0)
        assertIs<TeamState.Effect.DroneReported>(r.effects.single())
    }
}

class AdsbTest {
    @Test fun gdl90CrcMatchesSpecExample() {
        // Heartbeat example from the GDL 90 spec: 7E 00 81 41 DB D0 08 02 B3 8B 7E
        val frame = byteArrayOf(0x7E, 0x00, 0x81.toByte(), 0x41, 0xDB.toByte(), 0xD0.toByte(), 0x08, 0x02, 0xB3.toByte(), 0x8B.toByte(), 0x7E)
        val msgs = eud.core.detect.Gdl90.unframe(frame)
        assertEquals(1, msgs.size)
        assertEquals(true, eud.core.detect.Gdl90.decodeHeartbeat(msgs[0])!!.gpsValid)
        frame[3] = 0x42 // corrupt -> dropped
        assertTrue(eud.core.detect.Gdl90.unframe(frame).isEmpty())
    }

    @Test fun trafficRoundTripAndEscaping() {
        val t = eud.core.detect.Gdl90.Traffic(0x7E7D01, "N738GT", GeoPoint(40.4, -105.7), 12_500, true, 110, -640, 70.3,
            eud.core.detect.Gdl90.Category.ROTORCRAFT, 0)
        val back = eud.core.detect.Gdl90.decodeTraffic(eud.core.detect.Gdl90.unframe(eud.core.detect.Gdl90.encodeTraffic(t)).single())!!
        assertEquals(0x7E7D01, back.icao)
        assertEquals("N738GT", back.callsign)
        assertEquals(40.4, back.point.lat, 1e-4); assertEquals(-105.7, back.point.lon, 1e-4)
        assertEquals(12_500, back.altitudeFt); assertEquals(110, back.speedKt); assertEquals(-640, back.verticalFpm)
        assertEquals(70.3, back.trackDeg, 1.5)
        assertEquals(eud.core.detect.Gdl90.Category.ROTORCRAFT, back.category)
        assertTrue(back.airborne)
    }

    @Test fun demoAircraftAndLowAlert() {
        val me = GeoPoint(40.34, -105.68, 2900.0)
        val sky = DemoSky(me, kotlin.random.Random(3))
        val mon = eud.core.detect.DetectionMonitor()
        val now = System.currentTimeMillis()
        val ev = mon.observeAdsb(sky.adsb(now), me, now)
        val snap = mon.snapshot(now)
        assertTrue(snap.adsbConnected)
        assertEquals(3, snap.aircraft.size)
        assertEquals("LIFE2", snap.aircraft.first().traffic.callsign) // low helicopter sorted first
        assertTrue(snap.aircraft.first().low)
        assertEquals(1, ev.count { it.kind == eud.core.detect.ActivityEvent.Kind.AIRCRAFT_LOW })
        assertFalse(snap.aircraft.first { it.traffic.callsign == "UAL1472" }.low)
        assertTrue(mon.snapshot(now + 60_000).adsbConnected.not())
    }
}

class BallisticsTest {
    private val b = eud.core.ballistics.Ballistics
    private val r308 = eud.core.ballistics.RifleProfile.EXAMPLES.first { it.id == "ex-308" }

    @Test fun zeroedAtZeroRange() {
        val s = b.solve(r308, eud.core.ballistics.Conditions(), listOf(100.0)).single()
        assertEquals(0.0, s.dropIn, 0.05)
    }

    @Test fun vacuumMatchesPhysics() {
        // Absurdly high BC = no drag. Flat fire, zero at 1 yd with 0 sight height: drop = g t²/2.
        val p = r308.copy(bc = 1e9, zeroRangeYd = 1.0, sightHeightIn = 0.0, twistIn = null)
        val s = b.solve(p, eud.core.ballistics.Conditions(), listOf(500.0)).single()
        val t = 1500.0 / 2600.0
        assertEquals(t, s.timeS, 0.002)
        assertEquals(-0.5 * 32.174 * t * t * 12, s.dropIn, 1.5)
        assertEquals(2600.0, s.velocityFps, 1.0)
    }

    @Test fun matchesHornadyPublishedData() {
        // Hornady's published numbers for 6.5 Creedmoor 143 gr ELD-X @ 2700 fps (100 yd zero, 1.5" sight):
        // velocity 2557 / 2284 / 2028 fps at 100 / 300 / 500 yd, drop about -55 in at 500 yd.
        val p = eud.core.ballistics.RifleProfile.EXAMPLES.first { it.id == "ex-65cm" }.copy(twistIn = null)
        val s = b.solve(p, eud.core.ballistics.Conditions(), listOf(100.0, 300.0, 500.0)).associateBy { it.rangeYd.toInt() }
        assertEquals(2557.0, s.getValue(100).velocityFps, 15.0)
        assertEquals(2284.0, s.getValue(300).velocityFps, 15.0)
        assertEquals(2028.0, s.getValue(500).velocityFps, 15.0)
        assertEquals(-55.1, s.getValue(500).dropIn, 2.5)
    }

    @Test fun windDrift() {
        // 10 mph full-value wind from the right pushes the bullet left, so you hold right (+).
        val c = eud.core.ballistics.Conditions(windMph = 10.0, windClock = 3.0)
        val k = b.solve(r308.copy(twistIn = null), c, listOf(1000.0)).single()
        assertTrue(k.driftIn < 0, "drift ${k.driftIn}")
        assertTrue(k.windageMoa in 8.0..13.0, "wind ${k.windageMoa}")
        val head = b.solve(r308.copy(twistIn = null), c.copy(windClock = 12.0), listOf(1000.0)).single()
        assertEquals(0.0, head.driftIn, 0.5)
    }

    @Test fun thinAirAndAnglesShootFlatter() {
        val sea = b.solve(r308, eud.core.ballistics.Conditions(), listOf(600.0)).single()
        val high = b.solve(r308, eud.core.ballistics.Conditions(stationPressureInHg = eud.core.ballistics.Conditions.pressureAtAltitudeInHg(9000.0)), listOf(600.0)).single()
        val steep = b.solve(r308, eud.core.ballistics.Conditions(shotAngleDeg = -30.0), listOf(600.0)).single()
        assertTrue(high.elevationMoa < sea.elevationMoa)
        assertTrue(steep.elevationMoa < sea.elevationMoa)
        assertTrue(b.stability(r308, eud.core.ballistics.Conditions())!! in 1.3..2.5)
    }
}
