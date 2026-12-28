package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.share.ShareRules
import kotlinx.coroutines.CancellationException

/**
 * Playlists that carry Seiðr's own messages between devices (who's listening,
 * settings, shared queues), not music: never shown, kept in history or synced.
 */
object HiddenLists {
    fun isOne(name: String) = ListeningRules.isStatusList(name) || SyncedList.isOne(name) || ShareRules.isShareList(name)

    /**
     * Whether signing in as [user] would be what first puts these on the server, whose playlists are [all]: they're told
     * before it does, since every other app shows them.
     */
    fun newTo(all: List<Playlist>, user: String) = all.none { isOne(it.name) && it.ownedBy(user) }

    /**
     * Makes the server name [list], which has just been written, to every open app
     * ([LiveEvents]), so they look now rather than at their next poll. Navidrome says
     * nothing when a playlist is edited or renamed, but it does when one is rated, and
     * taking off a rating that isn't there changes nothing. Never throws: they'd find
     * out anyway, only later.
     */
    suspend fun ring(api: SubsonicApi, list: String) {
        try {
            api.setRating(list, 0).ok()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("HiddenLists", "couldn't ring: $e")
        }
    }
}
