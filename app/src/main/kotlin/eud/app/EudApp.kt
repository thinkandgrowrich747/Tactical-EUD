package eud.app

import android.app.Application
import eud.app.data.EudRepository
import org.maplibre.android.MapLibre

class EudApp : Application() {
    lateinit var repo: EudRepository
        private set

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        repo = EudRepository(this)
    }
}
