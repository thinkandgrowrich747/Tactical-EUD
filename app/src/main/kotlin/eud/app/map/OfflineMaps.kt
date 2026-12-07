package eud.app.map

import android.content.Context
import eud.app.data.Basemap
import eud.app.data.EudSettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

data class SavedArea(val id: Long, val name: String, val basemap: String, val region: OfflineRegion)

sealed interface DownloadProgress {
    data class Running(val done: Long, val total: Long) : DownloadProgress
    data object Complete : DownloadProgress
    data class Failed(val reason: String) : DownloadProgress
}

/**
 * "Save this area for offline": downloads the basemap tiles for the visible area into
 * MapLibre's offline database (while you still have Wi-Fi/cell at home). Once saved, the
 * map shows those tiles with no connection at all.
 */
class OfflineMaps(private val context: Context) {
    private val manager = OfflineManager.getInstance(context).apply { setOfflineMapboxTileCountLimit(250_000) }

    /** MapLibre's offline regions need a style URL, so we write the style to a local file. */
    private fun styleUrlFor(b: Basemap): String {
        val f = File(context.filesDir, "offline-style-${b.name}.json")
        f.writeText(MapStyle.styleJson(EudSettings(basemap = b)))
        return "file://" + f.absolutePath
    }

    /** Rough tile count for the area, to warn before huge downloads. */
    fun estimateTiles(bounds: LatLngBounds, minZoom: Int, maxZoom: Int): Long {
        fun x(lon: Double, z: Int) = floor((lon + 180) / 360 * 2.0.pow(z)).toLong()
        fun y(lat: Double, z: Int): Long {
            val r = Math.toRadians(lat)
            return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * 2.0.pow(z)).toLong()
        }
        var n = 0L
        for (z in minZoom..maxZoom) {
            val dx = x(bounds.longitudeEast, z) - x(bounds.longitudeWest, z) + 1
            val dy = y(bounds.latitudeSouth, z) - y(bounds.latitudeNorth, z) + 1
            n += dx * dy
        }
        return n
    }

    fun download(name: String, basemap: Basemap, bounds: LatLngBounds, minZoom: Int, maxZoom: Int, pixelRatio: Float): Flow<DownloadProgress> = callbackFlow {
        require(basemap.canDownload) { "${basemap.label} can't be downloaded" }
        val def = OfflineTilePyramidRegionDefinition(styleUrlFor(basemap), bounds, minZoom.toDouble(), maxZoom.toDouble(), pixelRatio)
        val meta = JSONObject().put("name", name).put("basemap", basemap.name).toString().toByteArray()
        var region: OfflineRegion? = null
        manager.createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) {
                region = offlineRegion
                offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        if (status.isComplete) {
                            trySend(DownloadProgress.Complete)
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            close()
                        } else trySend(DownloadProgress.Running(status.completedResourceCount, status.requiredResourceCount))
                    }
                    override fun onError(error: OfflineRegionError) {
                        // Individual tile errors are retried by MapLibre; only report them.
                        trySend(DownloadProgress.Failed("${error.reason}: ${error.message}"))
                    }
                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        trySend(DownloadProgress.Failed("Area too large (limit $limit tiles). Zoom in or lower max detail."))
                        offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                        close()
                    }
                })
                offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }
            override fun onError(error: String) {
                trySend(DownloadProgress.Failed(error)); close()
            }
        })
        awaitClose { region?.setDownloadState(OfflineRegion.STATE_INACTIVE) }
    }

    suspend fun list(): List<SavedArea> = suspendCancellableCoroutine { cont ->
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                cont.resume(offlineRegions.orEmpty().map { r ->
                    val m = runCatching { JSONObject(String(r.metadata)) }.getOrNull()
                    SavedArea(r.id, m?.optString("name") ?: "Area ${r.id}", m?.optString("basemap") ?: "", r)
                })
            }
            override fun onError(error: String) = cont.resume(emptyList())
        })
    }

    suspend fun delete(area: SavedArea): Boolean = suspendCancellableCoroutine { cont ->
        area.region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() = cont.resume(true)
            override fun onError(error: String) = cont.resume(false)
        })
    }
}
