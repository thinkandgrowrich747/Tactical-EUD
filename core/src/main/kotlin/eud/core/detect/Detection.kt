package eud.core.detect

import eud.core.geo.Geo
import eud.core.model.GeoPoint

/** One received radio advertisement, as the phone's Bluetooth or Wi-Fi scanner reports it. */
data class RawObservation(
    val source: Source,
    /** MAC address (BLE/Wi-Fi BSSID). Many devices rotate it for privacy. */
    val address: String,
    val rssi: Int,
    val timeMs: Long,
    val name: String? = null,
    /** BLE service data, keyed by lower-case 128-bit UUID string. */
    val serviceData: Map<String, ByteArray> = emptyMap(),
    /** BLE manufacturer data, keyed by company ID. */
    val manufacturerData: Map<Int, ByteArray> = emptyMap(),
    val serviceUuids: List<String> = emptyList(),
    /** Wi-Fi vendor-specific information element bodies (element ID 221). */
    val vendorIes: List<ByteArray> = emptyList(),
) {
    enum class Source { BLE, WIFI }
}

enum class EmitterKind(val label: String) { BLE("Bluetooth device"), WIFI("Wi-Fi network"), TRACKER("Tracking tag") }

data class Drone(
    val key: String,
    val uasId: String,
    val uaType: RemoteId.UaType,
    val point: GeoPoint?,
    val altitudeM: Double?,
    val heightM: Double?,
    val speedMps: Double?,
    val directionDeg: Double?,
    val operator: GeoPoint?,
    val operatorId: String,
    val description: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val rssi: Int?,
    /** null when this phone heard it; else the teammate who reported it over the mesh. */
    val reportedBy: String? = null,
)

data class Emitter(
    val key: String,
    val kind: EmitterKind,
    val label: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val sightings: Int,
    val lastRssi: Int,
    val bestRssi: Int,
    /** Where I was the first time I heard it, and the farthest I've been from there while still hearing it. */
    val firstMyPos: GeoPoint?,
    val maxMovedM: Double,
) {
    /** A tag that keeps showing up while you move is a possible "someone is tracking you" sign. */
    val following: Boolean
        get() = kind == EmitterKind.TRACKER && lastSeenMs - firstSeenMs >= DetectionMonitor.FOLLOW_MIN_MS &&
            maxMovedM >= DetectionMonitor.FOLLOW_MIN_MOVE_M
}

data class Aircraft(
    val traffic: Gdl90.Traffic,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    /** Altitude above you in feet (uses your GPS altitude when known). */
    val aboveMeFt: Int?,
    val distanceM: Double?,
    /** Low and close: worth an alert (helicopter, crop duster, search plane...). */
    val low: Boolean,
)

data class ActivityEvent(val timeMs: Long, val kind: Kind, val text: String, val point: GeoPoint? = null) {
    enum class Kind { DRONE_NEW, DRONE_LOST, DRONE_TEAM, TRACKER_FOLLOWING, AIRCRAFT_NEW, AIRCRAFT_LOW, INFO }
}

data class DetectionSnapshot(
    val drones: List<Drone> = emptyList(),
    val emitters: List<Emitter> = emptyList(),
    val log: List<ActivityEvent> = emptyList(),
    /** Distinct emitters heard per minute, oldest first (last 30 minutes). */
    val perMinute: List<Int> = emptyList(),
    val aircraft: List<Aircraft> = emptyList(),
    /** True while an ADS-B receiver (e.g. Stratux) is sending us data. */
    val adsbConnected: Boolean = false,
) {
    val activeDrones get() = drones
    val followers get() = emitters.filter { it.following }
    fun count(kind: EmitterKind, sinceMs: Long) = emitters.count { it.kind == kind && it.lastSeenMs >= sinceMs }
}

/**
 * Passive, receive-only monitor. Turns raw Bluetooth/Wi-Fi advertisements into drones,
 * tracking tags and a general "how busy is the airwaves around me" picture.
 * Not thread-safe: call from one thread/coroutine at a time.
 */
