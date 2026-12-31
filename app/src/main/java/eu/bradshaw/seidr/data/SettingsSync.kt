package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.connect.ConnectMessage
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException

/**
 * Settings that follow a person to their other devices, kept on the server in
 * their two lists ([SyncedList]; how, and who wins, is [SyncedRules]).
 *
 * The app's own settings stay where they are. This notices what changed by
 * comparing them with the copy of the lists it last saw (kept per account, with
 * changes not sent yet), so nothing that sets one has to know about it, and what's
 * set offline goes up later. The server's side arrives with the playlist listing.
 *
 * To sync something more: add it to [local] and [take] (and [list], if others may
 * see it). What's about the device (Wi-Fi only, locks) doesn't belong here, and
 * nothing secret does: an admin can read everyone's playlists. ([ConnectSecret] is worth nothing without the password.)
 *
 * The guest account has none: it's whoever's visiting, and read-only.
 */
class SettingsSync(private val graph: Graph) {
    private val settings get() = graph.settings
    private val prefs = graph.app.getSharedPreferences("synced", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val touched = MutableStateFlow(0)
    private val json = Json { ignoreUnknownKeys = true }
    private val format = MapSerializer(String.serializer(), SyncedValue.serializer())

    fun start() {
        settings.watch { touched.value++ }
        graph.scope.launch {
            changed().collectLatest {
                delay(SETTLE_MS) // someone trying out colours
                current()?.let { p -> if (unsent(p)) sync(p) }
            }
        }
        // Their devices on the same Wi-Fi hear at once; the server's copy is for the rest, and for later.
        graph.scope.launch {
            changed().collectLatest {
                delay(SOON_MS)
                current()?.let { p ->
                    val lists = lock.withLock { SyncedList.entries.associateWith { noted(p, it) } }
                    val (who, was) = told ?: (null to null)
                    told = p.id to lists
                    // Nothing new to say on starting, or on someone else arriving.
                    if (who == p.id && was != lists) graph.connect.tellMine(ConnectMessage.Synced(
                        lists.filterValues { it.isNotEmpty() }.map { (l, set) -> l.title to SyncedRules.encode(SyncedComment(SyncedDoc(set = set))) }.toMap(),
                    ))
                }
            }
        }
        // Another device's change comes in with the listing, whatever asked for that.
        graph.scope.launch {
            graph.library.allPlaylists.collect { all ->
                val p = current() ?: return@collect
                val mine = all.orEmpty().filter { SyncedList.isOne(it.name) && it.owner != null && it.ownedBy(p.username) }
                if (mine.isNotEmpty()) lock.withLock { for (pl in mine) hear(p, SyncedList.of(pl.name)!!, pl.comment) }
            }
        }
        graph.scope.launch {
            graph.status.online.drop(1).collect { online -> if (online) current()?.let { p -> if (unsent(p)) sync(p) } }
        }
    }

    /** Something synced may have been changed here. */
    private fun changed() = combine(listOf(touched, graph.stockStars.stars, graph.wrappedSeen.years, settings.themeHere, graph.playlistPlays.lastPlayed, graph.featured.said)) { }

    /** What this person's devices nearby last heard from here, or said: no need to tell them that again. */
    @Volatile private var told: Pair<String, Map<SyncedList, Map<String, SyncedValue>>>? = null

    /** From another device of the account in use, over the Wi-Fi: [lists] as their comments would be, by title. */
    suspend fun heardDirectly(lists: Map<String, String>) {
        val p = current() ?: return
        lock.withLock {
            val now = SyncedList.entries.associateWith { l ->
                val comment = lists[l.title]?.takeUnless { SyncedRules.tooNew(SyncedRules.parse(it)) } ?: return@associateWith noted(p, l)
                // The other one is telling the server, unless there's more to say than it knows.
                hear(p, l, comment).also { both -> if (both == SyncedRules.read(l, comment)) sent(p, l, both) }
            }
            told = p.id to now
        }
    }

    private fun current(): Profile? = settings.active.value?.takeIf { !it.guest }
    private val Profile.user: String get() = userKey

    // --- What's synced -----------------------------------------------------------

    private fun list(name: String) = if (name == SyncedRules.THEME || name == SyncedRules.PICTURE || FeaturedRules.isPublic(name)) SyncedList.PROFILE else SyncedList.SETTINGS

    /** This device has a say in [name]. Not in a colour that's only its own, or the picture (`Avatars` says), or what a newer version added. */
    private fun ours(p: Profile, l: SyncedList): (String) -> Boolean = { name ->
        list(name) == l && when {
            name == SyncedRules.THEME -> !settings.themeHere(p.user)
            name == SyncedRules.PLAYED || name.startsWith(STAR) || name.startsWith(WRAPPED) || FeaturedRules.isOne(name) -> true
            else -> settings.syncs(name)
        }
    }

    /** What [p] has chosen, as it is on this device. */
    private fun local(p: Profile): Map<String, JsonElement> = buildMap {
        putAll(settings.chosen(p.user))
        for ((stock, at) in graph.stockStars.read(p.user)) put("$STAR$stock", JsonPrimitive(at))
        for (y in graph.wrappedSeen.read(p.user)) put("$WRAPPED$y", JsonPrimitive(true))
        putAll(graph.featured.read(p.user))
        graph.playlistPlays.read(p.user).takeIf { it.isNotEmpty() }?.let { put(SyncedRules.PLAYED, SyncedRules.plays(it)) }
    }

    private fun take(p: Profile, changes: Map<String, JsonElement?>) {
        settings.choose(p.user, changes.filterKeys(settings::syncs))
        val stars = changes.filterKeys { it.startsWith(STAR) }
        if (stars.isNotEmpty()) graph.stockStars.take(p.user, stars.entries.associate { (k, v) -> k.removePrefix(STAR) to (v as? JsonPrimitive)?.contentOrNull })
        val years = changes.filterValues { it != null }.keys.filter { it.startsWith(WRAPPED) }.mapNotNull { it.removePrefix(WRAPPED).toIntOrNull() }
        if (years.isNotEmpty()) graph.wrappedSeen.take(p.user, years.toSet())
        val featured = changes.filterKeys(FeaturedRules::isOne)
        if (featured.isNotEmpty()) graph.featured.take(p.user, featured)
        changes[SyncedRules.PLAYED]?.let { graph.playlistPlays.take(p.user, SyncedRules.plays(it)) }
    }

    // --- This device's copy of the lists --------------------------------------------

    private fun key(p: Profile, l: SyncedList) = "${p.id}/${l.name}"

    private fun known(p: Profile, l: SyncedList): Map<String, SyncedValue>? =
        prefs.getString(key(p, l), null)?.let { runCatching { json.decodeFromString(format, it) }.getOrNull() }

    private fun keep(p: Profile, l: SyncedList, set: Map<String, SyncedValue>) {
        // Signed out meanwhile: it's nobody's now.
        if (settings.profile(p.id) == null) return
        prefs.edit { putString(key(p, l), json.encodeToString(format, set)) }
        if (l == SyncedList.SETTINGS) secretChanges.value = ConnectSecret.read(set).hashCode()
    }

    // --- What their devices know each other by (ConnectSecret) ---------------------------

    /** Changes when [secret] may have. */
    val secretChanges = MutableStateFlow(0)

    /** [p]'s, as the server had it when last asked. */
    fun secret(p: Profile): OwnSecret = ConnectSecret.of(p.guest, known(p, SyncedList.SETTINGS).orEmpty(), cantAt(p) > 0)

    private fun cantKey(p: Profile) = "${p.id}/connect/cant"
    /** When the server first wouldn't have it without saying why. */
    private fun vagueKey(p: Profile) = "${p.id}/connect/vague"
    /** When the server last lost the one it was given; 1: it wouldn't have it, so it's as well to ask each time; 0: neither. */
    private fun cantAt(p: Profile) = prefs.getLong(cantKey(p), 0)
    private fun cant(p: Profile, at: Long) {
        Log.i(TAG, "this server can't keep Connect's secret")
        if (settings.profile(p.id) == null) return
        prefs.edit { putLong(cantKey(p), at) }
        secretChanges.value = -1
    }

    /** The copy, with what's been changed here since: the changes get their time now, so a later one elsewhere still wins. */
    private fun noted(p: Profile, l: SyncedList): Map<String, SyncedValue> {
        val known = known(p, l)
        // An older version kept these without using them: they're theirs, not something taken back here.
        if (graph.featured.isNew(p.user)) graph.featured.take(p.user, SyncedList.entries.flatMap { known(p, it).orEmpty().entries }
            .filter { (k, v) -> FeaturedRules.isOne(k) && v.value != JsonNull }.associate { (k, v) -> k to v.value })
        val at = System.currentTimeMillis()
        val chosen = SyncedRules.note(known.orEmpty(), local(p), ours(p, l), at, firstTime = known == null)
        val now = if (l == SyncedList.PROFILE) DeviceKeys.put(chosen, graph.connect.deviceId, graph.connect.fingerprint, at) else chosen
        if (now != known) keep(p, l, now)
        return now
    }

    private fun sentKey(p: Profile, l: SyncedList) = "${key(p, l)}/sent"
    private fun sent(p: Profile, l: SyncedList, set: Map<String, SyncedValue>) = prefs.edit { putInt(sentKey(p, l), set.hashCode()) }

    /** Something here isn't on the server yet. */
    private suspend fun unsent(p: Profile): Boolean = lock.withLock {
        secret(p) == OwnSecret.Unknown || SyncedList.entries.any { l -> noted(p, l).let { it.isNotEmpty() && it.hashCode() != prefs.getInt(sentKey(p, l), 0) } }
    }

    /** The server's [comment] for [l]: takes what's newer there. Returns the two together. Call under [lock]. */
    private fun hear(p: Profile, l: SyncedList, comment: String?): Map<String, SyncedValue> {
        val both = SyncedRules.merge(SyncedRules.read(l, comment), noted(p, l))
        keep(p, l, both)
        val changes = SyncedRules.changes(local(p), both, ours(p, l))
        if (changes.isNotEmpty()) {
            Log.i(TAG, "from another device: ${changes.keys}")
            take(p, changes)
        }
        return both
    }

    // --- The server's ----------------------------------------------------------------

    /** Brings [p]'s settings, here and on the server, together. Never throws; what couldn't be sent waits for the next time. */
    suspend fun sync(p: Profile) {
        if (p.guest) return
        try {
            withContext(Dispatchers.IO) { lock.withLock { exchange(p) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't sync settings: $e")
        }
    }

    private suspend fun exchange(p: Profile) {
        val api = graph.client.strictFor(p.config)
        val all = api.getPlaylists().ok().playlists?.playlist.orEmpty()
        var failed: Exception? = null
        for (l in SyncedList.entries) try {
            val found = find(all, p, l)
            // Two devices may each have made one: they're put together in the oldest.
            for (extra in found.drop(1)) {
                if (SyncedRules.tooNew(SyncedRules.parse(extra.comment))) return
                // A profile list can be the one with the picture, so those stay.
                hear(p, l, extra.comment)
            }
            write(api, p, l, found.firstOrNull())
            if (l == SyncedList.SETTINGS) for (extra in found.drop(1)) api.deletePlaylist(extra.id).ok()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One the server won't have mustn't keep the other from being tried: there's Connect's secret in it.
            failed = failed ?: e
        }
        failed?.let { throw it }
    }

    private suspend fun write(api: SubsonicApi, p: Profile, l: SyncedList, pl: Playlist?) {
        val was = SyncedRules.parse(pl?.comment)
        if (SyncedRules.tooNew(was)) { Log.i(TAG, "${l.title} is from a newer version"); return }
        val both = if (pl != null) hear(p, l, pl.comment) else noted(p, l)
        val at = System.currentTimeMillis()
        // Only here, where the server has just shown there's none: made with no signal, each device would have its own.
        // (One that loses the lists it's given isn't asked to make another every time.)
        val making = l == SyncedList.SETTINGS && ConnectSecret.read(both) == null && (pl != null || at - cantAt(p) !in 0..CANT_MS)
        val out = if (making) ConnectSecret.make(both, at) else both
        if (out.isEmpty()) return
        // Nothing to say, and (for a profile list from before there were settings) it can be seen.
        if (pl != null && out == was?.now?.set && pl.public == l.public) { sent(p, l, out); return }
        val id = try {
            val id = pl?.id ?: api.createPlaylist(l.title, emptyList()).ok().playlist?.id ?: throw IOException("no id")
            api.updatePlaylist(id, comment = SyncedRules.encode(SyncedRules.next(was, out, at)), public = l.public).ok()
            id
        } catch (e: Exception) {
            if (making) {
                val before = prefs.getLong(vagueKey(p), 0).takeIf { it in 1..at }
                if (ConnectSecret.refused(e, before, at)) cant(p, 1)
                else if (ConnectSecret.vague(e) && before == null) prefs.edit { putLong(vagueKey(p), at) }
            }
            throw e
        }
        if (making) prefs.edit { remove(vagueKey(p)) }
        sent(p, l, out)
        if (making) {
            // Used only once it's been seen there: another device may have made one in the same moment, or the server dropped it.
            if (ConnectSecret.read(hear(p, l, api.getPlaylist(id).ok().playlist?.comment)) == null) cant(p, at)
        }
        Log.i(TAG, "${l.title} updated")
        HiddenLists.ring(api, id)
    }

    private fun find(all: List<Playlist>, p: Profile, l: SyncedList) =
        all.filter { SyncedList.of(it.name) == l && it.owner != null && it.ownedBy(p.username) }.sortedBy { it.created.orEmpty() }

    /** [p]'s picture changed (or went): says so in their profile. Throws [IOException] if the server can't be told. */
    suspend fun setPicture(p: Profile, has: Boolean): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val api = graph.client.strictFor(p.config)
            val pl = find(api.getPlaylists().ok().playlists?.playlist.orEmpty(), p, SyncedList.PROFILE).firstOrNull()
            val have = if (pl != null) hear(p, SyncedList.PROFILE, pl.comment) else noted(p, SyncedList.PROFILE)
            val at = maxOf(System.currentTimeMillis(), (have[SyncedRules.PICTURE]?.at ?: 0) + 1)
            keep(p, SyncedList.PROFILE, have + (SyncedRules.PICTURE to SyncedValue(JsonPrimitive(has), at)))
            write(api, p, SyncedList.PROFILE, pl)
        }
    }

    /** A colour only for this device, or ([here] off) back to the one [p] has everywhere, if there is one. */
    fun setThemeHere(p: Profile, here: Boolean) {
        graph.scope.launch {
            lock.withLock {
                noted(p, SyncedList.PROFILE) // while it still counts
                if (!here) known(p, SyncedList.PROFILE)?.get(SyncedRules.THEME)?.let { v ->
                    settings.choose(p.user, mapOf(SyncedRules.THEME to (v.value as? JsonPrimitive)?.takeIf { it.isString }))
                }
                settings.setThemeHere(p.user, here)
            }
        }
    }

    /** [p]'s, for a file. What's still the default is in it too, so that restoring goes back to that. */
    suspend fun toKeep(p: Profile): Map<String, SyncedValue> = lock.withLock {
        settings.syncedNames.associateWith { SyncedValue() } + SyncedList.entries.flatMap { noted(p, it).entries }.associate { it.key to it.value }
    }

    /**
     * [changes], from a file, are [p]'s choices now: they go to their other devices as any would.
     * [colour] is one only for this device; [JsonNull]: it had none of its own. Null: that isn't said.
     */
    suspend fun restore(p: Profile, changes: Map<String, JsonElement?>, colour: JsonElement?) {
        lock.withLock {
            noted(p, SyncedList.PROFILE) // so what an older version kept isn't written over
            if (colour == JsonNull) settings.setThemeHere(p.user, false)
            take(p, if (settings.themeHere(p.user)) changes - SyncedRules.THEME else changes)
            (colour as? JsonPrimitive)?.takeIf { it.isString }?.let {
                // The one for everywhere counts first.
                noted(p, SyncedList.PROFILE)
                settings.setThemeHere(p.user, true)
                settings.choose(p.user, mapOf(SyncedRules.THEME to it))
            }
        }
        touched.value++
    }

    /** The key of one of the devices of whoever's using this one, by its Connect id. */
    fun deviceKey(id: String): String? =
        current()?.let { p -> known(p, SyncedList.PROFILE) }?.let { DeviceKeys.read(it, System.currentTimeMillis())[id] }

    /** [p] is signing out: this device is no longer one of theirs. If the server can't be told, that lapses by itself. */
    suspend fun takeBackDevice(p: Profile) {
        if (p.guest) return
        try {
            withContext(Dispatchers.IO) {
                lock.withLock {
                    val api = graph.client.strictFor(p.config)
                    for (pl in find(api.getPlaylists().ok().playlists?.playlist.orEmpty(), p, SyncedList.PROFILE)) {
                        val was = SyncedRules.parse(pl.comment)
                        if (was == null || SyncedRules.tooNew(was)) continue
                        val at = System.currentTimeMillis()
                        val next = DeviceKeys.takeBack(was.now.set, graph.connect.deviceId, at) ?: continue
                        api.updatePlaylist(pl.id, comment = SyncedRules.encode(SyncedRules.next(was, next, at))).ok()
                        HiddenLists.ring(api, pl.id)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't take this device back: $e")
        }
    }

    /** [p] signed out of this device. */
    fun forget(p: Profile) = prefs.edit { for (l in SyncedList.entries) { remove(key(p, l)); remove(sentKey(p, l)) }; remove(cantKey(p)); remove(vagueKey(p)) }

    private companion object {
        const val TAG = "SettingsSync"
        const val SETTLE_MS = 1_500L
        const val SOON_MS = 300L
        const val CANT_MS = 24 * 60 * 60_000L
        /** Then a built-in playlist's `Stock.key`. */
        const val STAR = "star."
        /** Followed by the year of a Wrapped! that's been watched. */
        const val WRAPPED = "wrapped."
    }
}
