package eud.app.data

import android.content.Context
import eud.core.geo.Units
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CoordFormat { LATLON, DMS, MGRS }

enum class Basemap(val label: String, val url: String?, val maxZoom: Int, val attribution: String, val canDownload: Boolean) {
    USGS_TOPO("USGS Topo", "https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/{z}/{y}/{x}", 16, "USGS The National Map", true),
    USGS_IMAGERY("USGS Satellite", "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}", 16, "USGS The National Map", true),
    USGS_HYBRID("USGS Satellite + Topo", "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryTopo/MapServer/tile/{z}/{y}/{x}", 16, "USGS The National Map", true),
    // OSM's tile policy forbids bulk downloading, so it's view-only (cached as you browse).
    OSM("OpenStreetMap (online only)", "https://tile.openstreetmap.org/{z}/{x}/{y}.png", 19, "© OpenStreetMap contributors", false),
    FILE("Imported map file", null, 20, "", false),
}

data class EudSettings(
    val callsign: String = "",
    val radioAddress: String? = null,
    val radioName: String? = null,
    val pliIntervalSec: Int = 60,
    val units: Units = Units.IMPERIAL,
    val coordFormat: CoordFormat = CoordFormat.LATLON,
    val legalBeforeSunriseMin: Int = 30,
    val legalAfterSunsetMin: Int = 30,
    val basemap: Basemap = Basemap.USGS_TOPO,
    val mapFile: String? = null,
    /** Red-on-black UI to keep night vision. */
    val nightRed: Boolean = false,
    /** Passive drone / emitter detection. */
    val detectEnabled: Boolean = true,
    /** Send drones this phone detects to the team over the radio. */
    val shareDrones: Boolean = true,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("eud", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<EudSettings> = _flow.asStateFlow()
    val value get() = _flow.value

    private fun load() = EudSettings(
        callsign = prefs.getString("callsign", "") ?: "",
        radioAddress = prefs.getString("radioAddress", null),
        radioName = prefs.getString("radioName", null),
        pliIntervalSec = prefs.getInt("pliIntervalSec", 60),
        units = runCatching { Units.valueOf(prefs.getString("units", null)!!) }.getOrDefault(Units.IMPERIAL),
        coordFormat = runCatching { CoordFormat.valueOf(prefs.getString("coordFormat", null)!!) }.getOrDefault(CoordFormat.LATLON),
        legalBeforeSunriseMin = prefs.getInt("legalBefore", 30),
        legalAfterSunsetMin = prefs.getInt("legalAfter", 30),
        basemap = runCatching { Basemap.valueOf(prefs.getString("basemap", null)!!) }.getOrDefault(Basemap.USGS_TOPO),
        mapFile = prefs.getString("mapFile", null),
        nightRed = prefs.getBoolean("nightRed", false),
        detectEnabled = prefs.getBoolean("detectEnabled", true),
        shareDrones = prefs.getBoolean("shareDrones", true),
    )

    fun update(f: (EudSettings) -> EudSettings) {
        val s = f(_flow.value)
        prefs.edit()
            .putString("callsign", s.callsign)
            .putString("radioAddress", s.radioAddress)
            .putString("radioName", s.radioName)
            .putInt("pliIntervalSec", s.pliIntervalSec)
            .putString("units", s.units.name)
            .putString("coordFormat", s.coordFormat.name)
            .putInt("legalBefore", s.legalBeforeSunriseMin)
            .putInt("legalAfter", s.legalAfterSunsetMin)
            .putString("basemap", s.basemap.name)
            .putString("mapFile", s.mapFile)
            .putBoolean("nightRed", s.nightRed)
            .putBoolean("detectEnabled", s.detectEnabled)
            .putBoolean("shareDrones", s.shareDrones)
            .apply()
        _flow.value = s
    }
}
