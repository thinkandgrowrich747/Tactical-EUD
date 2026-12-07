package eud.app.data

import android.content.Context
import eud.core.ballistics.DragModel
import eud.core.ballistics.RifleProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The user's rifle/load profiles (plus built-in examples), saved on the phone. */
class RifleStore(context: Context) {
    private val prefs = context.getSharedPreferences("rifles", Context.MODE_PRIVATE)
    private val _mine = MutableStateFlow(load())
    val mine: StateFlow<List<RifleProfile>> = _mine.asStateFlow()
    private val _selectedId = MutableStateFlow(prefs.getString("selected", null) ?: RifleProfile.EXAMPLES.first().id)
    val selectedId: StateFlow<String> = _selectedId.asStateFlow()

    fun all(): List<RifleProfile> = _mine.value + RifleProfile.EXAMPLES
    fun selected(): RifleProfile = all().firstOrNull { it.id == _selectedId.value } ?: RifleProfile.EXAMPLES.first()

    fun select(id: String) { _selectedId.value = id; prefs.edit().putString("selected", id).apply() }

    fun save(p: RifleProfile) {
        _mine.value = _mine.value.filter { it.id != p.id } + p
        persist(); select(p.id)
    }

    fun delete(id: String) {
        _mine.value = _mine.value.filter { it.id != id }
        persist()
        if (_selectedId.value == id) select(RifleProfile.EXAMPLES.first().id)
    }

    private fun persist() = prefs.edit().putString("profiles", JSONArray(_mine.value.map { p ->
        JSONObject().put("id", p.id).put("name", p.name).put("gr", p.bulletWeightGr).put("bc", p.bc)
            .put("model", p.dragModel.name).put("mv", p.muzzleVelocityFps).put("zero", p.zeroRangeYd).put("sh", p.sightHeightIn)
            .put("twist", p.twistIn ?: JSONObject.NULL).put("dia", p.bulletDiameterIn ?: JSONObject.NULL).put("len", p.bulletLengthIn ?: JSONObject.NULL)
    }).toString()).apply()

    private fun load(): List<RifleProfile> = runCatching {
        val a = JSONArray(prefs.getString("profiles", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            fun opt(k: String) = if (o.isNull(k)) null else o.getDouble(k)
            RifleProfile(o.getString("id"), o.getString("name"), o.getDouble("gr"), o.getDouble("bc"),
                DragModel.valueOf(o.getString("model")), o.getDouble("mv"), o.getDouble("zero"), o.getDouble("sh"),
                opt("twist"), opt("dia"), opt("len"))
        }
    }.getOrDefault(emptyList())
}
