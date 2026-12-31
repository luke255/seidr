package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.update.Updater
import eu.bradshaw.seidr.vis.VisPrefs
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** One of this device's own settings in the file: what's in it for it, and putting that back. One entry for both, so neither can be forgotten. */
class HereSetting(val name: String, val get: () -> JsonElement, val put: (SettingsBackup) -> Unit)

/** Every one of them (`SettingsKeptTest` fails for a new setting that's neither here nor said there to be left out). */
fun hereSettings(s: Settings, vis: VisPrefs): List<HereSetting> {
    fun switch(name: String, now: StateFlow<Boolean>, set: (Boolean) -> Unit) =
        HereSetting(name, { JsonPrimitive(now.value) }) { b -> b.on(name)?.let(set) }
    // Null is a choice like the others: Seiðr decides.
    fun choice(name: String, now: StateFlow<Boolean?>, set: (Boolean?) -> Unit) =
        HereSetting(name, { now.value?.let(::JsonPrimitive) ?: JsonNull }) { b -> if (b.unset(name)) set(null) else b.on(name)?.let(set) }
    fun texts(name: String, now: () -> Set<String>, set: (Set<String>) -> Unit) =
        HereSetting(name, { JsonArray(now().sorted().map(::JsonPrimitive)) }) { b -> b.texts(name)?.let(set) }
    return listOf(
        switch("wifi_only", s.wifiOnly, s::setWifiOnly),
        switch("save_mobile_data", s.saveMobileData, s::setSaveMobileData),
        choice("replay_gain", s.replayGainChoice, s::setReplayGain),
        switch("keep_awake", s.keepAwake, s::setKeepAwake),
        switch("plays_in_background", s.playsInBackground, s::setPlaysInBackground),
        switch("one_queue", s.oneQueue, s::setOneQueue),
        switch("anyone_plays", s.anyonePlays, s::setAnyonePlays),
        choice("ask_who", s.askWho, s::setAskWho),
        switch("auto_update", s.autoUpdate, s::setAutoUpdate),
        switch("betas", s.betas, s::setBetas),
        switch("reporting", s.badReports, s::setBadReports),
        switch("vis_info", vis.showInfo, vis::setShowInfo),
        switch("vis_stats", vis.showStats, vis::setShowStats),
        switch("vis_quality_first", vis.qualityFirst, vis::setQualityFirst),
        texts("vis_loved", { vis.lovedPaths }) { vis.choose(it, null) },
        texts("vis_hidden", { vis.bannedPaths }) { vis.choose(null, it) },
    )
}

/**
 * Makes and takes back a [SettingsBackup], for whoever's in use. Not in it: logins, PINs, certificates,
 * what the visualiser learned about this device, and anything a permission goes with. Not for kids or the guest.
 */
class SettingsFile(private val graph: Graph) {
    private fun me() = graph.settings.active.value?.takeIf { !it.guest && it.kidOf == null }

    suspend fun make(): String? {
        val p = me() ?: return null
        val s = graph.settings
        // A colour only for this device goes with the person's others (`SettingsSync.restore`).
        val colour = THEME_HERE to if (s.themeHere(p.userKey)) JsonPrimitive(s.themeOf(p)) else JsonNull
        return SettingsBackup.write(SettingsBackup(at = System.currentTimeMillis(), set = graph.settingsSync.toKeep(p),
            here = hereSettings(s, graph.visPrefs).associate { it.name to it.get() } + colour))
    }

    /** Whoever's in use has what's in [b] now, on all their devices; this one has its own back too. */
    suspend fun restore(b: SettingsBackup) {
        val p = me() ?: return
        val playlists = graph.library.allPlaylists.value?.mapTo(HashSet()) { it.id }?.apply { Stock.entries.forEach { add(it.sourceId); add(it.key) } }
        graph.settingsSync.restore(p, b.changes(playlists), b.here[THEME_HERE])
        val s = graph.settings
        val (wifiOnly, betas) = s.wifiOnly.value to s.betas.value
        hereSettings(s, graph.visPrefs).forEach { it.put(b) }
        if (s.wifiOnly.value != wifiOnly) graph.sync.requeueDownloads()
        if (s.betas.value != betas) Updater.channelChanged()
    }

    companion object { const val THEME_HERE = "theme_here" }
}
