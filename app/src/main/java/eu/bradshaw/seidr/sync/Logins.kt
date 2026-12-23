package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.Kids
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.Settings
import eu.bradshaw.seidr.data.StockSource
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.OfflineDao
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Sync for each account signed in here, as that account. Every engine talks to
 * the server with its own login, never "whoever is in use": a switch part-way
 * through a pass must not have one person's downloads judged by what another
 * person can see. They share files, so they share one [lock].
 */
class Logins(
    private val settings: Settings,
    private val client: SubsonicClient,
    private val kids: () -> Kids,
    private val dao: OfflineDao,
    private val files: MusicFiles,
    private val protectedIds: () -> Set<String>,
    private val stock: StockSource,
    /** Replays an account's waiting edits ([PlaylistEditor.replayPending]). */
    private val replayEdits: suspend (Profile) -> Unit,
) {
    val lock = Mutex()
    private val engines = ConcurrentHashMap<String, SyncEngine>()

    /** The login [id] has now (its password may have changed since). Throws once it's signed out. */
    private fun login(id: String) = (settings.profile(id) ?: throw IOException("signed out")).config

    fun engine(p: Profile): SyncEngine = engines.getOrPut(p.id) {
        SyncEngine(
            server = SubsonicSyncServer({ s, allowed -> stock.open(login(p.id)).songs(s, allowed?.let { a -> { id -> id in a } }) }) {
                client.strictFor(login(p.id))
            },
            store = RoomSyncStore(dao, p.id, p.pool),
            files = files.deleter(p.pool),
            protectedIds = protectedIds,
            gate = {
                // Kid mode: only approved songs download, by lists fetched fresh for this pass.
                val c = login(p.id)
                if (!c.isKid) null
                else (kids().refreshFor(c) ?: throw IOException("not a kid's login")).let { r ->
                    TrackGate(r.lists.approved.map { it.id }.toSet())
                }
            },
            lock = lock,
        )
    }

    /**
     * Drops what accounts no longer signed in here had downloaded, and the files
     * that leaves unwanted. (Rows with no owner wait for the next sign-in: `adopt`.)
     */
    suspend fun letGo() {
        val gone = lock.withLock {
            val here = settings.profiles.value.mapTo(HashSet()) { it.id }
            dao.owners().filter { it.isNotEmpty() && it !in here && settings.signedOut(it) }.onEach { dao.deleteOwner(it) }
        }
        gone.mapTo(HashSet()) { it.substringBefore('|') }.forEach { sweep(it) }
    }

    /** Deletes [pool]'s files that nobody wants. Fetches nothing. */
    suspend fun sweep(pool: String) {
        // No login of its own: the file pass only looks at everyone's claims.
        SyncEngine(SubsonicSyncServer { throw IOException("sweeping") }, RoomSyncStore(dao, "", pool), files.deleter(pool), protectedIds, lock = lock).sweep()
    }

    /** One of [owners] who is signed in here, the account in use if it's among them. */
    fun oneOf(owners: List<String>): Profile? {
        val here = settings.profiles.value.filter { it.id in owners }
        return here.find { it.id == settings.active.value?.id } ?: here.firstOrNull()
    }

    /** Sends [p]'s waiting edits and plays, as [p]. */
    suspend fun catchUp(p: Profile) {
        replayEdits(p)
        val api = client.strictFor(login(p.id))
        for (s in dao.scrobbles(p.id)) {
            try {
                api.scrobble(s.songId, s.time, true).ok()
                dao.deleteScrobble(s.id)
            } catch (e: IOException) {
                // Turned down for good goes; out of reach, or a login that needs putting right, waits.
                if (e !is eu.bradshaw.seidr.data.api.SubsonicException || e.code in 40..50) return
                dao.deleteScrobble(s.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                dao.deleteScrobble(s.id)
            }
        }
    }

    fun forget(id: String) { engines.remove(id) }
}