class DetectionMonitor {
    companion object {
        const val DRONE_LOST_MS = 60_000L
        const val EMITTER_FORGET_MS = 15 * 60_000L
        const val FOLLOW_MIN_MS = 10 * 60_000L
        const val FOLLOW_MIN_MOVE_M = 300.0
        const val MAX_LOG = 300
        const val AIRCRAFT_LOST_MS = 60_000L
        /** Alert on aircraft within this distance... */
        const val LOW_RADIUS_M = 5_000.0
        /** ...and below this height above you (helicopters always count). */
        const val LOW_CEILING_FT = 2_500
        const val APPLE = 0x004C
        const val SAMSUNG_TAG_UUID = "0000fd5a-0000-1000-8000-00805f9b34fb"
        const val TILE_UUID_1 = "0000feed-0000-1000-8000-00805f9b34fb"
        const val TILE_UUID_2 = "0000feec-0000-1000-8000-00805f9b34fb"
    }

    private val drones = LinkedHashMap<String, Drone>()
    private val emitters = LinkedHashMap<String, Emitter>()
    private val log = ArrayList<ActivityEvent>()
    private val minuteSets = ArrayDeque<Pair<Long, MutableSet<String>>>()
    private val alertedFollowers = HashSet<String>()
    private val aliases = HashMap<String, String>()
    private val aircraft = LinkedHashMap<Int, Aircraft>()
    private val alertedLow = HashSet<Int>()
    private var lastAdsbMs = 0L

    /** Feed one UDP datagram from an ADS-B receiver (GDL 90). */
    fun observeAdsb(datagram: ByteArray, me: GeoPoint?, now: Long): List<ActivityEvent> {
        val events = ArrayList<ActivityEvent>()
        for (m in Gdl90.unframe(datagram)) {
            lastAdsbMs = now
            val t = Gdl90.decodeTraffic(m)?.takeIf { m[0].toInt() == Gdl90.ID_TRAFFIC } ?: continue
            val old = aircraft[t.icao]
            val dist = me?.let { Geo.distanceM(it, t.point) }
            val above = t.altitudeFt?.let { ft -> me?.altM?.let { ft - (it * 3.28084).toInt() } ?: ft }
            val low = t.airborne && dist != null && dist <= LOW_RADIUS_M &&
                (t.category == Gdl90.Category.ROTORCRAFT || (above != null && above <= LOW_CEILING_FT))
            val a = Aircraft(t, old?.firstSeenMs ?: now, now, above, dist, low)
            aircraft[t.icao] = a
            val name = t.callsign.ifBlank { t.icaoHex }
            val where = listOfNotNull(dist?.let { "%.1f mi".format(it / 1609.344) }, above?.let { "$it ft above you" }).joinToString(", ")
            if (old == null) events += ActivityEvent(now, ActivityEvent.Kind.AIRCRAFT_NEW, "${t.category.label} $name: $where", t.point)
            if (low && alertedLow.add(t.icao)) events += ActivityEvent(now, ActivityEvent.Kind.AIRCRAFT_LOW, "Low ${t.category.label.lowercase()} $name nearby: $where", t.point)
        }
        log(events)
        return events
    }

    /** Classifies a BLE advertisement as a known tracking tag, or null. */
    fun trackerType(o: RawObservation): String? = when {
        o.manufacturerData[APPLE]?.let { it.isNotEmpty() && it[0].toInt() == 0x12 } == true -> "Apple Find My tag (AirTag or similar)"
        o.serviceData.containsKey(SAMSUNG_TAG_UUID) || SAMSUNG_TAG_UUID in o.serviceUuids -> "Samsung SmartTag"
        listOf(TILE_UUID_1, TILE_UUID_2).any { it in o.serviceUuids || o.serviceData.containsKey(it) } -> "Tile tracker"
        else -> null
    }

