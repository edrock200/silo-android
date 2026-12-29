package org.siloserver.silo.common.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.siloserver.silo.admin.AdminBoundOperation
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl
import org.siloserver.silo.network.api.AuthApi
import org.siloserver.silo.network.api.ProfileApi
import org.siloserver.silo.network.apiv2.AdminV2Api
import org.siloserver.silo.network.apiv2.ApiV2Gate
import org.siloserver.silo.repository.AuthRepository
import org.siloserver.silo.repository.ProfileRepository

/** Fork: an edit in the console changes what the admin changed and nothing else. */
@OptIn(ExperimentalCoroutinesApi::class)
class AdminConsoleEditTest {
    private data class Sent(val method: HttpMethod, val path: String, val query: String, val body: JsonElement?, val ifMatch: String?)

    private val sent = java.util.concurrent.CopyOnWriteArrayList<Sent>()
    private var answer: suspend (Sent) -> Triple<HttpStatusCode, String, String?> = { Triple(HttpStatusCode.OK, "{}", null) }
    private val tokens = object : TokenManager by TokenManagerImpl() {
        override suspend fun snapshotCurrentScope() = AuthScopeSnapshot("server", "profile", "https://example.invalid", "proof", identityGeneration = 1, credentialEpoch = 1)
    }
    private val client = HttpClient(MockEngine { request ->
        val body = request.body.toByteArray().decodeToString().takeIf { it.isNotEmpty() }?.let(Json::parseToJsonElement)
        val call = Sent(request.method, request.url.encodedPath, request.url.encodedQuery, body, request.headers[HttpHeaders.IfMatch])
        sent += call
        val (status, text, etag) = answer(call)
        val headers = if (etag == null) headersOf(HttpHeaders.ContentType, "application/json")
        else headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.ETag to listOf(etag))
        respond(text, status, headers)
    })

    private lateinit var vm: AdminConsoleViewModel

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        vm = AdminConsoleViewModel(
            AdminSpecLoader { File("src/androidMain/assets/${AdminSpecLoader.ASSET}").readText() },
            AdminAccess(AuthRepository(AuthApi(client, ApiV2Gate.Unrestricted), tokens), ProfileRepository(ProfileApi(client, ApiV2Gate.Unrestricted, tokens), tokens)),
            AdminV2Api(client, tokens, ApiV2Gate.Unrestricted),
        )
        runBlocking { withTimeout(20_000) { vm.state.first { it.catalog != null } } }
        sent.clear()
    }

    @AfterTest
    fun tearDown() {
        client.close()
        Dispatchers.resetMain()
    }

    private val run get() = vm.state.value.current as AdminEntry.Run

    private fun open(method: String, path: String, values: Map<String, String>) {
        val operation = vm.state.value.catalog!!.operation(method, "/api/v2/admin/$path")!!
        vm.openBound(AdminBoundOperation(operation, values))
        until { run.phase == AdminRunPhase.Editing || run.phase == AdminRunPhase.Done }
    }

    private fun until(condition: () -> Boolean) = runBlocking { withTimeout(10_000) { while (!condition()) delay(5) } }

    private fun submit() {
        vm.submit(run.id)
        if (run.phase == AdminRunPhase.Confirming) vm.submit(run.id)
    }

    private fun changes() = sent.filter { it.method != HttpMethod.Get }

    @Test
    fun renamingACollectionLeavesItsArtworkAlone() {
        answer = { Triple(HttpStatusCode.OK, """{"id":"c1","title":"Old","description":"Text","poster_url":"","backdrop_url":""}""", "\"1\"") }
        open("PATCH", "collections/{id}", mapOf("id" to "c1"))
        assertEquals("Old", run.values["title"])
        submit()
        assertEquals("Nothing was changed.", run.error)
        assertTrue(changes().isEmpty())
        vm.setValue(run.id, "title", "New")
        submit()
        until { run.phase == AdminRunPhase.Done }
        assertEquals(Json.parseToJsonElement("""{"title":"New"}"""), changes().single().body)
        // Emptying a field is a change.
        vm.edit(run.id)
        vm.setValue(run.id, "description", "")
        submit()
        until { run.phase == AdminRunPhase.Done }
        assertEquals(Json.parseToJsonElement("""{"description":""}"""), changes().last().body)
    }

    @Test
    fun anAccountWithoutAnEmailCanBeSaved() {
        answer = { Triple(HttpStatusCode.OK, """{"id":"7","username":"ed","email":""}""", "\"1\"") }
        open("PUT", "users/{id}", mapOf("id" to "7"))
        submit()
        until { changes().isNotEmpty() }
        assertTrue("email" !in changes().single().body!!.jsonObject)
    }

    private fun overlayPage(from: Int, to: Int, cursor: String?) =
        """{"items":[${(from until to).joinToString(",") { """{"content_id":"movie:$it"}""" }}],""" +
            """"page":{"has_more":${cursor != null}${cursor?.let { ""","next_cursor":"$it"""" }.orEmpty()}}}"""

    @Test
    fun aListReplacedAsAWholeIsReadToItsEnd() {
        answer = { call ->
            Triple(HttpStatusCode.OK, if ("cursor=c2" in call.query) overlayPage(200, 230, null) else overlayPage(0, 200, "c2"), null)
        }
        open("PUT", "overlays/{slug}/items", mapOf("slug" to "top"))
        assertEquals(230, Json.parseToJsonElement(run.values["items"]!!).jsonArray.size)
    }

    @Test
    fun aListThatCannotBeReadToItsEndIsNotOffered() {
        answer = { call ->
            if ("cursor=c2" in call.query) Triple(HttpStatusCode.InternalServerError, "{}", null) else Triple(HttpStatusCode.OK, overlayPage(0, 200, "c2"), null)
        }
        open("PUT", "overlays/{slug}/items", mapOf("slug" to "top"))
        assertTrue(run.error != null && run.values["items"] == null)
        submit()
        assertTrue(changes().isEmpty(), "an empty form replaces nothing")
    }

    @Test
    fun oneSettingIsSentWithTheSettingsTag() {
        answer = { call -> Triple(HttpStatusCode.OK, """{"key":"a.b","value":"1"}""", "\"all\"".takeIf { call.path.endsWith("/settings") }) }
        open("PUT", "settings/{key}", mapOf("key" to "a.b"))
        vm.setValue(run.id, "value", "2")
        submit()
        until { changes().isNotEmpty() }
        assertEquals("\"all\"", changes().single().ifMatch)
    }

    @Test
    fun aChangeLeftWhileItIsSentFinishesAndTheListIsReadAgain() {
        val release = CompletableDeferred<Unit>()
        answer = { call ->
            if (call.method == HttpMethod.Delete) release.await()
            Triple(if (call.method == HttpMethod.Delete) HttpStatusCode.NoContent else HttpStatusCode.OK, if (call.method == HttpMethod.Delete) "" else """{"items":[{"id":"1"}],"page":{"has_more":false}}""", null)
        }
        open("GET", "collections", emptyMap())
        open("DELETE", "collections/{id}", mapOf("id" to "1"))
        submit()
        until { changes().isNotEmpty() }
        val before = sent.size
        vm.back()
        release.complete(Unit)
        until { sent.size > before }
        assertEquals(HttpMethod.Get to "/api/v2/admin/collections", sent.last().let { it.method to it.path })
    }
}
