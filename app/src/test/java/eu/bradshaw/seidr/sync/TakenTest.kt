package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.TinyServer
import eu.bradshaw.seidr.TinyServer.Companion.no
import eu.bradshaw.seidr.TinyServer.Companion.ok
import eu.bradshaw.seidr.data.FolderRules
import eu.bradshaw.seidr.data.FolderTree
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.PendingEdit
import eu.bradshaw.seidr.data.db.SourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

private val LOVED = rules("""{"all":[{"is":{"loved":true}}]}""")
private val UNLOVED = rules("""{"all":[{"is":{"loved":false}}]}""")
private fun rules(text: String) = Json.parseToJsonElement(text).jsonObject

/**
 * What's noted of the changes made here ([Taken]), against a server that works folders out some seconds late. "d" is a folder
 * of the folder "90" and "pop", and "alt" is in "90".
 */
private class Desk(dir: File, val scope: CoroutineScope, val random: Random = Random(1), patienceMs: Long = 15_000, pauseMs: Long = 1, hadMs: Long = 3_000) : AutoCloseable {
    class Pl(var songs: List<String> = emptyList(), var rules: JsonObject? = null)

    val lists = linkedMapOf<String, Pl>()
    var music = setOf("a", "b", "c", "x", "y", "z")
    var loved = setOf<String>()
    /** Hangs up, or does as it's asked first and then hangs up. */
    @Volatile var away = false
    @Volatile var mute = false
    @Volatile var clock = 1_000_000_000_000L
    /** Once this has been read, another device takes its first song out: before whatever's asked next, or after if that writes it. */
    var meanwhile: String? = null
    private var read = false
    /** Replies take up to so long, some more than others; and one playlist's this long. */
    @Volatile var slackMs = 0L
    @Volatile var slow: Pair<String, Long>? = null
    /** What's been asked, and of which playlist. */
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** What each playlist had, when the app last saw it. */
    var seen = emptyMap<String, List<String>>()
    fun look() { seen = lists.keys.associateWith { nowIn(it).toList() } }
    private val worked = HashMap<String, Pair<Long, JsonObject?>>()
    /** By source: what requests took out of it, and none has put back. */
    val took = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    private var made = 0

    init {
        for (id in listOf("alt", "pop", "gym")) lists[id] = Pl()
        lists["90"] = Pl(rules = FolderRules.of(listOf("alt")))
        lists["d"] = Pl(rules = FolderRules.of(listOf("90", "pop")))
    }

    /** What's in it really, however late the server is to say so. */
    fun nowIn(id: String): Set<String> {
        val l = lists[id] ?: return emptySet()
        val rules = l.rules ?: return l.songs.toSet()
        return when (rules) { LOVED -> loved; UNLOVED -> music - loved; else -> FolderRules.children(rules)!!.flatMap(::nowIn).toSet() }
    }
    fun allNow() = lists.keys.associate { PlaylistEditor.sourceId(it) to nowIn(it) } + (SourceType.STARRED_ID to loved)

    private fun workOut(id: String) {
        val l = lists[id] ?: return
        val rules = l.rules ?: return
        if (worked[id]?.let { (at, by) -> by == rules && clock - at < 5_000 } == true) return
        val inside = if (rules == LOVED || rules == UNLOVED) null else FolderRules.children(rules)
        inside?.forEach(::workOut)
        l.songs = (inside?.flatMap { lists[it]?.songs.orEmpty() }?.toSet() ?: nowIn(id)).toList()
        worked[id] = clock to rules
    }

    /** Does [change] on the server, and keeps what it took. */
    @Synchronized private fun <T> does(what: String = "", id: String = "", change: () -> T): T {
        if (away) throw IOException("away")
        if (what.isNotEmpty()) asked += "$what $id".trim()
        val other = meanwhile.takeIf { read }
        if (other == null) return doing(change).also { read = what == "getPlaylist" && id == meanwhile }
        meanwhile = null; read = false
        fun theirs() = lists.getValue(other).let { it.songs = it.songs.drop(1) }
        val late = what == "updatePlaylist" && id == other
        if (!late) theirs()
        return doing(change).also { if (late) theirs() }
    }

