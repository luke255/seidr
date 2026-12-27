package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.apart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class ConnectProtocolTest {
    @Test
    fun sameUserSameKeyWhateverTheCase() {
        assertTrue(ConnectKeys.account("Luke", "pw").contentEquals(ConnectKeys.account(" luke", "pw")))
        assertEquals(ConnectKeys.oldTag(ConnectKeys.account("luke", "pw")), ConnectKeys.oldTag(ConnectKeys.account("LUKE", "pw")))
    }

    @Test
    fun otherUserOrPasswordDiffers() {
        val tag = ConnectKeys.oldTag(ConnectKeys.account("luke", "pw"))
        assertNotEquals(tag, ConnectKeys.oldTag(ConnectKeys.account("jake", "pw")))
        assertNotEquals(tag, ConnectKeys.oldTag(ConnectKeys.account("luke", "pw2")))
    }

    @Test
    fun accountKeyIsPbkdf2OfTheLogin() {
        // Pins the derivation: every install must get the same key for the same login.
        val key = ConnectKeys.account("Luke", "pässwörd")
        val pw = java.security.MessageDigest.getInstance("SHA-256").digest("pässwörd".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val spec = javax.crypto.spec.PBEKeySpec(pw.toCharArray(), "seidr-connect/2\u0000luke".toByteArray(), 600_000, 256)
        val expected = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        assertTrue(key.contentEquals(expected))
    }

    @Test
    fun loginIdIsCheapAndDistinct() {
        assertTrue(ConnectKeys.loginId("Luke", "pw").contentEquals(ConnectKeys.loginId("luke ", "pw")))
        assertFalse(ConnectKeys.loginId("luke", "pw").contentEquals(ConnectKeys.loginId("luke", "pw2")))
        assertFalse(ConnectKeys.loginId("luke", "pw").contentEquals(ConnectKeys.account("luke", "pw")))
    }

    private fun own(username: String, password: String, secret: ByteArray? = null) = ConnectKeys.own(ConnectKeys.account(username, password), secret)
    private val secret = ByteArray(32) { 7 }

    @Test
    fun keysAreHkdfs() {
        // RFC 5869, test case 1.
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val prk = ConnectKeys.extract(hex("000102030405060708090a0b0c"), hex("0b".repeat(22)))
        assertTrue(prk.contentEquals(hex("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5")))
        assertTrue(ConnectKeys.expand(prk, hex("f0f1f2f3f4f5f6f7f8f9"), 42)
            .contentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")))
    }

    /** What's advertised, or answered to a call, is no use for trying passwords without the secret. */
    @Test
    fun theRightPasswordShowsNothingWithoutTheSecret() {
        val mine = own("luke", "pw", secret)
        assertNotEquals(mine.tag, own("luke", "pw").tag)
        assertNotEquals(mine.tag, own("luke", "pw", ByteArray(32) { 8 }).tag)
        assertNotEquals(mine.tag, ConnectKeys.oldTag(ConnectKeys.account("luke", "pw")))
        assertEquals(mine.tag, own("LUKE ", "pw", secret).tag)
        var hostSaw: Throwable? = null
        pair(mine, own("luke", "pw"), host = { hostSaw = runCatching { it.receive() }.exceptionOrNull() }, controller = { it.send(ConnectMessage.Hello("x", "Guesser")) })
        assertTrue(hostSaw is WrongAccountException)
        // Nor is the secret without the password.
        pair(mine, own("luke", "pw2", secret), host = { hostSaw = runCatching { it.receive() }.exceptionOrNull() }, controller = { it.send(ConnectMessage.Hello("x", "Admin")) })
        assertTrue(hostSaw is WrongAccountException)
    }

    @Test
    fun aKeyThatIsntOneIsRefused() {
        ServerSocket(0).use { server ->
            var error: Throwable? = null
            val t = thread { server.accept().use { s -> try { ConnectChannel.open(s, own("luke", "pw"), isHost = true) } catch (e: Throwable) { error = e } } }
            Socket("127.0.0.1", server.localPort).use { s ->
                val out = java.io.DataOutputStream(s.getOutputStream())
                out.write("SLC3".toByteArray()); out.writeShort(3); out.write(ByteArray(3)); out.flush()
                t.join(5_000)
            }
            assertTrue("$error", error is java.io.IOException)
        }
    }

    /** Anyone near can get as far as sending a first message, and whatever's in it is only ever a line that's gone. */
    @Test
    fun whateverAStrangerSendsIsAnIOException() {
        val json = { s: String -> ConnectChannel.deflate(s.toByteArray()) }
        val deep = "[".repeat(300_000)
        val said = mapOf(
            "not deflated" to ByteArray(64) { 0x55 }, "nothing" to ByteArray(0), "cut short" to json("""{"type":"hello"}""").copyOf(5),
            "a dictionary" to byteArrayOf(0x78, 0xBB.toByte(), 1, 2, 3, 4, 5, 6), "not JSON" to json("hello"), "no text at all" to json("\uD800"),
            "an unknown message" to json("""{"type":"nonsense"}"""), "a number too large" to json("""{"type":"hello","id":"x","name":"y","version":99999999999999999999}"""),
            "half an escape" to json("""{"type":"hello","id":"\u12"""),
            "the wrong shape" to json("""{"type":"guest","url":{},"username":[]}"""), "null" to json("null"),
            "deep" to json("""{"type":"hello","id":"x","name":"y","more":$deep"""), "deep, and its type last" to json("""{"more":$deep"""),
        )
        for ((what, plain) in said) {
            // On a device that takes guests, and on one that takes none but hears them out.
            for (guests in listOf(true, false)) ServerSocket(0).use { server ->
                var error: Throwable? = null
                val t = thread {
                    server.accept().use { s ->
                        s.soTimeout = 3_000
                        try { ConnectChannel.accept(s, own("luke", "pw", secret), guests = guests) { ConnectKeys.newKeyPair() }.receive() } catch (e: Throwable) { error = e }
                    }
                }
                Socket("127.0.0.1", server.localPort).use { s -> ConnectChannel.dialGuest(s).seal(plain); t.join(10_000) }
                assertTrue("$what: $error", error is java.io.IOException)
            }
        }
    }

    @Test
    fun aStateNoPlayerCouldHaveIsMadeOne() {
        val s = ConnectMessage.State(ack = 0, version = 1, index = -4, positionMs = -5, bufferedMs = -1, durationMs = Long.MIN_VALUE,
            playWhenReady = true, playbackState = 99, repeat = -7, shuffle = false, volume = -3, maxVolume = -1).sound()
        assertEquals(listOf(0L, 0L, 0L), listOf(s.positionMs, s.bufferedMs, s.durationMs))
        assertEquals(listOf(1, 0, 0, 0), listOf(s.playbackState, s.repeat, s.volume, s.maxVolume))
        val real = ConnectMessage.State(ack = 0, version = 1, index = 2, positionMs = 5, bufferedMs = 9, durationMs = 10, playWhenReady = true, playbackState = 3, repeat = 2, shuffle = false, volume = 4, maxVolume = 15)
        assertEquals(real, real.sound())
    }

    @Test
    fun songsSentWithTheSameKeyAreToldApart() {
        fun song(key: String) = QueueEntry(key, "s", "Song")
        val got = listOf(song("a"), song("b"), song("a"), song("a")).apart(taken = listOf("b"))
        assertEquals(5, (got.map { it.key } + "b").distinct().size)
        assertEquals("a", got[0].key)
        val real = listOf(song("a"), song("c"))
        assertEquals(real, real.apart(taken = listOf("b")))
    }

    private fun pair(hostKey: OwnKeys, controllerKey: OwnKeys, host: (ConnectChannel) -> Unit, controller: (ConnectChannel) -> Unit) {
        ServerSocket(0).use { server ->
            var hostError: Throwable? = null
            val t = thread {
                try { server.accept().use { host(ConnectChannel.open(it, hostKey, isHost = true)) } } catch (e: Throwable) { hostError = e }
            }
            Socket("127.0.0.1", server.localPort).use { controller(ConnectChannel.open(it, controllerKey, isHost = false)) }
            t.join(5_000)
            hostError?.let { throw it }
        }
    }

    @Test
    fun roundTripsALargeQueue() {
        val key = own("luke", "pw")
        val queue = (0 until 5_000).map { QueueEntry("s$it|k$it", "s$it", "Title $it", "Artist", "Album", duration = 200, ctxIndex = it, ctxName = "Liked") }
        var got: ConnectMessage? = null
        pair(key, key, host = { ch ->
            val hello = ch.receive() as ConnectMessage.Hello
            assertEquals("fold", hello.id)
            ch.send(ConnectMessage.State(ack = 3, version = 1, queue = queue, index = 7, positionMs = 1234,
                playWhenReady = true, playbackState = 3, repeat = 0, shuffle = true))
        }, controller = { ch ->
            ch.send(ConnectMessage.Hello("fold", "Fold"))
            got = ch.receive()
        })
        val s = got as ConnectMessage.State
        assertEquals(queue, s.queue)
        assertEquals(7, s.index)
        assertTrue(s.shuffle)
    }

    @Test
    fun aStrangerCantAskForMuchMemory() {
        val key = own("luke", "pw")
        ServerSocket(0).use { server ->
            var error: Throwable? = null
            val t = thread { server.accept().use { s -> try { ConnectChannel.open(s, key, isHost = true).receive() } catch (e: Throwable) { error = e } } }
            Socket("127.0.0.1", server.localPort).use { s ->
                val out = java.io.DataOutputStream(s.getOutputStream())
                val key = ConnectKeys.newKeyPair().public.encoded
                out.write("SLC3".toByteArray()); out.writeShort(key.size); out.write(key)
                out.writeInt(ConnectChannel.SMALL_FRAME + 1); out.flush()
                // Refused on the length alone: it never waits for the rest.
                t.join(5_000)
            }
            assertTrue("$error", error is WrongAccountException)
        }
    }

    @Test
    fun aGuestSendsLittleUntilTrusted() {
        val big = ConnectMessage.Synced(mapOf("a" to String(CharArray(3 * 1024 * 1024) { 'x' })))
        for (trusted in listOf(false, true)) ServerSocket(0).use { server ->
            var got: Result<ConnectMessage>? = null
            val t = thread {
                server.accept().use { s ->
                    val ch = ConnectChannel.accept(s, null) { ConnectKeys.newKeyPair() }
                    ch.receive()
                    if (trusted) ch.trust()
                    got = runCatching { ch.receive() }
                }
            }
            Socket("127.0.0.1", server.localPort).use { s ->
                val ch = ConnectChannel.dialGuest(s)
                ch.send(ConnectMessage.Hello("fold", "Fold"))
                ch.send(big)
                t.join(5_000)
            }
            assertEquals(trusted, got!!.isSuccess)
        }
    }

    @Test
    fun helloStatesItsVersion() {
        val key = own("luke", "pw")
        var got: ConnectMessage.Hello? = null
        pair(key, key, host = { ch -> got = ch.receive() as ConnectMessage.Hello }, controller = { ch ->
            ch.send(ConnectMessage.Hello("fold", "Fold", version = PROTOCOL_VERSION))
        })
        assertEquals(PROTOCOL_VERSION, got?.version)
        // A peer up to 1.9.3 left it out: it must not pass for a current one.
        val old = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(ConnectMessage.serializer(), """{"type":"hello","id":"tv","name":"TV"}""") as ConnectMessage.Hello
        assertTrue(old.version < KIDS_VERSION)
    }

    @Test
    fun anotherAccountFailsOnTheFirstFrame() {
        var hostSaw: Throwable? = null
        pair(own("luke", "pw"), own("jake", "pw"), host = { ch ->
            hostSaw = runCatching { ch.receive() }.exceptionOrNull()
        }, controller = { ch ->
            ch.send(ConnectMessage.Hello("x", "Jake's phone"))
        })
        assertTrue(hostSaw is WrongAccountException)
    }

    @Test
    fun opsSurviveTheTrip() {
        val key = own("luke", "pw")
        val ops = listOf(RemoteOp.Seek(2, 0, 9), RemoteOp.Release("tv"), RemoteOp.Release(), RemoteOp.Private(true), RemoteOp.Answer("visit", true), RemoteOp.LetGo(), RemoteOp.Volume(5), RemoteOp.Volume(5, step = -1))
        val got = mutableListOf<RemoteOp>()
        pair(key, key, host = { ch -> repeat(ops.size) { got += (ch.receive() as ConnectMessage.Op).op } },
            controller = { ch -> ops.forEachIndexed { i, op -> ch.send(ConnectMessage.Op(i + 1L, op)) } })
        assertEquals(ops, got)
    }

    @Test
    fun volumeReadsTheSameToOlderAndNewerVersions() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }
        // Up to 1.16 a volume is just a level, both ways.
        val op = json.encodeToString(RemoteOp.serializer(), RemoteOp.Volume(5))
        assertEquals("""{"type":"volume","volume":5}""", op)
        assertEquals(RemoteOp.Volume(5, step = 0), json.decodeFromString(RemoteOp.serializer(), op))
        val state = json.decodeFromString(
            ConnectMessage.serializer(),
            """{"type":"state","ack":0,"version":1,"index":0,"positionMs":0,"playWhenReady":false,"playbackState":1,"repeat":0,"shuffle":false,"volume":7,"maxVolume":15}""",
        ) as ConnectMessage.State
        assertFalse(state.volumeSteps)
    }

    @Test
    fun nobodyInTheQueueIsntTheSameAsNoJoining() {
        val key = own("luke", "pw")
        val got = mutableListOf<ConnectMessage>()
        val state = ConnectMessage.State(ack = 0, version = 1, index = 0, positionMs = 0, playWhenReady = false, playbackState = 1, repeat = 0, shuffle = false)
        pair(key, key, host = { ch ->
            ch.receive()
            ch.send(state.copy(members = emptyList()))
            ch.send(state)
        }, controller = { ch ->
            ch.send(ConnectMessage.Hello("fold", "Fold"))
            repeat(2) { got += ch.receive() }
        })
        assertEquals(listOf(emptyList<eu.bradshaw.seidr.share.Member>(), null), got.map { (it as ConnectMessage.State).members })
    }

    @Test
    fun aSenderThatSaysLittleIsUnderstood() {
        // As the retro PC's bridge and Home Assistant write them: no more than they need.
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val guest = json.decodeFromString(ConnectMessage.serializer(), """{"type":"guest","url":"u","username":"ha","password":"p","session":"s","kidOf":"luke","once":true,"open":true}""") as ConnectMessage.Guest
        assertTrue(guest.once && guest.open && !guest.resume && !guest.private)
        assertEquals(RemoteOp.Release(), json.decodeFromString(RemoteOp.serializer(), """{"type":"release","to":null}"""))
        val state = json.decodeFromString(
            ConnectMessage.serializer(),
            """{"type":"state","ack":0,"version":1,"index":0,"positionMs":0,"playWhenReady":false,"playbackState":1,"repeat":0,"shuffle":false,"session":"s"}""",
        ) as ConnectMessage.State
        assertTrue(state.members == null && state.requests.isEmpty())
        assertEquals(RemoteOp.Seek(0, 9_000), json.decodeFromString(RemoteOp.serializer(), """{"type":"seek","index":0,"positionMs":9000}"""))
        // A song with no album tag; and one sent on from here always says so.
        val bare = json.decodeFromString(eu.bradshaw.seidr.playback.QueueEntry.serializer(), """{"key":"a|1","songId":"a","title":"A"}""")
        assertEquals("", bare.album)
        assertTrue("\"album\":\"\"" in json.encodeToString(eu.bradshaw.seidr.playback.QueueEntry.serializer(), bare))
    }

    // --- Guests (signed-out hosts) ---------------------------------------------------

    private fun <H, C> guestPair(host: (Socket) -> H, controller: (Socket) -> C): Pair<H?, C> {
        ServerSocket(0).use { server ->
            var hostResult: H? = null
            var hostError: Throwable? = null
            val t = thread {
                try { server.accept().use { hostResult = host(it) } } catch (e: Throwable) { hostError = e }
            }
            val c = Socket("127.0.0.1", server.localPort).use { controller(it) }
            t.join(5_000)
            hostError?.let { throw it }
            return hostResult to c
        }
    }

    @Test
    fun guestHandshakeAgreesOnKeyAndCode() {
        val identity = ConnectKeys.newKeyPair()
        val (hostSide, controllerSide) = guestPair(host = { sock ->
            val ch = ConnectChannel.accept(sock, null) { identity }
            val hello = ch.receive() as ConnectMessage.Hello
            ch.send(ConnectMessage.Hello("tab", "Tablet"))
            val guest = ch.receive() as ConnectMessage.Guest
            Triple(ch.guest!!.code, hello.verify, guest)
        }, controller = { sock ->
            val ch = ConnectChannel.dialGuest(sock)
            ch.send(ConnectMessage.Hello("fold", "Fold", verify = true))
            val hello = ch.receive() as ConnectMessage.Hello
            ch.send(ConnectMessage.Guest("https://m.example", "luke", "pw", "visit", theme = "neutral"))
            Triple(ch.guest!!.code, ch.guest!!.hostKey, hello.name)
        })
        val (hostCode, verify, guest) = hostSide!!
        assertEquals(controllerSide.first, hostCode)
        assertTrue(hostCode.matches(Regex("\\d{6}")))
        assertTrue(controllerSide.second.contentEquals(identity.public.encoded))
        assertEquals("Tablet", controllerSide.third)
        assertTrue(verify)
        assertEquals("luke", guest.username)
    }

    @Test
    fun eachGuestConnectionHasItsOwnCode() {
        val identity = ConnectKeys.newKeyPair()
        val codes = (1..3).map {
            guestPair(host = { ConnectChannel.accept(it, null) { identity }.guest!!.code },
                controller = { ConnectChannel.dialGuest(it).guest!!.code }).second
        }
        assertEquals(3, codes.toSet().size)
    }

    @Test
    fun signedInHostRefusesAGuestAndSignedOutHostRefusesAnAccount() {
        val identity = ConnectKeys.newKeyPair()
        val account = own("luke", "pw")
        val signedIn = runCatching {
            guestPair(host = { ConnectChannel.accept(it, account) { identity } }, controller = { ConnectChannel.dialGuest(it).send(ConnectMessage.Hello("fold", "Fold")) })
        }.exceptionOrNull()
        assertTrue(signedIn is SignedInOrOutException)
        val signedOut = runCatching {
            guestPair(host = { ConnectChannel.accept(it, null) { identity } }, controller = { runCatching { ConnectChannel.open(it, account, isHost = false) } })
        }.exceptionOrNull()
        assertTrue(signedOut is SignedInOrOutException)
    }

    @Test
    fun aRefusalComesFromTheDeviceItself() {
        val identity = ConnectKeys.newKeyPair()
        var key: ByteArray? = null
        var said: Throwable? = null
        runCatching {
            guestPair(host = { ConnectChannel.accept(it, own("luke", "pw"), guests = false, refusal = { "TV signed in" }) { identity } }, controller = {
                val ch = ConnectChannel.dialGuest(it)
                key = ch.guest!!.hostKey
                ch.send(ConnectMessage.Hello("fold", "Fold"))
                said = runCatching { ch.hello() }.exceptionOrNull()
            })
        }
        // Under its long-term key, so whoever knows that can tell it from anything else near.
        assertTrue("$said", said is RefusedException)
        assertTrue(key.contentEquals(identity.public.encoded))
    }

    /** A few bytes anything near could send mustn't pass for that. */
    @Test
    fun anotherHandshakesNameIsntARefusal() {
        for (magic in listOf("SLC2", "SLC3", "SLG1", "????")) ServerSocket(0).use { server ->
            val t = thread { server.accept().use { s -> s.getInputStream().read(); s.getOutputStream().write(magic.toByteArray()); s.getOutputStream().flush(); s.shutdownOutput(); while (s.getInputStream().read() >= 0) Unit } }
            val e = Socket("127.0.0.1", server.localPort).use { s -> runCatching { ConnectChannel.dialGuest(s).also { it.send(ConnectMessage.Hello("fold", "Fold")) }.hello() }.exceptionOrNull() }
            assertTrue("$magic: $e", e is java.io.IOException && e !is RefusedException)
            t.join(5_000)
        }
    }

    @Test
    fun askingWhosListeningTakesAnAccountsDevicesAndGuests() {
        val identity = ConnectKeys.newKeyPair()
        val account = own("luke", "pw")
        val (own, _) = guestPair(host = { ConnectChannel.accept(it, account, guests = true) { identity }.guest }, controller = { ConnectChannel.open(it, account, isHost = false) })
        assertNull(own)
        val (guest, theirs) = guestPair(host = { ConnectChannel.accept(it, account, guests = true) { identity }.guest!!.code }, controller = { ConnectChannel.dialGuest(it).guest!!.code })
        assertEquals(theirs, guest)
    }

    // --- Shared queues ---------------------------------------------------------------

    private val shared = ConnectMessage.Shared(eu.bradshaw.seidr.share.ShareNote(ask = eu.bradshaw.seidr.share.Ask("visit", "tab", "luke", "fold")))

    @Test
    fun twoPeoplesDevicesTalkByTheirLongTermKeys() {
        val host = ConnectKeys.newKeyPair()
        val guest = ConnectKeys.newKeyPair()
        val (heard, _) = guestPair(host = { sock ->
            val ch = ConnectChannel.accept(sock, own("luke", "pw"), sharer = { if (it == "visit") guest.public.encoded else null }) { host }
            ch.share to ch.receive()
        }, controller = { sock -> ConnectChannel.dialShare(sock, "visit", guest, host.public.encoded).send(shared) })
        assertEquals("visit" to shared, heard)
    }

    @Test
    fun nobodyElseGetsIntoASharedQueue() {
        val host = ConnectKeys.newKeyPair()
        val guest = ConnectKeys.newKeyPair()
        fun knock(session: String, with: java.security.KeyPair, believing: java.security.KeyPair) = runCatching {
            guestPair(host = { sock -> ConnectChannel.accept(sock, null, sharer = { if (it == "visit") guest.public.encoded else null }) { host }.receive() },
                controller = { runCatching { ConnectChannel.dialShare(it, session, with, believing.public.encoded).send(shared) } })
        }
        assertTrue(knock("visit", guest, host).isSuccess)
        assertTrue(knock("another", guest, host).isFailure)
        // Knows the session (an admin could read it), but isn't the device.
        assertTrue(knock("visit", ConnectKeys.newKeyPair(), host).isFailure)
        // And a host that isn't who the list says can't read what's sent.
        assertTrue(knock("visit", guest, ConnectKeys.newKeyPair()).isFailure)
    }

    @Test
    fun strangersNearEachOtherCanTalkAndShareASalt() {
        val host = ConnectKeys.newKeyPair()
        val guest = ConnectKeys.newKeyPair()
        val knock = ConnectMessage.Knock("jake", listOf("a"), null)
        val (seen, theirs) = guestPair(host = { sock ->
            ConnectChannel.acceptNear(sock, sock.getInputStream(), sock.getOutputStream(), host) { null }.let { it.receive() to it.met!! }
        }, controller = { sock ->
            ConnectChannel.meet(sock, sock.getInputStream(), sock.getOutputStream(), guest).also { it.send(knock) }.met!!
        })
        val (heard, met) = seen!!
        assertEquals(knock, heard)
        assertTrue(met.key.contentEquals(guest.public.encoded))
        assertTrue(theirs.key.contentEquals(host.public.encoded))
        assertTrue(met.salt.contentEquals(theirs.salt))
    }

    @Test
    fun someoneAlreadyInComesBackOverBluetooth() {
        val host = ConnectKeys.newKeyPair()
        val guest = ConnectKeys.newKeyPair()
        val (heard, _) = guestPair(host = { sock ->
            ConnectChannel.acceptNear(sock, sock.getInputStream(), sock.getOutputStream(), host) { if (it == "visit") guest.public.encoded else null }.let { it.share to it.receive() }
        }, controller = { sock -> ConnectChannel.dialShare(sock, sock.getInputStream(), sock.getOutputStream(), "visit", guest, host.public.encoded).send(shared) })
        assertEquals("visit" to shared, heard)
    }

    @Test
    fun codesComeOnlyFromTheExchangedValues() {
        val a = ByteArray(91) { 1 }; val b = ByteArray(91) { 2 }; val n1 = ByteArray(16) { 3 }; val n2 = ByteArray(16) { 4 }
        assertEquals(ConnectKeys.code(a, b, n1, n2), ConnectKeys.code(a, b, n1, n2))
        assertNotEquals(ConnectKeys.code(a, b, n1, n2), ConnectKeys.code(b, a, n1, n2))
    }
}
