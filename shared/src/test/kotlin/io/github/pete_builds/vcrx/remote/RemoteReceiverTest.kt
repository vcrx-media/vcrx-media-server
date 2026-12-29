package io.github.pete_builds.vcrx.remote

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteReceiverTest {
    private val server = FakeRemoteServer()
    private val obeyed = CopyOnWriteArrayList<RemoteCommand>()
    private val opened = CopyOnWriteArrayList<Pair<Long, Long?>>()
    private val alone = CopyOnWriteArrayList<Long>()
    private val gaveUp = CopyOnWriteArrayList<Long>()

    /** All that happened on the TV, in order. */
    private val done = CopyOnWriteArrayList<String>()

    @Volatile
    private var status = TvStatus(listOf("open", "key", "pause"), playback = TvPlayback("p1", "s1", positionMs = 5))
    private var starts = CompletableDeferred(true)

    @Volatile
    private var now = NOW

    private val target = object : RemoteTarget {
        override fun status() = status
        override val playbackId get() = status.playback?.id
        override fun obey(command: RemoteCommand) {
            obeyed += command
            done += "obeyed ${command.id}"
        }
        override suspend fun open(itemId: Long, positionMs: Long?, justThis: Boolean): Boolean {
            opened += itemId to positionMs
            if (justThis) alone += itemId
            done += "opening $itemId"
            var ended = false
            try {
                return starts.await().also { ended = true }
            } finally {
                if (!ended) {
                    gaveUp += itemId
                    done += "gave up $itemId"
                }
            }
        }
    }
    private val scope = CoroutineScope(Dispatchers.Default)
    private val receiver = RemoteReceiver(server.api, target) { now }

    private fun FakeRemoteServer.Stream.hello(connection: String) = event(
        "hello",
        """{"connection":"$connection","now":$NOW,"report_every_ms":15000,"phones":[{"id":3,"name":"Phone","user":"sam","paired_at":1}]}""",
    )

    private fun FakeRemoteServer.Stream.command(id: String, rest: String, expiresAt: Long = NOW + 5_000) =
        event("command", """{"id":"$id","expires_at":$expiresAt,$rest}""")

    private suspend fun until(what: String, test: () -> Boolean) = try {
        withTimeout(10_000) { while (!test()) delay(10) }
    } catch (_: TimeoutCancellationException) {
        throw AssertionError("$what; calls: ${server.calls.map { it.path + it.body }}, obeyed: $obeyed")
    }

    private fun sentTo(route: String) = server.calls.filter { it.path.endsWith(route) }.map { it.body }

    /** The next connection may be to a server whose clock was set back, and a code asked for before is dead. */
    @Test
    fun turnedOffAndOnItStartsAfresh() = runBlocking {
        val first = scope.launch { receiver.run() }
        server.stream().hello("c1")
        until("not live") { receiver.live.value }
        first.cancel()
        first.join()
        assertFalse(receiver.live.value)
        val again = scope.launch { receiver.run() }
        val stream = server.stream()
        stream.event("hello", """{"connection":"c2","now":${NOW - 60_000},"report_every_ms":15000,"phones":[]}""")
        stream.command("1", """"type":"key","key":"up"""", expiresAt = NOW - 55_000)
        until("a press in time by the server's clock was dropped") { obeyed.size == 1 }
        again.cancel()
    }

    private fun running(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        val job = scope.launch { receiver.run() }
        try {
            block()
        } finally {
            job.cancel()
        }
    }

    @Test
    fun itReportsOnHelloOnAChangeAndAfreshOnANewConnection() = running {
        val first = server.stream()
        first.hello("c1")
        until("no report") { sentTo("/state").size == 1 }
        val report = sentTo("/state").single()
        assertTrue(report, report.startsWith("""{"connection":"c1","seq":1,"can":["open","key","pause"]"""))
        assertTrue(report, report.contains(""""id":"p1","session_id":"s1"""") && report.contains(""""position_ms":5"""))
        assertEquals("Phone", receiver.phones.value.single().name)
        first.event("phones", """{"phones":[]}""")
        until("the phone is still listed") { receiver.phones.value.isEmpty() }
        status = TvStatus(listOf("open"))
        receiver.changed()
        until("no report of the change") { sentTo("/state").size == 2 }
        assertTrue(sentTo("/state").last().startsWith("""{"connection":"c1","seq":2,"can":["open"]"""))
        first.end()
        server.stream().hello("c2")
        until("no report on the new connection") { sentTo("/state").last().startsWith("""{"connection":"c2","seq":1,""") }
    }

    @Test
    fun aReportThatDidNotArriveIsSentAgainSoon() = running {
        server.answer = { if (server.calls.size == 1) null else 204 to "" }
        server.stream().hello("c1")
        until("not sent again") { sentTo("/state").size == 2 }
    }

    @Test
    fun commandsAreObeyedInOrderAndOldOnesDropped() = running {
        val stream = server.stream()
        stream.hello("c1")
        stream.command("1", """"type":"key","key":"up"""")
        stream.command("2", """"type":"key","key":"down"""", expiresAt = NOW)
        stream.command("3", """"type":"pause","playback_id":"p0"""")
        stream.command("4", """"type":"pause","playback_id":"p1"""")
        stream.event("something_new", "{}")
        stream.command("5", """"type":"key","key":"left"""")
        until("not all obeyed") { obeyed.any { it.id == "5" } }
        assertEquals(listOf("1", "4", "5"), obeyed.map { it.id })
    }

    /** The network stood still for eight seconds, then all it held came at once. */
    @Test
    fun anOldPingDoesNotMakeAnOldPressLookNew() = running {
        val stream = server.stream()
        stream.hello("c1")
        until("no report") { sentTo("/state").size == 1 }
        now += 8_000
        stream.event("ping", """{"now":$NOW}""")
        stream.command("1", """"type":"key","key":"select"""", expiresAt = NOW + 6_000)
        stream.command("2", """"type":"key","key":"up"""", expiresAt = NOW + 13_000)
        until("not obeyed") { obeyed.any { it.id == "2" } }
        assertEquals(listOf("2"), obeyed.map { it.id })
    }

    @Test
    fun aTitleIsAnsweredOnceItPlaysAndOthersDoNotWaitForIt() = running {
        starts = CompletableDeferred()
        val stream = server.stream()
        stream.hello("c1")
        stream.command("o1", """"type":"open","item_id":7,"position_ms":9000""")
        until("not opened") { opened.size == 1 }
        stream.command("k1", """"type":"key","key":"back"""")
        until("a key waited for the title") { obeyed.size == 1 }
        assertTrue(sentTo("/results").isEmpty())
        starts.complete(true)
        until("no answer") { sentTo("/results").isNotEmpty() }
        assertEquals("""{"id":"o1","ok":true}""", sentTo("/results").single())
        assertEquals(7L to 9000L, opened.single())
    }

    /** A pick for kids or several people. The report says so too, and never says false: an older server refuses the word. */
    @Test
    fun aTitleSentToPlayAloneIsOpenedSo() = running {
        val stream = server.stream()
        stream.hello("c1")
        stream.command("o1", """"type":"open","item_id":7""")
        stream.command("o2", """"type":"open","item_id":8,"just_this":true""")
        until("not opened") { opened.size == 2 }
        assertEquals(listOf(8L), alone)
        assertFalse(sentTo("/state").any { "just_this" in it })
        status = TvStatus(listOf("open"), playback = TvPlayback("p2", "s2", justThis = true))
        receiver.changed()
        until("not reported") { sentTo("/state").last().contains(""""just_this":true""") }
    }

    @Test
    fun aTitleThatDoesNotStartInTimeIsGivenUp() = running {
        starts = CompletableDeferred()
        val stream = server.stream()
        stream.hello("c1")
        stream.command("o1", """"type":"open","item_id":7""", expiresAt = NOW + 300)
        until("no answer") { sentTo("/results").isNotEmpty() }
        assertEquals("""{"id":"o1","ok":false}""", sentTo("/results").single())
        assertEquals(listOf(7L), gaveUp)
    }

    @Test
    fun aSecondTitleReplacesOneStillStarting() = running {
        starts = CompletableDeferred()
        val stream = server.stream()
        stream.hello("c1")
        stream.command("o1", """"type":"open","item_id":7""")
        until("not opened") { opened.size == 1 }
        stream.command("o2", """"type":"open","item_id":8""")
        until("the first was not given up") { gaveUp.toList() == listOf(7L) && opened.size == 2 }
        assertEquals("the first lets go of the player before the second takes it", listOf("opening 7", "gave up 7", "opening 8"), done)
        starts.complete(true)
        until("no answer") { sentTo("/results").isNotEmpty() }
        assertEquals("""{"id":"o2","ok":true}""", sentTo("/results").single())
    }

    /** The server told the phone at once that it failed, and the film there plays on. */
    @Test
    fun aTitleStillStartingIsGivenUpWithTheConnection() = running {
        starts = CompletableDeferred()
        val stream = server.stream()
        stream.hello("c1")
        stream.command("o1", """"type":"open","item_id":7""", expiresAt = NOW + 20_000)
        until("not opened") { opened.size == 1 }
        stream.end()
        until("the title still starts") { gaveUp.toList() == listOf(7L) }
        server.stream().hello("c2")
        until("not back") { receiver.live.value }
        assertTrue(sentTo("/results").isEmpty())
    }

    /** Both arrive while the one thread the TV app has is busy. */
    @Test
    fun aPressAfterATitleIsNotCarriedOutBeforeIt() = runBlocking {
        starts = CompletableDeferred()
        val executor = Executors.newSingleThreadExecutor()
        val job = CoroutineScope(executor.asCoroutineDispatcher()).launch { receiver.run() }
        try {
            val stream = server.stream()
            stream.hello("c1")
            until("no report") { sentTo("/state").size == 1 }
            val busy = CountDownLatch(1)
            executor.execute { busy.await(10, TimeUnit.SECONDS) }
            stream.command("o1", """"type":"open","item_id":7""")
            stream.command("k1", """"type":"key","key":"back"""")
            delay(300)
            busy.countDown()
            until("not both") { done.size == 2 }
            assertEquals(listOf("opening 7", "obeyed k1"), done)
        } finally {
            job.cancel()
            executor.shutdown()
        }
    }

    /** The old connection looks open from here, for as long as its silence goes unnoticed. */
    @Test
    fun aConnectionTheServerForgotIsMadeAgain() = running {
        server.answer = { if (it.body.contains("c1")) 409 to """{"error":"not_connected","message":"x"}""" else 204 to "" }
        val first = server.stream()
        first.hello("c1")
        server.stream().hello("c2")
        until("the old connection is still held") { first.closed }
        until("no report on the new connection") { sentTo("/state").last().startsWith("""{"connection":"c2","seq":1,""") }
    }

    @Test
    fun aSlowAnswerDoesNotMakeTheNextReportLate() = running {
        server.answer = {
            if (server.calls.size == 1) now += 14_500
            204 to ""
        }
        server.stream().hello("c1")
        until("the next report waits for 15 s after the answer") { sentTo("/state").size == 2 }
    }

    private companion object {
        const val NOW = 5_000_000L
    }
}