    private fun <T> doing(change: () -> T): T {
        val before = allNow()
        val said = change()
        val now = allNow()
        for ((s, had) in before) took[s] = took[s].orEmpty() + had - now[s].orEmpty()
        if (mute) throw IOException("hung up")
        return said
    }

    val server = TinyServer { call, params ->
        fun one(name: String) = params[name]?.first().orEmpty()
        val id = one("playlistId").ifEmpty { one("id") }
        if (slackMs > 0) Thread.sleep((System.nanoTime() / 1000) % slackMs)
        slow?.let { (p, ms) -> if (call == "getPlaylist" && id == p) Thread.sleep(ms) }
        try {
            does(call, id) {
                val l = lists[id]
                when (call) {
                    "getPlaylist" -> if (l == null) no(70) else {
                        workOut(one("id"))
                        ok(""""playlist":{"id":"${one("id")}","name":"n","songCount":${l.songs.size},"entry":[${l.songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }}]}""")
                    }
                    "updatePlaylist" -> if (l == null) no(70) else {
                        val out = params["songIndexToRemove"].orEmpty().map { it.toInt() }
                        l.songs = l.songs.filterIndexed { i, _ -> i !in out } + params["songIdToAdd"].orEmpty().filter { it in music }
                        ok()
                    }
                    "deletePlaylist" -> if (lists.remove(one("id")) == null) no(70) else ok()
                    "createPlaylist" -> {
                        val id = one("playlistId").ifEmpty { "new${++made}" }
                        lists.getOrPut(id) { Pl() }.songs = params["songId"].orEmpty().filter { it in music }
                        ok(""""playlist":{"id":"$id","name":"n"}""")
                    }
                    "star" -> { loved = loved + params["id"].orEmpty().filter { it in music }; ok() }
                    "unstar" -> { loved = loved - params["id"].orEmpty().toSet(); ok() }
                    else -> ok()
                }
            }
        } catch (_: IOException) { null }
    }
    private val client = server.client()

    val queue = object : EditQueue {
        val list = mutableListOf<PendingEdit>()
        var next = 1L
        override suspend fun insertEdit(edit: PendingEdit) { list += edit.copy(id = next++) }
        override suspend fun edits() = list.toList()
        override suspend fun noteEdit(id: Long, before: Int) { list.replaceAll { if (it.id == id) it.copy(before = before) else it } }
        override suspend fun deleteEdit(id: Long) { list.removeAll { it.id == id } }
    }
    val losses = LossStore(dir)
    val store = FakeStore()
    val taken = Taken(losses, "me", scope, { client.strict }, { store.sources.keys.toList() }, { delay(slackMs / 2); does("rules") { lists.mapValues { it.value.rules } } },
        mayBeRuled = { lists[it]?.rules != null }, seen = { seen }, now = { clock }, pauseMs = pauseMs, patienceMs = patienceMs, hadMs = hadMs)
    val editor = PlaylistEditor({ client.strict }, queue, taking = taken) {}

    fun follow(vararg ids: String) = ids.forEach { store.sources[PlaylistEditor.sourceId(it)] = OfflineSource(PlaylistEditor.sourceId(it), SourceType.PLAYLIST, it, it) }
    fun noted(source: String) = losses.of("me").byHand(source, clock)
    fun notedOf(id: String) = noted(PlaylistEditor.sourceId(id)).sorted().joinToString("")

    // As `Folders` and `SmartPlaylists` do it: those need a Context.

