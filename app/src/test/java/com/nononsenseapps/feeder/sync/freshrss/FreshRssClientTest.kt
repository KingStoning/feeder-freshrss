package com.nononsenseapps.feeder.sync.freshrss

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.instance
import org.kodein.di.singleton
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FreshRssClientTest : DIAware {
    private val server = MockWebServer()

    override val di by DI.lazy {
        bind<OkHttpClient>() with singleton { OkHttpClient() }
    }

    private val client = FreshRssClient(di)

    @Before
    fun setup() {
        server.dispatcher = QueueDispatcher()
        server.start()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun testConnectionNormalizesRootUrlAndAuthenticates() =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/api/greader.php/accounts/ClientLogin" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """
                                        SID=session
                                        Auth=auth-token
                                        """.trimIndent(),
                                    )

                            "/api/greader.php/reader/api/0/token" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("action-token")

                            else -> MockResponse().setResponseCode(404)
                        }
                }

            val result =
                client.testConnection(
                    serverAddress = server.url("/").toString(),
                    username = "alice",
                    apiPassword = "secret",
                )

            assertEquals(
                server.url("/api/greader.php").toString(),
                result.getOrNull().toString(),
            )

            val loginRequest = server.takeRequest()
            assertEquals("POST", loginRequest.method)
            assertEquals("/api/greader.php/accounts/ClientLogin", loginRequest.path)
            val loginBody = loginRequest.body.readUtf8()
            assertTrue(loginBody.contains("Email=alice"))
            assertTrue(loginBody.contains("Passwd=secret"))

            val tokenRequest = server.takeRequest()
            assertEquals("GET", tokenRequest.method)
            assertEquals("/api/greader.php/reader/api/0/token", tokenRequest.path)
            assertEquals("GoogleLogin auth=auth-token", tokenRequest.getHeader("Authorization"))
        }

    @Test
    fun testConnectionMapsBadRequestLoginToInvalidUsername() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(400).setBody("Bad Request"))

            val result =
                client.testConnection(
                    serverAddress = server.url("/").toString(),
                    username = "not valid",
                    apiPassword = "secret",
                )

            assertIs<FreshRssFailure.InvalidUsername>(result.leftOrNull())
        }

    @Test
    fun testConnectionMapsForbiddenLoginToInvalidApiPassword() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

            val result =
                client.testConnection(
                    serverAddress = server.url("/").toString(),
                    username = "alice",
                    apiPassword = "wrong",
                )

            assertIs<FreshRssFailure.InvalidApiPassword>(result.leftOrNull())
        }

    @Test
    fun testConnectionMapsServiceUnavailableToApiDisabled() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(503).setBody("Service unavailable"))

            val result =
                client.testConnection(
                    serverAddress = server.url("/").toString(),
                    username = "alice",
                    apiPassword = "secret",
                )

            assertIs<FreshRssFailure.ApiNotEnabled>(result.leftOrNull())
        }

    @Test
    fun testConnectionMapsNotFoundToApiEndpointNotFound() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(404).setBody("Not found"))

            val result =
                client.testConnection(
                    serverAddress = server.url("/").toString(),
                    username = "alice",
                    apiPassword = "secret",
                )

            assertIs<FreshRssFailure.ApiEndpointNotFound>(result.leftOrNull())
        }

    @Test
    fun subscribePostsExpectedStreamIdAndLabel() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("OK"))

            val result =
                client.subscribe(
                    session =
                        FreshRssSession(
                            apiUrl = server.url("/api/greader.php").toUrl(),
                            authToken = "auth-token",
                            actionToken = "action-token",
                        ),
                    feedUrl = URL("https://example.com/feed.xml"),
                    title = "Example Feed",
                    tag = "Tech",
                )

            assertEquals(Unit, result.getOrNull())

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/greader.php/reader/api/0/subscription/edit", request.path)
            assertEquals("GoogleLogin auth=auth-token", request.getHeader("Authorization"))

            val body = request.body.readUtf8()
            assertTrue(body.contains("ac=subscribe"))
            assertTrue(body.contains("s=feed%2Fhttps%3A%2F%2Fexample.com%2Ffeed.xml"))
            assertTrue(body.contains("t=Example+Feed"))
            assertTrue(body.contains("a=user%2F-%2Flabel%2FTech"))
            assertTrue(body.contains("T=action-token"))
        }

    @Test
    fun editSubscriptionPostsTitleAndCategoryChanges() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("OK"))

            val result =
                client.editSubscription(
                    session =
                        FreshRssSession(
                            apiUrl = server.url("/api/greader.php").toUrl(),
                            authToken = "auth-token",
                            actionToken = "action-token",
                        ),
                    feedUrl = URL("https://example.com/feed.xml"),
                    title = "Renamed Feed",
                    tag = "News",
                    currentTags = listOf("Tech", "Old"),
                )

            assertEquals(Unit, result.getOrNull())

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/greader.php/reader/api/0/subscription/edit", request.path)

            val body = request.body.readUtf8()
            assertTrue(body.contains("ac=edit"))
            assertTrue(body.contains("t=Renamed+Feed"))
            assertTrue(body.contains("a=user%2F-%2Flabel%2FNews"))
            assertTrue(body.contains("r=user%2F-%2Flabel%2FTech"))
            assertTrue(body.contains("r=user%2F-%2Flabel%2FOld"))
            assertTrue(body.contains("T=action-token"))
        }

    @Test
    fun getUnreadItemIdsUsesSnapshotEndpointAndPaginates() =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/api/greader.php/reader/api/0/stream/items/ids?output=json&s=user%2F-%2Fstate%2Fcom.google%2Freading-list&n=1000&xt=user%2F-%2Fstate%2Fcom.google%2Fread" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"itemRefs":[{"id":"item-1"}],"continuation":"next"}""")

                            "/api/greader.php/reader/api/0/stream/items/ids?output=json&s=user%2F-%2Fstate%2Fcom.google%2Freading-list&n=1000&xt=user%2F-%2Fstate%2Fcom.google%2Fread&c=next" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"itemRefs":[{"id":"item-2"}]}""")

                            else -> MockResponse().setResponseCode(404)
                        }
                }

            val result =
                client.getUnreadItemIds(
                    session =
                        FreshRssSession(
                            apiUrl = server.url("/api/greader.php").toUrl(),
                            authToken = "auth-token",
                            actionToken = "action-token",
                        ),
                )

            assertEquals(setOf("item-1", "item-2"), result.getOrNull())

            val firstRequest = server.takeRequest()
            assertEquals("GET", firstRequest.method)
            assertEquals(
                "/api/greader.php/reader/api/0/stream/items/ids?output=json&s=user%2F-%2Fstate%2Fcom.google%2Freading-list&n=1000&xt=user%2F-%2Fstate%2Fcom.google%2Fread",
                firstRequest.path,
            )
            assertEquals("GoogleLogin auth=auth-token", firstRequest.getHeader("Authorization"))

            val secondRequest = server.takeRequest()
            assertEquals("GET", secondRequest.method)
            assertEquals(
                "/api/greader.php/reader/api/0/stream/items/ids?output=json&s=user%2F-%2Fstate%2Fcom.google%2Freading-list&n=1000&xt=user%2F-%2Fstate%2Fcom.google%2Fread&c=next",
                secondRequest.path,
            )
        }
}