    /** Feed one observation. Returns new activity events (for alerts). */
    fun observe(o: RawObservation, me: GeoPoint?): List<ActivityEvent> {
        val events = ArrayList<ActivityEvent>()
        countMinute(o.address, o.timeMs)

        // 1. Drone Remote ID?
        val rid = when (o.source) {
            RawObservation.Source.BLE -> o.serviceData[RemoteId.BLE_SERVICE_UUID]?.let { RemoteId.decodeBle(it) }.orEmpty()
            RawObservation.Source.WIFI -> o.vendorIes.flatMap { RemoteId.decodeWifiVendorIe(it) }
        }
        if (rid.isNotEmpty()) {
            events += applyRemoteId(o.address, rid, o.timeMs, o.rssi, null, me)
            return events.also { log(it) }
        }

        // 2. Tracker or generic emitter
        val tracker = if (o.source == RawObservation.Source.BLE) trackerType(o) else null
        val kind = when { tracker != null -> EmitterKind.TRACKER; o.source == RawObservation.Source.WIFI -> EmitterKind.WIFI; else -> EmitterKind.BLE }
        val key = "${o.source}-${o.address}"
        val old = emitters[key]
        val moved = if (old?.firstMyPos != null && me != null) Geo.distanceM(old.firstMyPos, me) else 0.0
        val e = Emitter(
            key = key, kind = kind,
            label = tracker ?: o.name?.takeIf { it.isNotBlank() } ?: if (kind == EmitterKind.WIFI) "Hidden network" else "Unnamed device",
            firstSeenMs = old?.firstSeenMs ?: o.timeMs, lastSeenMs = o.timeMs,
            sightings = (old?.sightings ?: 0) + 1, lastRssi = o.rssi, bestRssi = maxOf(old?.bestRssi ?: -200, o.rssi),
            firstMyPos = old?.firstMyPos ?: me, maxMovedM = maxOf(old?.maxMovedM ?: 0.0, moved),
        )
        emitters[key] = e
        if (e.following && alertedFollowers.add(key)) {
            events += ActivityEvent(o.timeMs, ActivityEvent.Kind.TRACKER_FOLLOWING,
                "${e.label} has been near you for ${(e.lastSeenMs - e.firstSeenMs) / 60_000} min while you moved ${e.maxMovedM.toInt()} m. Check your gear and vehicle.", me)
        }
        log(events)
        return events
    }

    /** A drone a teammate heard and shared over the mesh. */
    fun teamReport(uasId: String, uaType: RemoteId.UaType, point: GeoPoint?, heightM: Double?, speedMps: Double?, directionDeg: Double?,
                   operator: GeoPoint?, timeMs: Long, reportedBy: String): List<ActivityEvent> {
        val key = "id-$uasId"
        val existing = drones[key]
        if (existing != null && existing.reportedBy == null && timeMs - existing.lastSeenMs < DRONE_LOST_MS) return emptyList() // we hear it ourselves
        val isNew = existing == null
        drones[key] = Drone(key, uasId, uaType, point, point?.altM, heightM, speedMps, directionDeg, operator,
            existing?.operatorId ?: "", existing?.description ?: "", existing?.firstSeenMs ?: timeMs, timeMs, null, reportedBy)
        val ev = if (isNew) listOf(ActivityEvent(timeMs, ActivityEvent.Kind.DRONE_TEAM, "$reportedBy spotted a ${uaType.label.lowercase()} ($uasId)", point)) else emptyList()
        log(ev)
        return ev
    }