    private suspend fun write(id: String, change: PlaylistChange.Rules) = taken.around(id, change) { does("setRules", id) { lists[id]?.rules = change.now } }
    suspend fun setRules(id: String, rules: JsonObject) {
        val had = taken.songsBefore(id)
        delay(slackMs)
        val was = does("getRules", id) { lists[id]?.rules } ?: throw IOException("no rules")
        write(id, PlaylistChange.Rules(was, rules, had))
    }
    private suspend fun change(id: String, edit: (JsonObject) -> JsonObject) {
        val was = does("getRules", id) { lists[id]?.rules } ?: throw IOException("no rules")
        edit(was).let { if (it != was) write(id, PlaylistChange.Rules(was, it)) }
    }
    fun tree() = FolderTree(
        lists.map { (id, l) -> Playlist(id = id, name = id, comment = FolderRules.MARK, owner = "me", readonly = l.rules != null) },
        lists.filterValues { it.rules != null && it.rules != LOVED && it.rules != UNLOVED }.mapValues { FolderRules.children(it.value.rules!!)!! },
    )
    suspend fun move(id: String, folder: String?) {
        val t = tree()
        if (folder != null) { if (!t.canMove(id, folder)) return; change(folder) { FolderRules.add(it, id) } }
        take(t, id, folder)
    }
    suspend fun take(t: FolderTree, id: String, to: String?, holders: List<String> = t.holders(id)) {
        for (holder in holders - setOfNotNull(to)) {
            val gone = t.emptied(id, holder, to)
            val left = if (gone.isEmpty()) holder else t.parent(gone.last())
            if (left != null) change(left) { FolderRules.remove(it, gone.lastOrNull() ?: id) }
            for (f in gone.reversed()) editor.delete(f)
        }
    }
    suspend fun delete(id: String) {
        val t = tree()
        if (editor.delete(id) == EditResult.Applied) take(tree(), id, null, t.holders(id).filter(tree()::isFolder))
    }
    suspend fun deleteFolder(id: String) {
        val t = tree()
        t.parent(id)?.let { above -> change(above) { FolderRules.replace(it, id, t.children(id)) } }
        editor.delete(id)
    }
    suspend fun newFolder(ids: List<String>, folder: String?) {
        val id = "folder${++made}"
        does { lists[id] = Pl(rules = FolderRules.of(ids)) }
        if (folder != null) change(folder) { FolderRules.add(it, id) }
        ids.forEach { move(it, id) }
    }
    suspend fun heart(song: String, on: Boolean) = taken.heart(song, on) { client.strict.let { if (on) it.star(song) else it.unstar(song) }.ok() }

    // A pass, and a server that loses its music.

    private val engine = SyncEngine(object : SyncServer {
        private fun tracks(ids: Collection<String>) = ids.map { track(it) }
        override suspend fun playlistListing() = delay(slackMs / 2).let { does { lists.map { (id, l) -> PlaylistInfo(id, id, "${l.songs.hashCode()}", l.songs.size, null) } } }
        override suspend fun playlist(id: String) = delay(slackMs / 4).let {
            does {
                workOut(id)
                val l = lists[id] ?: throw GoneException(id)
                PlaylistFetch(tracks(l.songs), l.songs.size, "${l.songs.hashCode()}", id)
            }
        }
        override suspend fun album(id: String) = throw GoneException(id)
        override suspend fun starredSongs() = does { tracks(loved) }
        override suspend fun stock(key: String, allowed: Set<String>?) = throw IOException("no plays")
    }, store, FakeFiles(), now = { clock }, gate = { null }, losses = losses.of("me"), beforeJudging = taken::settled)

    suspend fun pass() { engine.sync(store.sources.keys.toSet()); store.completeAll() }
    fun here() = store.downloads.filterValues { it.state == DownloadState.DONE }.keys.toSet()
    @Synchronized fun lose(songs: Set<String>) {
        music = music - songs
        loved = loved - songs
        lists.values.filter { it.rules == null }.forEach { l -> l.songs = l.songs.filter { it !in songs } }
    }
    fun <T> pick(all: Collection<T>): T? = all.randomOrNull(random)
    fun <T> some(all: Collection<T>, most: Int) = all.shuffled(random).take(1 + random.nextInt(most))
    override fun close() = server.close()
}

