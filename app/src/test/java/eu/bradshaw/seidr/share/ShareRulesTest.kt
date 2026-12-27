package eu.bradshaw.seidr.share

import androidx.media3.common.Player
import eu.bradshaw.seidr.connect.RemoteOp
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.playback.QueueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareRulesTest {
    private fun e(id: String, by: String? = null, user: Boolean = by != null) = QueueEntry("$id|1", id, id, "", "", user = user, by = by)
    private val queue = listOf(e("a"), e("b"), e("c"), e("d"))
    private val kids = setOf("jake", "holly")
    private fun ids(q: List<QueueEntry>) = q.joinToString("") { it.songId }

    @Test fun readsBackWhatItWrites() {
        val note = ShareNote(ask = Ask("s", "dev", "Luke", "fold", kidOf = "Luke", ops = listOf(
            NumberedOp(1, ShareOp.Add("a|1", listOf(e("x", "jake")))), NumberedOp(2, ShareOp.Play(false)), NumberedOp(3, ShareOp.Go(null, 5)))))
        assertEquals(note, ShareRules.decode(ShareRules.encode(note)))
        val room = ShareNote(room = Room("fold", members = listOf(Member("s", "jake", "dev", ack = 3)), state = SharedState(queue, 2, play = true)))
        assertEquals(room, ShareRules.decode(ShareRules.encode(room)))
    }

    @Test fun ignoresWhatItCannotFollow() {
        assertNull(ShareRules.decode(null))
        assertNull(ShareRules.decode("hello"))
        assertNull(ShareRules.decode("seidr1:nonsense"))
        assertNull(ShareRules.decode(ShareRules.encode(ShareNote(v = 2))))
    }

    @Test fun aLongQueueFitsInAComment() {
        val long = (0 until 8000).map { QueueEntry("song$it|abc$it", "song$it", "A fairly long song title $it", "Some Artist $it", "An Album $it", "al$it", "ar$it", "mf-song${it}_0", 200) }
        val (w, i) = ShareRules.window(long, 4000)
        assertEquals("song4000", w[i].songId)
        assertEquals(ShareRules.BEFORE + 1 + ShareRules.AFTER, w.size)
        assertTrue(ShareRules.encode(ShareNote(room = Room("d", state = SharedState(w, i)))).length < 16_000)
        assertEquals(0, ShareRules.window(queue, 0).second)
        assertEquals(queue, ShareRules.window(queue, 3).first)
        assertEquals(emptyList<QueueEntry>(), ShareRules.window(emptyList(), 0).first)
    }

    @Test fun roomsAreFoundUntilTheyGoQuiet() {
        val now = 10_000_000L
        fun list(owner: String, beat: Long, movedTo: String? = null, name: String = ShareRules.NAME) = Playlist("p-$owner", name, owner = owner, comment = ShareRules.encode(ShareNote(room = Room(
            "fold", movedTo = movedTo, beat = beat,
            members = listOf(Member("1", "jake", "a"), Member("2", "Jake", "b"), Member("3", "holly", "c", ok = false))))))
        val rooms = ShareRules.rooms(listOf(list("luke", now), list("sam", now - ShareRules.QUIET_MS), list("vikki", now, name = "Mine")), now)
        assertEquals(listOf("luke"), rooms.map { it.first })
        assertEquals(listOf("jake"), rooms.single().second.people)
        // The music's gone to another device, which has a room of its own.
        assertTrue(ShareRules.rooms(listOf(list("luke", now, movedTo = "tv")), now).isEmpty())
    }

    @Test fun everyoneInTheQueueGetsThePlaysOnce() {
        fun p(id: String, started: Long) = Played("$id|1", started, started + 100)
        val room = Room("tv", members = listOf(Member("1", "vikki", "a", since = 1_000), Member("2", "jake", "b", since = 2_050), Member("3", "Vikki", "c", since = 1_000), Member("4", "holly", "d", ok = false)),
            played = listOf(p("a", 500), p("b", 1_000), p("c", 2_000), p("b", 3_000)))
        fun owed(session: String, logged: Set<String> = emptySet()) = ShareRules.owed(room, session, logged).joinToString("") { it.key.take(1) }
        // Nothing from before they joined.
        assertEquals("bcb", owed("1"))
        // Partway through a song counts, if it counted after.
        assertEquals("cb", owed("2"))
        // Her other device, someone turned away, and a stranger.
        assertEquals("", owed("3") + owed("4") + owed("5"))
        // The same song again is another play; one that's logged isn't.
        assertEquals("cb", owed("1", setOf(p("b", 1_000).id)))
    }

    @Test fun placesBecomeKeys() {
        assertEquals(ShareOp.Add("b|1", listOf(e("x"))), ShareRules.byKey(RemoteOp.Add(2, listOf(e("x"))), queue, 0))
        assertEquals(ShareOp.Add("d|1", listOf(e("x"))), ShareRules.byKey(RemoteOp.Add(99, listOf(e("x"))), queue, 0))
        assertEquals(ShareOp.Remove(listOf("b|1", "c|1")), ShareRules.byKey(RemoteOp.Remove(1, 3), queue, 0))
        // As Player.moveMediaItems: the new index is among what's left.
        assertEquals(ShareOp.Move(listOf("b|1"), "d|1"), ShareRules.byKey(RemoteOp.Move(1, 2, 3), queue, 0))
        assertEquals(ShareOp.Move(listOf("d|1"), "a|1"), ShareRules.byKey(RemoteOp.Move(3, 4, 1), queue, 0))
        assertEquals(ShareOp.Go("c|1", 0), ShareRules.byKey(RemoteOp.Seek(2, 0, Player.COMMAND_SEEK_TO_MEDIA_ITEM), queue, 0))
        assertEquals(ShareOp.Go(null, 900), ShareRules.byKey(RemoteOp.Seek(0, 900, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM), queue, 0))
        assertEquals(ShareOp.Skip(true, "a|1"), ShareRules.byKey(RemoteOp.Seek(1, 0, Player.COMMAND_SEEK_TO_NEXT), queue, 0))
        assertEquals(ShareOp.Skip(true, "a|1"), ShareRules.byKey(RemoteOp.Seek(1, 0, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM), queue, 0))
        assertEquals(ShareOp.Skip(false, "b|1"), ShareRules.byKey(RemoteOp.Seek(0, 0, Player.COMMAND_SEEK_TO_PREVIOUS), queue, 1))
        assertEquals(ShareOp.Skip(false, "b|1"), ShareRules.byKey(RemoteOp.Seek(0, 0, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM), queue, 1))
        assertNull(ShareRules.byKey(RemoteOp.Release(), queue, 0))
    }

    @Test fun aNewQueueStartsFromTheSongChosen() {
        val op = ShareRules.byKey(RemoteOp.SetQueue(queue, 2, 0), emptyList(), 0) as ShareOp.Set
        assertEquals("cd", ids(op.entries))
    }

    @Test fun addsGoWhereTheyWereMeant() {
        assertEquals(2, ShareRules.placeAfter(queue, 0, "b|1"))
        assertEquals(4, ShareRules.placeAfter(queue, 0, "d|1"))
        // Already played by the time it arrives, or taken out by someone else: next, then.
        assertEquals(3, ShareRules.placeAfter(queue, 2, "a|1"))
        assertEquals(1, ShareRules.placeAfter(queue, 0, "gone|1"))
        assertEquals(0, ShareRules.placeAfter(emptyList(), 0, null))
    }

    /** Adds each kid's songs in turn and returns the order they'd play in. */
    private fun play(vararg adds: Pair<String, String>): String {
        val q = mutableListOf(e("-"), e("z"))
        for ((who, song) in adds) q.add(ShareRules.kidPlace(q, 0, who, kids), e(song, who))
        assertEquals("z", q.last().songId)
        return ids(q.drop(1).dropLast(1))
    }

    @Test fun kidsTakeTurns() {
        assertEquals("1a2b3c", play("Jake" to "1", "jake" to "2", "jake" to "3", "holly" to "a", "holly" to "b", "holly" to "c"))
        assertEquals("1a23", play("jake" to "1", "jake" to "2", "jake" to "3", "holly" to "a"))
        assertEquals("1a2b", play("jake" to "1", "holly" to "a", "jake" to "2", "holly" to "b"))
    }

    @Test fun aGrownUpsSongKeepsItsPlace() {
        val q = listOf(e("-"), e("L", user = true), e("1", "jake"), e("2", "jake"), e("z"))
        assertEquals(3, ShareRules.kidPlace(q, 0, "holly", kids))
        // A grown-up guest's songs don't count as turns.
        assertEquals(2, ShareRules.kidPlace(listOf(e("-"), e("v", "vikki"), e("z")), 0, "jake", kids))
    }

    @Test fun kidsHaveLimits() {
        val q = listOf(e("now", "jake"), e("1", "jake"), e("2", "jake"), e("z"))
        assertEquals(ShareRules.KidAnswer.OK, ShareRules.kidMayAdd(q, 0, "Jake", "3"))
        assertEquals(ShareRules.KidAnswer.ALREADY_THERE, ShareRules.kidMayAdd(q, 0, "holly", "2"))
        // What's playing isn't waiting, and the playlist coming up doesn't count either.
        assertEquals(ShareRules.KidAnswer.OK, ShareRules.kidMayAdd(q, 0, "holly", "z"))
        val full = listOf(e("now"), e("1", "jake"), e("2", "jake"), e("3", "jake"), e("z"))
        assertEquals(ShareRules.KidAnswer.TOO_MANY, ShareRules.kidMayAdd(full, 0, "jake", "4"))
        assertEquals(ShareRules.KidAnswer.OK, ShareRules.kidMayAdd(full, 0, "holly", "4"))
    }

    @Test fun anAdvertSaysWhereToConnectAndNothingElse() {
        val tag = ShareRules.newTag()
        val a = ShareRules.advert(0xf3, tag)
        // 31 bytes in all: 3 of flags, 18 for the service's id.
        assertTrue(a.size <= 10)
        assertEquals(0xf3 to tag, ShareRules.readAdvert(a))
        assertNull(ShareRules.readAdvert(null))
        assertNull(ShareRules.readAdvert(a.copyOf(5)))
        assertNull(ShareRules.readAdvert(a.also { it[0] = 9 }))
    }

    @Test fun looksForAnyHostOrJustOne() {
        fun matches(filter: Pair<ByteArray, ByteArray>, data: ByteArray) =
            filter.first.indices.all { (filter.first[it].toInt() and filter.second[it].toInt()) == (data[it].toInt() and filter.second[it].toInt()) }
        val tag = ShareRules.newTag()
        val a = ShareRules.advert(200, tag)
        assertTrue(matches(ShareRules.advertFilter(null), a))
        assertTrue(matches(ShareRules.advertFilter(tag), a))
        assertTrue(!matches(ShareRules.advertFilter(ShareRules.newTag()), a))
    }

    @Test fun onlyTheSameServerIsRecognised() {
        val salt = ByteArray(32) { it.toByte() }
        fun lists(server: String, n: Int) = (0 until n).map { Playlist("$server-$it", "Mix $it", owner = "luke", public = true) }
        val hosts = lists("home", 500)
        // A kid isn't told of private playlists, and lists them in any order.
        val kids = hosts.shuffled() + Playlist("theirs", "Mine", owner = "jake")
        val admins = hosts + Playlist("secret", "Private", owner = "luke", public = false)
        fun meet(a: List<Playlist>, b: List<Playlist>, saltB: ByteArray = salt) = ShareRules.places(a, salt).any { it in ShareRules.places(b, saltB) }
        assertTrue(meet(admins, kids))
        assertTrue(!meet(hosts, lists("elsewhere", 500)))
        assertTrue(!meet(hosts, hosts, ByteArray(32)))
        assertTrue(!meet(emptyList(), emptyList()))
        // What gives a private playlist away, or is gone in a minute, isn't used.
        assertEquals(emptyList<String>(), ShareRules.places(listOf(Playlist("a", "Private"), Playlist("b", ShareRules.NAME, public = true)), salt))
        assertTrue(ShareRules.places(hosts, salt).size <= 80)
    }

    @Test fun aSessionsNameAloneLetsNobodyIn() {
        assertTrue(ShareRules.mayKnock(null, taken = false, key = "k"))
        assertTrue(ShareRules.mayKnock("k", taken = true, key = "k"))
        assertFalse(ShareRules.mayKnock("k", taken = true, key = "other"))
        assertFalse(ShareRules.mayKnock(null, taken = true, key = "other"))
    }

    /** An ask is there for the whole server to read: a copy of it, with another key, mustn't get its line or its place. */
    @Test
    fun aVisitIsOnePersons() {
        val real = Ask("visit", "h", "luke", "car", key = "holly's")
        val copy = real.copy(device = "x", key = "mallory's")
        val posts = listOf(ShareRules.Post("1", "holly", ShareNote(ask = real)), ShareRules.Post("2", "mallory", ShareNote(ask = copy)))
        for (all in listOf(posts, posts.reversed())) {
            assertEquals(listOf("holly" to real), ShareRules.asks(all, "luke", mapOf("visit" to "Holly")))
            // Before anybody's in, there's no telling whose it is.
            assertEquals(emptyList<Any>(), ShareRules.asks(all, "luke", emptyMap()))
        }
        assertEquals(listOf("holly" to real), ShareRules.asks(posts.take(1), "luke", emptyMap()))
        assertEquals(emptyList<Any>(), ShareRules.asks(posts.take(1), "robin", emptyMap()))
        // Their own second list isn't somebody else.
        assertEquals(2, ShareRules.asks(posts.take(1) + ShareRules.Post("3", "holly", ShareNote(ask = real)), "luke", emptyMap()).size)
    }

    @Test
    fun aKidIsToldItsNotTheirTurnIfTheirDeviceKnowsHow() {
        assertEquals(ShareRules.NO_TURNS, ShareRules.kidRefusal(ShareRules.KidAnswer.TOO_MANY, turns = true))
        // It would say there's no signal.
        assertNull(ShareRules.kidRefusal(ShareRules.KidAnswer.TOO_MANY, turns = false))
        assertNull(ShareRules.kidRefusal(ShareRules.KidAnswer.ALREADY_THERE, turns = true))
        // One that says nothing is from before.
        assertFalse(ShareRules.decode(ShareRules.encode(ShareNote(ask = Ask("visit", "h", "luke", "car"))))!!.ask!!.turns)
    }
}