    private fun applyRemoteId(address: String, msgs: List<RemoteId.Message>, now: Long, rssi: Int, by: String?, me: GeoPoint?): List<ActivityEvent> {
        // Key by UAS ID when we have it (MAC addresses can rotate), else by address until the ID arrives.
        val basic = msgs.filterIsInstance<RemoteId.BasicId>().firstOrNull { it.uasId.isNotBlank() }
        val macKey = "mac-$address"
        val key = basic?.let { "id-${it.uasId}" } ?: aliases[address] ?: macKey
        if (basic != null) {
            aliases[address] = key
            drones.remove(macKey)?.let { partial -> if (key !in drones) drones[key] = partial.copy(key = key) }
        }
        val old = drones[key]
        var d = old ?: Drone(key, basic?.uasId ?: "Unknown ID", RemoteId.UaType.NONE, null, null, null, null, null, null, "", "", now, now, rssi, by)
        for (m in msgs) d = when (m) {
            is RemoteId.BasicId -> d.copy(uasId = m.uasId.ifBlank { d.uasId }, uaType = if (m.uaType != RemoteId.UaType.NONE) m.uaType else d.uaType)
            is RemoteId.Location -> d.copy(point = m.point ?: d.point, altitudeM = m.altitudeM ?: d.altitudeM, heightM = m.heightM ?: d.heightM,
                speedMps = m.speedMps ?: d.speedMps, directionDeg = m.directionDeg ?: d.directionDeg)
            is RemoteId.SystemMsg -> d.copy(operator = m.operator ?: d.operator)
            is RemoteId.OperatorId -> d.copy(operatorId = m.id.ifBlank { d.operatorId })
            is RemoteId.SelfId -> d.copy(description = m.text.ifBlank { d.description })
        }
        d = d.copy(lastSeenMs = now, rssi = rssi, reportedBy = by)
        drones[key] = d
        if (old == null || old.reportedBy != null) {
            val where = if (me != null && d.point != null) " ${Geo.distanceM(me, d.point).toInt()} m away" else ""
            return listOf(ActivityEvent(now, ActivityEvent.Kind.DRONE_NEW, "Drone detected: ${d.uaType.label} ${d.uasId}$where", d.point))
        }
        return emptyList()
    }
    /** Drops stale drones/emitters. Call periodically. */
    fun expire(now: Long): List<ActivityEvent> {
        val events = ArrayList<ActivityEvent>()
        val it = drones.entries.iterator()
        while (it.hasNext()) {
            val d = it.next().value
            if (now - d.lastSeenMs > DRONE_LOST_MS) {
                it.remove()
                events += ActivityEvent(now, ActivityEvent.Kind.DRONE_LOST, "Lost contact with drone ${d.uasId}", d.point)
            }
        }
        emitters.entries.removeAll { now - it.value.lastSeenMs > EMITTER_FORGET_MS }
        aircraft.entries.removeAll { now - it.value.lastSeenMs > AIRCRAFT_LOST_MS }
        alertedLow.retainAll(aircraft.keys)
        while (minuteSets.isNotEmpty() && minuteSets.first().first < now / 60_000 - 30) minuteSets.removeFirst()
        log(events)
        return events
    }

    private fun countMinute(address: String, timeMs: Long) {
        val minute = timeMs / 60_000
        if (minuteSets.isEmpty() || minuteSets.last().first != minute) minuteSets.addLast(minute to HashSet())
        minuteSets.last().second += address
    }

    private fun log(events: List<ActivityEvent>) {
        log += events
        while (log.size > MAX_LOG) log.removeAt(0)
    }

    fun reset() {
        aircraft.clear(); alertedLow.clear(); lastAdsbMs = 0
        drones.clear(); emitters.clear(); log.clear(); minuteSets.clear(); alertedFollowers.clear(); aliases.clear()
    }

    fun note(text: String, now: Long) = log(listOf(ActivityEvent(now, ActivityEvent.Kind.INFO, text)))

    fun snapshot(now: Long): DetectionSnapshot {
        val curMin = now / 60_000
        val counts = (curMin - 29..curMin).map { m -> minuteSets.firstOrNull { it.first == m }?.second?.size ?: 0 }
        return DetectionSnapshot(
            drones = drones.values.sortedByDescending { it.lastSeenMs },
            emitters = emitters.values.sortedWith(compareByDescending<Emitter> { it.following }.thenByDescending { it.kind == EmitterKind.TRACKER }.thenByDescending { it.lastRssi }),
            log = log.toList().asReversed(),
            perMinute = counts,
            aircraft = aircraft.values.sortedWith(compareByDescending<Aircraft> { it.low }.thenBy { it.distanceM ?: Double.MAX_VALUE }),
            adsbConnected = now - lastAdsbMs < 15_000,
        )
    }
}