class TakenTest {
    @get:Rule val folder = TemporaryFolder()

    private fun desk(alt: String, pop: String, patienceMs: Long = 15_000, pauseMs: Long = 1, hadMs: Long = 3_000, test: suspend Desk.() -> Unit) = runBlocking {
        Desk(folder.newFolder(), this, patienceMs = patienceMs, pauseMs = pauseMs, hadMs = hadMs).use { d ->
            d.lists.getValue("alt").songs = alt.map(Char::toString)
            d.lists.getValue("pop").songs = pop.map(Char::toString)
            d.follow("d", "90", "alt")
            d.look()
            d.test()
        }
    }

    // One after another, as the person sees them.
    private suspend fun Desk.settledOf(id: String): String { taken.settled(); return notedOf(id) }

    /** Places in a playlist are only good till somebody else changes it. */
    @Test fun `nothing is asked between an edit's reading a playlist and its writing it`() = desk("abc", "bcx", pauseMs = 200) {
        suspend fun straight(id: String, read: String, write: String, times: Int = 1, edit: suspend () -> Unit) {
            taken.settled()
            asked.clear()
            edit()
            // Nor may the person wait for any of it.
            val by = asked.toList()
            val writes = by.indices.filter { by[it] == "$write $id" }
            assertEquals("$by", times, writes.size)
            assertTrue("$by", writes.all { it > 0 && by[it - 1] == "$read $id" })
            assertEquals("$by", writes.last(), by.lastIndex)
        }
        straight("alt", "getPlaylist", "updatePlaylist") { editor.remove("alt", "b", 1) }
        straight("alt", "getPlaylist", "updatePlaylist") { editor.undoAdd("alt", listOf("c")) }
        straight("pop", "getPlaylist", "createPlaylist") { editor.reorder("pop", listOf("b", "c", "x"), listOf("x", "b", "c")) }
        straight("90", "getRules", "setRules") { move("gym", "90") }
        // Deleting reads nothing at all.
        taken.settled(); asked.clear()
        editor.delete("gym")
        assertEquals(listOf("deletePlaylist gym"), asked.toList())
        // Several made with the server away, and sent once it's back.
        taken.settled()
        away = true
        for ((list, song) in listOf("pop" to "x", "pop" to "b")) assertEquals(EditResult.Queued, editor.remove(list, song, 0))
        away = false
        straight("pop", "getPlaylist", "updatePlaylist", 2) { editor.replayPending() }
        assertEquals(listOf("c"), lists.getValue("pop").songs)
    }

    @Test fun `another device can change the playlist meanwhile, and the right song goes`() = desk("abcd", "bcx") {
        meanwhile = "alt"
        editor.remove("alt", "c", 2)
        taken.settled()
        assertNull(meanwhile)
        assertEquals(listOf("b", "d"), lists.getValue("alt").songs)
    }

    /** Sixty songs downloaded by way of "d", all but one of them only in "alt". */
    private fun sixty(patienceMs: Long, slowMs: Long, test: suspend Desk.() -> Unit) = desk("", "", patienceMs) {
        music = (0 until 60).map { "s$it" }.toSet()
        lists.getValue("alt").songs = music.toList()
        lists.getValue("pop").songs = listOf("s0")
        store.sources.clear()
        follow("d")
        look()
        pass()
        assertEquals(60, here().size)
        slow = "pop" to slowMs
        editor.delete("alt")
        assertEquals("", notedOf("d"))
        clock += 11_000
        test()
    }

    @Test fun `a sync waits for what's being worked out`() = sixty(15_000, 150) {
        pass()
        assertNull(losses.held.value["me"])
        assertEquals(setOf("s0"), here())
    }

    @Test fun `one that can't wait any longer asks`() = sixty(50, 600) {
        pass()
        assertEquals(59, losses.held.value["me"]?.songs?.size)
        assertEquals(60, here().size)
    }

