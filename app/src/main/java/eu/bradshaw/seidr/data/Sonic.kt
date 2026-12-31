package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Artist
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What's made of the server's answers. They're used as they come: never shuffled, sampled or mixed with one another. */
object SonicRules {
    const val EXTENSION = "sonicSimilarity"
    /** How many songs a radio is. A kid's asks for more, as most won't be approved. */
    const val RADIO = 50
    const val RADIO_KID = 200
    /** How many songs a journey is at most, both ends included. */
    const val JOURNEY = 25

    /** [from], then what sounds like it, in the server's order. Empty if there's nothing but [from]. */
    fun radio(from: Song, similar: List<Song>): List<Song> {
        val rest = similar.filter { it.id != from.id && !it.locked }.distinctBy { it.id }.take(RADIO - 1)
        return if (rest.isEmpty()) emptyList() else listOf(from) + rest
    }

    /** The way the server found, or nothing if there's none between its two ends. */
    fun journey(path: List<Song>): List<Song> = path.filter { !it.locked }.distinctBy { it.id }.let { if (it.size > 2) it else emptyList() }

    /** Navidrome can name an artist twice. */
    fun artists(of: String, similar: List<Artist>): List<Artist> = similar.filter { it.id.isNotEmpty() && it.id != of }.distinctBy { it.id }
}

/**
 * Whether the server can say which songs sound alike (OpenSubsonic's `sonicSimilarity`:
 * Navidrome with a plugin for it, such as AudioMuse-AI's). Song radio and journeys are only offered then.
 */
class Sonic(
    private val login: Flow<ServerConfig?>,
    private val now: () -> ServerConfig?,
    returns: Flow<Int>,
    private val api: (ServerConfig) -> SubsonicApi,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private var asked: Pair<ServerConfig, Long>? = null
    private var asking: Job? = null

    init {
        scope.launch {
            var last: ServerConfig? = null
            combine(login, returns) { l, _ -> l }.collect { l ->
                if (l != last) { last = l; _on.value = false }
                ask(l)
            }
        }
    }

    /** Asks again if it's been a while: a plugin can be put in or taken out at any time. */
    fun look() {
        val l = now() ?: return
        val before = synchronized(this) { asked }
        if (before == null || before.first != l || clock() - before.second >= AGAIN_MS) ask(l)
    }

    private fun ask(l: ServerConfig?): Unit = synchronized(this) {
        asking?.cancel()
        asked = l?.let { it to clock() }
        asking = l?.let {
            scope.launch {
                try {
                    val has = api(l).getOpenSubsonicExtensions().ok().openSubsonicExtensions.any { it.name == SonicRules.EXTENSION }
                    if (now() == l) _on.value = has
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Out of reach, or a server without that call: as it was. It's asked again when the server's back.
                }
            }
        }
    }

    private companion object { const val AGAIN_MS = 10 * 60_000L }
}
