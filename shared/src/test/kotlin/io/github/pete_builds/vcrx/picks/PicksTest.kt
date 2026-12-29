package io.github.pete_builds.vcrx.picks

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.net.PicksPerson
import io.github.pete_builds.vcrx.net.PicksRequest
import io.github.pete_builds.vcrx.net.ServerApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PicksTest {
    private val sent = CopyOnWriteArrayList<String>()

    /** What the server says next, by "METHOD path"; no entry is a 404, as on an older server, and null no answer. */
    private val answers = HashMap<String, String?>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    /** Requests refused with a 403 and this code. */
    private val refused = HashMap<String, String>()

    private var token = "one"

    /** Set, it keeps the next answer on its way until released. */
    private val slow = AtomicReference<CountDownLatch?>()

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val key = "${request.method} ${request.url.encodedPath.removePrefix("/api/v1")}"
            sent += "$key ${Buffer().also { request.body?.writeTo(it) }.readUtf8()}".trim()
            val body = if (key in answers) answers[key] ?: throw IOException("down") else null
            val code = refused[key]
            slow.getAndSet(null)?.await(5, TimeUnit.SECONDS)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (code != null) 403 else if (body == null) 404 else 200).message("answer")
                .body((body.takeIf { code == null } ?: """{"error":"${code ?: "not_found"}","message":"Not this time."}""").toResponseBody("application/json".toMediaType())).build()
        }.build()
    private val api = api(client)

    private fun api(client: OkHttpClient) = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { token }) {}

    @After
    fun stop() = scope.cancel()

    private fun pick(id: Long) = """{"item":{"id":$id,"kind":"movie","title":"Film $id"},"episode":null,"genres":[],"reasons":[{"kind":"new","text":"You have not watched it"}],"confidence":"high"}"""

    private fun answer(vararg ids: Long, more: Boolean = true) {
        answers[PICKS] = """{"seed":77,"picks":[${ids.joinToString(",") { pick(it) }}],"relaxed":[],"more":$more}"""
    }

    private fun PicksModel.settle(until: (PicksState) -> Boolean = { true }): PicksState =
        runBlocking { withTimeout(5_000) { state.first { !it.asking && until(it) } } }

    private fun model(): PicksModel {
        answers[OPTIONS] = """{"genres":["Drama"],"decades":[1990],"people":[{"id":5,"name":"Sam","kid":false,"color":"#112233","avatar_url":null}],"sharing":{"on":false,"can_change":true}}"""
        return opened().also { m -> m.settle { it.options != null } }
    }

    /** As a screen does each time it comes to the front, the first time included. */
    private fun opened() = PicksModel(api, scope).also { it.lookAgain() }

    /** Holds the next answer on its way while [meanwhile] happens, then lets everything come in. */
    private fun PicksModel.held(ask: PicksModel.() -> Unit, meanwhile: PicksModel.() -> Unit) {
        val held = CountDownLatch(1)
        slow.set(held)
        try {
            ask()
            runBlocking { withTimeout(5_000) { while (slow.get() != null) delay(5) } }
            meanwhile()
        } finally {
            held.countDown()
        }
        allDone()
    }

    /** Waits until everything asked for has ended, which is a moment after the state shows it. */
    private fun allDone() =
        runBlocking { withTimeout(5_000) { while (scope.coroutineContext.job.children.any()) scope.coroutineContext.job.children.toList().forEach { it.join() } } }

    private fun lastAsked(): PicksRequest = ApiJson.decodeFromString(PicksRequest.serializer(), sent.last { it.startsWith(PICKS) }.removePrefix(PICKS).trim())

    @Test
    fun othersKeepTheSeedAndLeaveOutEverythingShown() {
        val m = model()
        answer(1, 2)
        m.find()
        m.settle { it.answer?.picks?.size == 2 }
        assertEquals(PicksRequest(), lastAsked())
        answer(3)
        m.others()
        assertFalse("the server has more", m.settle { it.answer?.picks?.size == 1 }.ranOut)
        assertEquals(PicksRequest(seed = 77, exclude = listOf(1, 2)), lastAsked())
        answers[PICKS] = """{"seed":77,"picks":[],"relaxed":[],"more":false,"empty":"together"}"""
        m.others()
        val end = m.settle { it.answer?.picks?.isEmpty() == true }
        assertEquals(listOf(1L, 2L, 3L), lastAsked().exclude)
        assertFalse("nothing fits at all is not running out", end.ranOut)
        // From the beginning: a new shuffle, nothing left out.
        answer(1, more = false)
        m.startAgain()
        assertTrue(m.settle { it.answer?.picks?.size == 1 }.ranOut)
        assertEquals(PicksRequest(), lastAsked())
    }

    @Test
    fun afterAThousandTitlesItBeginsAgainRatherThanRepeat() {
        val m = model()
        answer(*LongArray(1000) { it + 1L })
        m.find()
        assertTrue("the server takes a thousand", m.settle { it.answer != null }.more)
        answer(2000)
        m.others()
        val end = m.settle { it.answer?.picks?.size == 1 }
        assertEquals((1L..1000L).toList(), lastAsked().exclude)
        assertFalse(end.more)
        assertTrue(end.ranOut)
        assertEquals("You have been shown 1001 titles. Start again to see more.", end.end)
        m.startAgain()
        m.settle { it.more }
        assertEquals(emptyList<Long>(), lastAsked().exclude)
    }

    @Test
    fun picksShownBeforeAreAskedAboutAgain() {
        val m = model()
        answer(1, 2, 3)
        m.include(5, true)
        m.find()
        val before = m.settle { it.answer != null }.answer!!
        answers["PUT /picks/dismissed/3"] = "{}"
        m.dismiss(before.picks[2])
        m.settle { it.dismissed == setOf(3L) }

        // No answer: none of them show, and the next try asks the same.
        answers[PICKS] = null
        m.lookAgain()
        assertTrue(m.settle { it.failed != null }.failed is ApiException.Unreachable)
        answers[PICKS] = """{"seed":77,"picks":[{"item":{"id":2,"kind":"movie","title":"Film 2","watch":{"position_ms":5000}},"content_rating":"PG"}],"more":false,"restricted":true}"""
        m.retry()
        val after = m.settle { it.answer?.picks?.size == 1 }
        assertEquals(PicksRequest(with = listOf(5), seed = 77, only = listOf(1, 2)), lastAsked())
        assertEquals(2L, after.answer?.picks?.single()?.item?.id)
        assertTrue("Play goes on from the new place", after.answer!!.picks.single().resumes)
        assertTrue("there are still others", after.more)

        // None is left, or every one was dismissed: nothing is asked in its place.
        answers["PUT /picks/dismissed/2"] = "{}"
        m.dismiss(after.answer!!.picks.single())
        m.settle { it.dismissed == setOf(2L) }
        val asked = sent.count { it.startsWith(PICKS) }
        m.lookAgain()
        m.settle { it.answer?.picks?.isEmpty() == true }
        assertEquals(asked, sent.count { it.startsWith(PICKS) })
    }

    /** Away while a question is out: its answer goes by the access and sharing of before. */
    @Test
    fun aQuestionStillOutOnTheWayBackIsAskedAgain() {
        val m = model()
        m.include(5, true)
        answer(1, 2)
        val asked = sent.size
        m.held({ find() }) {
            answer(2)
            lookAgain()
        }
        assertEquals(listOf(2L), m.state.value.answer?.picks?.map { it.item.id })
        assertEquals("the same question, twice", listOf(sent.last(), sent.last()), sent.drop(asked))
        // The same for a check that was still out, and for the choices.
        m.held({ lookAgain() }) {
            answer(7)
            lookAgain()
        }
        assertEquals(listOf(7L), m.state.value.answer?.picks?.map { it.item.id })
        answers[OPTIONS] = """{"genres":["Drama"],"decades":[],"people":[],"sharing":null}"""
        val fresh = PicksModel(api, scope)
        fresh.held({ lookAgain() }) {
            answers[OPTIONS] = """{"genres":["Western"],"decades":[],"people":[],"sharing":null}"""
            lookAgain()
        }
        assertEquals(listOf("Western"), fresh.state.value.options?.genres)
    }

    /** Titles dismissed before can be in a library that has closed since. */
    @Test
    fun theDismissedListIsNotKeptForAnotherVisit() {
        val m = model()
        answers[DISMISSED] = """{"items":[{"id":1,"kind":"movie","title":"Film 1"}]}"""
        m.loadDismissed()
        m.settle { it.dismissedBefore?.size == 1 }
        answers[OPTIONS] = null
        m.lookAgain()
        assertNull(m.settle { it.notice != null }.dismissedBefore)
        m.held({ loadDismissed() }) { lookAgain() }
        assertNull("one still on its way", m.state.value.dismissedBefore)
    }

    @Test
    fun aRefusalBecauseSomeoneStoppedSharingLeadsBackToTheChoices() {
        val m = model()
        m.include(5, true)
        refused[PICKS] = "not_sharing"
        m.find()
        m.settle { it.failed != null }
        answers[OPTIONS] = """{"genres":[],"decades":[],"people":[],"sharing":null}"""
        // Until the people are read again there is no page to press Find on.
        m.held({ change() }) { assertTrue(state.value.asking) }
        val back = m.settle { it.notice != null }
        assertNull(back.failed)
        assertNull(back.answer)
        assertEquals(emptyList<Long>(), back.want.with)
        assertEquals(emptyList<PicksPerson>(), back.options?.people)
    }

    /** The way on when the people cannot be read either: the choices, with nobody included. */
    @Test
    fun aRefusedGroupIsNeverLeftChosen() {
        val m = model()
        m.include(5, true)
        refused[PICKS] = "not_sharing"
        m.find()
        m.settle { it.failed != null }
        answers[OPTIONS] = null
        m.change()
        assertTrue(m.settle { it.failed is ApiException.Unreachable }.want.with == listOf(5L))
        m.change()
        assertNull(m.state.value.failed)
        assertFalse(m.state.value.asking)
        assertEquals(emptyList<Long>(), m.state.value.want.with)
        assertTrue(m.state.value.notice.orEmpty().contains("not sharing"))
    }

    /** The people change under a question that failed: Retry still asks for the group it was asked for. */
    @Test
    fun retryAsksForTheSameGroup() {
        val m = model()
        m.include(5, true)
        refused[PICKS] = "not_sharing"
        m.find()
        m.settle { it.failed != null }
        val first = lastAsked()
        answers[OPTIONS] = """{"genres":[],"decades":[],"people":[],"sharing":null}"""
        m.lookAgain()
        m.settle { it.want.with.isEmpty() }
        refused.clear()
        answer(1)
        m.retry()
        val after = m.settle { it.answer != null }
        assertEquals(first, lastAsked())
        assertEquals("and the page says so", listOf(5L), after.want.with)
    }

    @Test
    fun noMorePeopleThanTheServerTakes() {
        val m = model()
        for (id in 1L..11L) m.include(id, true)
        assertEquals((1L..10L).toList(), m.state.value.want.with)
        assertTrue(m.state.value.notice.orEmpty().contains("ten"))
        m.include(3, false)
        assertNull(m.state.value.notice)
        m.include(11, true)
        assertEquals(10, m.state.value.want.with.size)
        assertNull(m.state.value.notice)
    }

    /** As the server's reasons do, so one card never says two lengths. */
    @Test
    fun aRunningTimeNeverReadsShorterThanItIs() {
        fun length(ms: Long) = PicksChoices.facts(Pick(Item(id = 1, kind = "movie", title = "Film", runtimeMs = ms))).single()
        assertEquals("30 min", length(29 * 60_000L + 45_000))
        assertEquals("30 min", length(30 * 60_000L))
        assertEquals("31 min", length(30 * 60_000L + 1))
    }

    @Test
    fun picksMadeWithSomeoneWhoStoppedSharingGo() {
        val m = model()
        answer(1)
        m.include(5, true)
        m.find()
        m.settle { it.answer != null }
        answers[OPTIONS] = """{"genres":[],"decades":[],"people":[],"sharing":null}"""
        m.lookAgain()
        val after = m.settle { it.answer == null }
        assertEquals(emptyList<Long>(), after.want.with)
        assertTrue(after.notice.orEmpty().contains("not sharing"))
    }

    @Test
    fun onTheChoicesALookAgainKeepsThePage() {
        val m = model()
        val states = CopyOnWriteArrayList<Boolean>()
        val watching = scope.launch { m.state.collect { states += it.asking } }
        answers[OPTIONS] = """{"genres":["Western"],"decades":[],"people":[],"sharing":null}"""
        m.lookAgain()
        m.settle { it.options?.genres == listOf("Western") }
        watching.cancel()
        assertFalse("it never turns to the loading page", states.any { it })
    }

    @Test
    fun surpriseMeAsksForAnyMoodAndFindSomethingForgetsIt() {
        val m = model()
        answer(1)
        m.choose(PicksChoices.main[0].answers.first { it.label == "Funny" })
        m.find()
        assertEquals("funny", m.settle { it.answer != null }.want.mood)
        m.change()
        m.find(surprise = true)
        m.settle { it.answer != null }
        assertEquals("surprise", lastAsked().mood)
        m.startAgain()
        m.settle { it.answer != null }
        assertEquals("surprise", lastAsked().mood)
        m.change()
        assertTrue("the page shows Any mood", PicksChoices.main[0].answers.first().isIn(m.state.value.want))
        m.find()
        m.settle { it.answer != null }
        assertEquals("", lastAsked().mood)
    }

    @Test
    fun aFailureKeepsTheChoicesAndAsksTheSameAgain() {
        val m = model()
        answer(1)
        m.include(5, true)
        m.find()
        m.settle { it.answer != null }
        answers[PICKS] = null
        m.others()
        assertTrue(m.settle { it.failed != null }.failed is ApiException.Unreachable)
        answer(2)
        m.retry()
        val back = m.settle { it.answer?.picks?.single()?.item?.id == 2L }
        assertNull(back.failed)
        assertEquals(PicksRequest(with = listOf(5), seed = 77, exclude = listOf(1)), lastAsked())
    }

    @Test
    fun aDismissalCanBeUndoneAndAFailedOneIsOnlyANotice() {
        val m = model()
        answer(1, 2)
        m.find()
        val pick = m.settle { it.answer != null }.answer!!.picks.first()
        // Not found: nothing was dismissed, and the picks stay.
        m.dismiss(pick)
        val failed = m.settle { it.notice != null }
        assertEquals(emptySet<Long>(), failed.dismissed)
        assertEquals(2, failed.answer?.picks?.size)
        answers["PUT /picks/dismissed/1"] = "{}"
        m.dismiss(pick)
        assertNull(m.settle { it.dismissed == setOf(1L) }.notice)
        m.others()
        m.settle()
        assertEquals("a new answer has no Undo in it", emptySet<Long>(), m.state.value.dismissed)
        answers["DELETE /picks/dismissed/1"] = "{}"
        answers["GET /picks/dismissed"] = """{"items":[{"id":1,"kind":"movie","title":"Film 1"}]}"""
        m.loadDismissed()
        m.settle { it.dismissedBefore?.size == 1 }
        m.undo(1)
        m.settle { it.dismissedBefore?.isEmpty() == true }
        assertEquals("DELETE /picks/dismissed/1", sent.last())
    }

    @Test
    fun sharingChangesOnlyWhenTheServerTookIt() {
        val m = model()
        m.setSharing(true)
        assertEquals(false, m.settle { it.notice != null }.options?.sharing?.on)
        allDone() // A press while a change is still being saved does nothing.
        answers["PUT /me/shared-picks"] = "{}"
        m.setSharing(true)
        m.settle { it.options?.sharing?.on == true }
        allDone()
        assertEquals("""PUT /me/shared-picks {"shared":true}""", sent.last())
    }

    private fun sharingSent() = sent.filter { it.startsWith("PUT /me/shared-picks") }.map { "true" in it }

    @Test
    fun theLastPressMadeDuringAChangeOfSharingGoesOutNext() {
        val m = model()
        answers["PUT /me/shared-picks"] = "{}"
        m.held({ setSharing(true) }) {
            setSharing(false)
            setSharing(true)
            setSharing(false)
            assertEquals("two at once could reach the server in the other order", listOf(true), sharingSent())
        }
        assertEquals(listOf(true, false), sharingSent())
        assertEquals(false, m.state.value.options?.sharing?.on)
    }

    @Test
    fun theLastPressGoesOutWhenTheChangeBeforeItFailed() {
        val m = model()
        answers["PUT /me/shared-picks"] = "{}"
        m.setSharing(true)
        m.settle { it.options?.sharing?.on == true }
        refused["PUT /me/shared-picks"] = "forbidden"
        m.held({ setSharing(true) }) {
            refused.clear()
            setSharing(false)
        }
        assertEquals(listOf(true, true, false), sharingSent())
        assertEquals(false, m.state.value.options?.sharing?.on)
        assertNull("what failed is not what is set", m.state.value.notice)
    }

    /** The scope of a page that can be left. */
    private fun page() = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext.job))

    @Test
    fun aPressOnThePageOpenedAgainComesAfterTheOnesBefore() {
        model()
        answers["PUT /me/shared-picks"] = "{}"
        val left = page()
        PicksModel(api, left).held({ setSharing(true) }) {
            setSharing(false)
            left.cancel()
            opened().setSharing(true)
            assertEquals(listOf(true), sharingSent())
        }
        assertEquals("the last press of all, and not the No from before", listOf(true, true), sharingSent())
    }

    @Test
    fun thePageOpenedAgainIsReadAfterAChangeStillOnItsWay() {
        model()
        answers["PUT /me/shared-picks"] = "{}"
        val left = page()
        sent.clear()
        PicksModel(api, left).held({ setSharing(true) }) {
            setSharing(false)
            left.cancel()
            opened()
        }
        assertEquals(listOf("PUT", "PUT", "GET"), sent.map { it.substringBefore(" ") })
    }

    @Test
    fun aStalledChangeOfSharingDoesNotKeepThePageShut() {
        model()
        val api = api(client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build())
        answers["PUT /me/shared-picks"] = "{}"
        val left = page()
        sent.clear()
        PicksModel(api, left).held({ setSharing(true) }) {
            left.cancel()
            PicksModel(api, scope).also { it.lookAgain() }.settle { it.options != null }
        }
        assertEquals("read again once the change is in", listOf("PUT", "GET", "GET"), sent.map { it.substringBefore(" ") })
    }

    @Test
    fun aPressStillWaitingGoesOutAfterThePageIsLeftButNeverForSomeoneElse() {
        answers["PUT /me/shared-picks"] = "{}"
        fun leave(then: () -> Unit) {
            sent.clear()
            val page = page()
            PicksModel(api, page).held({ setSharing(true) }) {
                setSharing(false)
                page.cancel()
                then()
            }
        }
        leave {}
        assertEquals(listOf(true, false), sharingSent())
        leave { token = "two" }
        assertEquals(listOf(true), sharingSent())
    }

    @Test
    fun optionsFromBeforeAChangeOfSharingDoNotUndoIt() {
        val m = model()
        answers["PUT /me/shared-picks"] = "{}"
        m.held({ lookAgain() }) {
            setSharing(true)
            settle { it.options?.sharing?.on == true }
            answers[OPTIONS] = answers[OPTIONS]!!.replace(""""on":false""", """"on":true""")
        }
        assertEquals(true, m.state.value.options?.sharing?.on)
    }

    @Test
    fun thePageOfAPickedShowStartsAtTheEpisodePicked() = runBlocking {
        answers["GET /items/9"] = """{"id":9,"kind":"show","title":"A Show","next_episode":{"id":92,"kind":"episode","title":"For adults"}}"""
        answers["GET /items/91"] = """{"id":91,"kind":"episode","title":"For everyone","parent_id":90}"""
        assertEquals(91L, api.itemWithPick(9, 91).nextEpisode?.id)
        assertEquals("not from a pick: the show's own", 92L, api.itemWithPick(9, null).nextEpisode?.id)
        answers.remove("GET /items/91")
        assertTrue("gone: never the show's own instead", runCatching { api.itemWithPick(9, 91) }.exceptionOrNull() is ApiException.Http)
    }

    @Test
    fun aNewQuestionDoesNotAskAboutNone() {
        val m = model()
        answer(1)
        m.find()
        m.settle { it.answer != null }
        assertFalse(sent.last { it.startsWith(PICKS) }.contains("only"))
    }

    @Test
    fun anOlderServerIsAFailureTheScreenCanShow() {
        val m = opened()
        assertEquals(404, (m.settle { it.failed != null }.failed as ApiException.Http).status)
        assertNull(m.state.value.options)
    }

    @Test
    fun theSummaryUsesTheWordsOfTheChoices() {
        val options = PicksOptions(listOf("Drama"), listOf(1990), listOf(PicksPerson(5, "Sam")))
        assertEquals("Anything", PicksChoices.summary(PicksRequest(), options))
        assertEquals(
            "With Sam · Funny · Under 90 min · Drama · 1990s",
            PicksChoices.summary(PicksRequest(mood = "funny", maxMinutes = 90, genre = "Drama", decade = 1990, with = listOf(5)), options),
        )
        assertEquals("Surprise me", PicksChoices.summary(PicksRequest(mood = "surprise"), options))
    }

    @Test
    fun everyQuestionHasOneAnswerAndKeepsTheOthers() {
        val options = PicksOptions(listOf("Drama"), listOf(1990))
        var want = PicksRequest()
        val questions = PicksChoices.main + PicksChoices.more(options)
        for (q in questions) {
            assertTrue(q.title, q.answers.first().isIn(want))
            want = q.answers.last().choose(want)
        }
        for (q in questions) assertEquals(q.title, listOf(q.answers.last()), q.answers.filter { it.isIn(want) })
    }

    @Test
    fun aLateAnswerNeverReplacesWhatCameAfterIt() {
        val m = model()
        fun late(after: () -> Unit) {
            answer(1)
            m.held({ find() }) { after() }
        }
        late {
            answer(2)
            m.find()
            m.settle { it.answer != null }
        }
        assertEquals(2L, m.state.value.answer?.picks?.single()?.item?.id)
        late { m.change() }
        assertNull("still on the choices", m.state.value.answer)
    }

    private companion object {
        const val OPTIONS = "GET /picks/options"
        const val PICKS = "POST /picks"
        const val DISMISSED = "GET /picks/dismissed"
    }
}