    /** What the server loses while it's being worked out isn't the edit's doing. */
    @Test fun `a song lost elsewhere meanwhile isn't noted`() = desk("abc", "bcx") {
        editor.delete("alt")
        lists.getValue("pop").songs = listOf("c", "x")
        assertEquals("a", settledOf("d"))
    }

    @Test fun `an app that closes before it's worked out has noted nothing`() = desk("abc", "x") {
        editor.remove("alt", "b", 1)
        assertEquals(listOf("", "", ""), listOf("alt", "90", "d").map(::notedOf))
    }

    @Test fun `of edits at once nothing's noted that's still there`() = desk("abc", "x") {
        slackMs = 20
        repeat(20) {
            lists.getValue("alt").songs = listOf("a", "b", "c")
            losses.putIn("me", null) { true }
            listOf(scope.async { editor.remove("alt", "b", 1) }, scope.async { editor.add("alt", listOf("b")) }, scope.async { editor.add("pop", listOf("b")) }).awaitAll()
            for (id in listOf("alt", "90", "d")) assertEquals(emptySet<String>(), settledOf(id).map(Char::toString).toSet().intersect(nowIn(id)))
        }
    }

    @Test fun `other rules take songs out`() = desk("abc", "") {
        lists["s"] = Desk.Pl(rules = LOVED)
        loved = setOf("x", "y")
        follow("s")
        clock += 11_000
        setRules("s", UNLOVED)
        assertEquals("xy", settledOf("s"))
    }

    // Navidrome, asked for a playlist at the moment its rules change, may answer with the old ones' songs from then on.
    @Test fun `what the old rules make is known before they're read, or done without`() {
        for (hadMs in listOf(3_000L, 100L)) desk("abc", "", hadMs = hadMs) {
            lists["s"] = Desk.Pl(rules = LOVED)
            loved = setOf("x", "y")
            follow("s")
            clock += 11_000
            slow = "s" to 400
            asked.clear()
            val began = System.nanoTime()
            setRules("s", UNLOVED)
            val ms = (System.nanoTime() - began) / 1_000_000
            slow = null
            if (hadMs > 400) assertEquals(listOf("getPlaylist s", "getRules s", "setRules s"), asked.toList().take(3))
            else assertTrue("waited $ms ms", ms < 400)
            assertEquals(if (hadMs > 400) "xy" else "", settledOf("s"))
        }
    }

    @Test fun `a playlist moved up in a downloaded folder takes nothing out of it`() {
        // Whether that empties the one it was in or not.
        for (others in listOf(listOf("alt"), listOf("alt", "gym"))) desk("abc", "x") {
            lists.getValue("90").rules = FolderRules.of(others)
            move("alt", "d")
            assertEquals(setOf("a", "b", "c", "x"), nowIn("d"))
            assertEquals("", settledOf("d"))
        }
    }

    @Test fun `a song another playlist in the folder has isn't taken out of it`() = desk("abc", "bcx") {
        editor.remove("alt", "b", 1)
        assertEquals(listOf("b", "b", ""), listOf("alt", "90", "d").map { settledOf(it) })
        delete("alt")
        assertEquals(listOf("abc", "a"), listOf("alt", "d").map { settledOf(it) })
    }

    @Test fun `a song put back isn't taken out any more`() = desk("abc", "x") {
        val all = suspend { listOf("alt", "90", "d").map { settledOf(it) } }
        editor.remove("alt", "a", 0)
        assertEquals(listOf("a", "a", "a"), all())
        editor.undoRemove("alt", "a", listOf("a", "b", "c"))
        assertEquals(listOf("", "", ""), all())
        editor.remove("alt", "b", 0)
        editor.add("alt", listOf("b"))
        assertEquals(listOf("", "", ""), all())
        // By another playlist.
        editor.remove("alt", "c", 0)
        editor.add("pop", listOf("c"))
        assertEquals(listOf("c", "c", ""), all())
        // Moved out, and in again.
        move("pop", null)
        assertEquals("cx", settledOf("d"))
        move("pop", "d")
        assertEquals("", settledOf("d"))
    }

