package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.share.ShareRules

/**
 * Playlists that carry Seiðr's own messages between devices (who's listening,
 * settings, shared queues), not music: never shown, kept in history or synced.
 */
object HiddenLists {
    fun isOne(name: String) = ListeningRules.isStatusList(name) || SyncedList.isOne(name) || ShareRules.isShareList(name)
}
