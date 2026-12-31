package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.Graph
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Makes and takes back a [SettingsBackup], for whoever's in use. Not in it: logins, PINs, certificates,
 * what the visualiser learned about this device, and anything a permission goes with. Not for kids or the guest.
 */
class SettingsFile(private val graph: Graph) {
    private fun me() = graph.settings.active.value?.takeIf { !it.guest && it.kidOf == null }

    suspend fun make(): String? {
        val p = me() ?: return null
        val s = graph.settings
        val vis = graph.visPrefs
        fun on(v: Boolean?): JsonElement = v?.let(::JsonPrimitive) ?: JsonNull
        fun all(v: Set<String>) = JsonArray(v.sorted().map(::JsonPrimitive))
        return SettingsBackup.write(SettingsBackup(at = System.currentTimeMillis(), set = graph.settingsSync.toKeep(p), here = mapOf(
            "theme_here" to if (s.themeHere(p.userKey)) JsonPrimitive(s.themeOf(p)) else JsonNull,
            "wifi_only" to on(s.wifiOnly.value),
            "save_mobile_data" to on(s.saveMobileData.value),
            "replay_gain" to on(s.replayGainChoice.value),
            "keep_awake" to on(s.keepAwake.value),
            "plays_in_background" to on(s.playsInBackground.value),
            "one_queue" to on(s.oneQueue.value),
            "anyone_plays" to on(s.anyonePlays.value),
            "ask_who" to on(s.askWho.value),
            "auto_update" to on(s.autoUpdate.value),
            "betas" to on(s.betas.value),
            "reporting" to on(s.badReports.value),
            "vis_info" to on(vis.showInfo.value),
            "vis_stats" to on(vis.showStats.value),
            "vis_quality_first" to on(vis.qualityFirst.value),
            "vis_loved" to all(vis.lovedPaths),
            "vis_hidden" to all(vis.bannedPaths),
        )))
    }

    /** Whoever's in use has what's in [b] now, on all their devices; this one has its own back too. */
    suspend fun restore(b: SettingsBackup) {
        val p = me() ?: return
        val playlists = graph.library.allPlaylists.value?.mapTo(HashSet()) { it.id }?.apply { Stock.entries.forEach { add(it.sourceId); add(it.key) } }
        graph.settingsSync.restore(p, b.changes(playlists), b.here["theme_here"])
        val s = graph.settings
        b.on("wifi_only")?.let { if (it != s.wifiOnly.value) { s.setWifiOnly(it); graph.sync.requeueDownloads() } }
        b.on("save_mobile_data")?.let(s::setSaveMobileData)
        b.on("replay_gain")?.let(s::setReplayGain)
        b.on("keep_awake")?.let(s::setKeepAwake)
        b.on("plays_in_background")?.let(s::setPlaysInBackground)
        b.on("one_queue")?.let(s::setOneQueue)
        b.on("anyone_plays")?.let(s::setAnyonePlays)
        b.on("ask_who")?.let(s::setAskWho)
        b.on("auto_update")?.let(s::setAutoUpdate)
        b.on("betas")?.let(s::setBetas)
        b.on("reporting")?.let(s::setBadReports)
        val vis = graph.visPrefs
        b.on("vis_info")?.let(vis::setShowInfo)
        b.on("vis_stats")?.let(vis::setShowStats)
        b.on("vis_quality_first")?.let(vis::setQualityFirst)
        vis.choose(b.texts("vis_loved"), b.texts("vis_hidden"))
    }
}