    @Test fun `a heart puts a song back in what goes by hearts`() = desk("abc", "x") {
        losses.tookOut("me", PlaylistEditor.sourceId("d"), listOf("a", "b"), clock)
        heart("a", true)
        assertEquals("b", notedOf("d"))
        heart("a", false)
        assertEquals(setOf("a"), noted(SourceType.STARRED_ID))
        heart("a", true)
        assertEquals(emptySet<String>(), noted(SourceType.STARRED_ID))
        // Not if it never got there.
        away = true
        runCatching { heart("a", false) }
        assertEquals(emptySet<String>(), noted(SourceType.STARRED_ID))
    }

    @Test fun `any edits, and then a server that loses its music, is asked about`() {
        val seeds = 200
        val enough = (0 until seeds).toList().parallelStream().filter { seed -> runBlocking { Desk(folder.newFolder(), this, Random(seed)).use { it.run(seed) } } }.count()
        assertTrue("only $enough of $seeds had something to lose", enough * 2 >= seeds)
    }

    /** Whether there was enough to lose. */
    private suspend fun Desk.run(seed: Int): Boolean {
        // No smart playlists, and nothing cut off: then all that's taken out here is known, so nobody's asked before the loss.
        val calm = seed % 2 == 0
        music = (0 until 110).map { "s$it" }.toSet()
        loved = some(music, 80).toSet()
        for ((id, most) in listOf("alt" to 100, "pop" to 60, "gym" to 80)) lists.getValue(id).songs = some(music, most)
        if (!calm) {
            lists["s"] = Desk.Pl(rules = LOVED)
            lists.getValue("d").rules = FolderRules.of(listOf("90", "pop", "s"))
        }
        val ids = lists.keys.filter { random.nextInt(3) == 0 }.ifEmpty { listOf("gym") }
        follow(*ids.toTypedArray())
        slackMs = listOf(0L, 4L, 12L).random(random)
        if (!calm && random.nextBoolean()) store.sources[SourceType.STARRED_ID] = OfflineSource(SourceType.STARRED_ID, SourceType.STARRED, "starred", "Loved")
        look()
        pass()
        val done = mutableListOf<String>()
        var removed: Triple<String, String, List<String>>? = null
        var added: Pair<String, List<String>>? = null
        var deleted: Pair<List<String>, String?>? = null

        suspend fun edit(): String {
            val plain = lists.filterValues { it.rules == null }.keys
            val folders = tree().folders
            val list = pick(plain) ?: return "nothing"
            return when (random.nextInt(if (calm) 12 else 16)) {
                0, 1 -> some(music, 40).let { added = list to it; "add $it to $list: ${editor.add(list, it)}" }
                2, 3 -> (0..random.nextInt(4)).map {
                    val had = lists.getValue(list).songs
                    val song = pick(had) ?: return@map "nothing"
                    removed = Triple(list, song, had)
                    "remove $song from $list: ${editor.remove(list, song, had.indexOf(song))}"
                }.joinToString("; ")
                4 -> removed?.let { (l, s, b) -> removed = null; "undo removing $s from $l: ${editor.undoRemove(l, s, b)}" } ?: "nothing"
                5 -> added?.let { (l, s) -> added = null; "undo adding to $l: ${editor.undoAdd(l, s)}" } ?: "nothing"
                6 -> pick(lists.keys - folders)!!.let { l -> deleted = nowIn(l).toList() to tree().parent(l); delete(l); "delete $l" }
                7 -> deleted?.let { (s, f) -> deleted = null; val id = editor.create("n", s); if (id != null && f in folders) move(id, f); "undelete $id in $f" } ?: "nothing"
                8, 9 -> { val (l, f) = pick(lists.keys)!! to (if (random.nextInt(3) == 0) null else pick(folders)); move(l, f); "move $l to $f" }
                10 -> if (random.nextBoolean()) pick(folders)?.let { deleteFolder(it); "delete folder $it" } ?: "nothing"
                    else some(plain, 2).let { val f = pick(folders); newFolder(it, f); "folder of $it in $f" }
                11 -> { val f = pick(folders); editor.create("n", some(music, 90))?.let { move(it, f); "create $it in $f" } ?: "nothing" }
                12, 13 -> lists.filterValues { it.rules == LOVED || it.rules == UNLOVED }.keys.firstOrNull()?.let {
                    setRules(it, if (lists.getValue(it).rules == LOVED) UNLOVED else LOVED); "rules of $it"
                } ?: "nothing"
                else -> some(music, 5).map { s -> val on = s !in loved; heart(s, on); "heart $s $on" }.joinToString("; ")
            }
        }
        suspend fun tried() = try { edit() } catch (e: IOException) { "failed: $e" }

        repeat(14) { n ->
            clock += random.nextLong(4_000)
            if (random.nextInt(6) == 0) pass()
            // Not much, and nothing here had to do with it. By the next edit the server's lists show it.
            if (random.nextInt(8) == 0) { taken.settled(); lose(some(music, 2).toSet()); clock += 11_000; look() }
            if (random.nextInt(3) == 0) look()
            // Under way when the edit's made.
            val passing = if (random.nextInt(3) == 0) scope.async { pass() } else null
            if (passing != null) delay(random.nextLong(6))
            val how = random.nextInt(6)
            // What can't be asked for isn't noted, and then it does ask.
            if (how == 0 && calm) taken.settled()
            away = how == 0
            mute = !calm && how == 1
            var said = tried()
            if (away) said = "away, $said, ${tried()}"
            away = false; mute = false
            editor.replayPending()
            passing?.await()
            if (random.nextBoolean()) taken.settled()
            done += "$n: $said"
            val now = allNow()
            for (s in store.sources.keys) {
                val why = "$s (seed $seed) after\n${done.joinToString("\n")}\n"
                assertEquals("still in $why", emptySet<String>(), noted(s).intersect(now[s].orEmpty()))
                assertEquals("not taken here from $why", emptySet<String>(), noted(s) - took[s].orEmpty())
            }
        }
        // Straight after the last edit sometimes, and with all of it seen at others.
        val waits = random.nextBoolean()
        if (waits) repeat(3) { clock += 11_000; pass() }
        if (waits && calm) assertNull("asked for nothing (seed $seed)\n${done.joinToString("\n")}", losses.held.value["me"])
        taken.settled()
        val keep = some(music, 5).toSet()
        val now = allNow()
        // Those a pass hasn't seen there yet aren't its to lose.
        val lost = store.sources.keys.flatMapTo(HashSet()) { s -> store.claimsFor(s).intersect(now[s].orEmpty()) }.intersect(here()) - keep
        val before = here().size
        fun few(n: Int) = n < 50 || n * 2 <= before
        if (few(lost.size)) return false
        lose(music - keep)
        repeat(4) { clock += 11_000; pass() }
        val asked = losses.held.value["me"]?.songs.orEmpty()
        // As few as it doesn't ask about may go first, from a list that isn't late, and count towards the question.
        assertEquals("unasked (seed $seed)\n${done.joinToString("\n")}\n", emptySet<String>(), lost - asked - losses.of("me").lostSince(0))
        assertTrue("not asked (seed $seed): ${asked.size} of ${lost.size}, here $before then ${here().size}, lately ${losses.of("me").lostSince(0).size}, sources ${store.sources.keys} claims ${store.sources.keys.map { store.claimsFor(it).size }} ${losses.held.value["me"]?.answer}\n${done.takeLast(5).joinToString("\n")}", asked.isNotEmpty() && few((lost - asked).size))
        assertEquals("gone (seed $seed)", emptySet<String>(), asked.intersect(lost) - here())
        return true
    }
}
