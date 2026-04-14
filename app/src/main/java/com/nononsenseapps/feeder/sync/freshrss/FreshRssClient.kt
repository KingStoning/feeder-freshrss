package com.nononsenseapps.feeder.sync.freshrss

import com.nononsenseapps.feeder.db.room.SyncRemote
import com.nononsenseapps.feeder.sync.adapter
import com.nononsenseapps.feeder.sync.getMoshi
import com.nononsenseapps.feeder.util.Either
import com.nononsenseapps.feeder.util.flatMap
import com.nononsenseapps.feeder.util.left
import com.nononsenseapps.feeder.util.right
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.toHttpUrl
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class FreshRssClient(
    override val di: DI,
) : DIAware {
    private val okHttpClient: OkHttpClient by instance()
    private val moshi = getMoshi()
    private val subscriptionsAdapter = moshi.adapter<FreshRssSubscriptionListResponse>()
    private val itemIdsAdapter = moshi.adapter<FreshRssItemIdsResponse>()
    private val itemContentsAdapter = moshi.adapter<FreshRssItemsContentsResponse>()

    suspend fun testConnection(
        serverAddress: String,
        username: String,
        apiPassword: String,
    ): Either<FreshRssFailure, URL> =
        normalizeFreshRssApiUrl(serverAddress)
            .flatMap { apiUrl ->
                authenticate(
                    apiUrl = apiUrl,
                    username = username,
                    apiPassword = apiPassword,
                ).map {
                    apiUrl
                }
            }

    suspend fun authenticate(syncRemote: SyncRemote): Either<FreshRssFailure, FreshRssSession> =
        authenticate(
            apiUrl = syncRemote.url,
            username = syncRemote.freshRssUsername,
            apiPassword = syncRemote.freshRssApiPassword,
        )

    suspend fun listSubscriptions(
        session: FreshRssSession,
    ): Either<FreshRssFailure, List<FreshRssSubscriptionDto>> =
        executeJson(
            request =
                Request
                    .Builder()
                    .url(
                        endpoint(session.apiUrl, "reader/api/0/subscription/list")
                            .newBuilder()
                            .addQueryParameter("output", "json")
                            .build(),
                    ).header("Authorization", googleLoginHeader(session.authToken))
                    .build(),
            requestKind = FreshRssRequestKind.API,
            adapter = subscriptionsAdapter,
            apiUrl = session.apiUrl,
        ).map { response ->
            response.subscriptions
        }

    suspend fun subscribe(
        session: FreshRssSession,
        feedUrl: URL,
        title: String,
        tag: String,
    ): Either<FreshRssFailure, Unit> {
        val formBody =
            FormBody
                .Builder()
                .add("ac", "subscribe")
                .add("s", subscriptionStreamId(feedUrl))
                .add("T", session.actionToken)
                .apply {
                    if (title.isNotBlank()) {
                        add("t", title)
                    }
                    if (tag.isNotBlank()) {
                        add("a", subscriptionLabel(tag))
                    }
                }.build()

        return executeUnit(
            request =
                Request
                    .Builder()
                    .url(endpoint(session.apiUrl, "reader/api/0/subscription/edit"))
                    .header("Authorization", googleLoginHeader(session.authToken))
                    .post(formBody)
                    .build(),
            requestKind = FreshRssRequestKind.API,
            apiUrl = session.apiUrl,
        )
    }

    suspend fun editSubscription(
        session: FreshRssSession,
        feedUrl: URL,
        title: String,
        tag: String,
        currentTags: Collection<String>,
    ): Either<FreshRssFailure, Unit> {
        val normalizedCurrentTags =
            currentTags
                .asSequence()
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
        val addTag = tag.takeIf { it.isNotBlank() && it !in normalizedCurrentTags }
        val removeTags = normalizedCurrentTags.filterNot { it == tag }

        if (title.isBlank() && addTag == null && removeTags.isEmpty()) {
            return Unit.right()
        }

        val formBody =
            FormBody
                .Builder()
                .add("ac", "edit")
                .add("s", subscriptionStreamId(feedUrl))
                .add("T", session.actionToken)
                .apply {
                    if (title.isNotBlank()) {
                        add("t", title)
                    }
                    addTag?.let { add("a", subscriptionLabel(it)) }
                    removeTags.forEach { removeTag ->
                        add("r", subscriptionLabel(removeTag))
                    }
                }.build()

        return executeUnit(
            request =
                Request
                    .Builder()
                    .url(endpoint(session.apiUrl, "reader/api/0/subscription/edit"))
                    .header("Authorization", googleLoginHeader(session.authToken))
                    .post(formBody)
                    .build(),
            requestKind = FreshRssRequestKind.API,
            apiUrl = session.apiUrl,
        )
    }

    suspend fun unsubscribe(
        session: FreshRssSession,
        feedUrl: URL,
    ): Either<FreshRssFailure, Unit> =
        executeUnit(
            request =
                Request
                    .Builder()
                    .url(endpoint(session.apiUrl, "reader/api/0/subscription/edit"))
                    .header("Authorization", googleLoginHeader(session.authToken))
                    .post(
                        FormBody
                            .Builder()
                            .add("ac", "unsubscribe")
                            .add("s", subscriptionStreamId(feedUrl))
                            .add("T", session.actionToken)
                            .build(),
                    ).build(),
            requestKind = FreshRssRequestKind.API,
            apiUrl = session.apiUrl,
        )

    suspend fun editTags(
        session: FreshRssSession,
        itemIds: List<String>,
        addTags: List<String>,
        removeTags: List<String>,
    ): Either<FreshRssFailure, Unit> {
        if (itemIds.isEmpty() || (addTags.isEmpty() && removeTags.isEmpty())) {
            return Unit.right()
        }

        val formBody =
            FormBody
                .Builder()
                .apply {
                    itemIds.forEach { add("i", it) }
                    addTags.forEach { add("a", it) }
                    removeTags.forEach { add("r", it) }
                    add("T", session.actionToken)
                }.build()

        return executeUnit(
            request =
                Request
                    .Builder()
                    .url(endpoint(session.apiUrl, "reader/api/0/edit-tag"))
                    .header("Authorization", googleLoginHeader(session.authToken))
                    .post(formBody)
                    .build(),
            requestKind = FreshRssRequestKind.API,
            apiUrl = session.apiUrl,
        )
    }

    suspend fun getUnreadItemIds(
        session: FreshRssSession,
    ): Either<FreshRssFailure, Set<String>> =
        getItemIds(
            session = session,
            streamId = FRESHRSS_READING_LIST_TAG,
            excludeTag = FRESHRSS_READ_TAG,
        )

    suspend fun getStarredItemIds(
        session: FreshRssSession,
    ): Either<FreshRssFailure, Set<String>> =
        getItemIds(
            session = session,
            streamId = FRESHRSS_STARRED_TAG,
        )

    suspend fun getChangedItemRefs(
        session: FreshRssSession,
        since: java.time.Instant,
    ): Either<FreshRssFailure, List<FreshRssItemRefDto>> {
        val itemRefs = mutableListOf<FreshRssItemRefDto>()
        var continuation: String? = null

        do {
            val response =
                executeJson(
                    request =
                        Request
                            .Builder()
                            .url(
                                endpoint(session.apiUrl, "reader/api/0/stream/items/ids")
                                    .newBuilder()
                                    .addQueryParameter("output", "json")
                                    .addQueryParameter("s", FRESHRSS_READING_LIST_TAG)
                                    .addQueryParameter("ot", "${since.plusSeconds(1).epochSecond}")
                                    .addQueryParameter("n", "1000")
                                    .apply {
                                        continuation?.let {
                                            addQueryParameter("c", it)
                                        }
                                    }.build(),
                            ).header("Authorization", googleLoginHeader(session.authToken))
                            .build(),
                    requestKind = FreshRssRequestKind.API,
                    adapter = itemIdsAdapter,
                    apiUrl = session.apiUrl,
                )

            when (response) {
                is Either.Left -> return response
                is Either.Right -> {
                    itemRefs += response.value.itemRefs
                    continuation = response.value.continuation?.takeIf { it.isNotBlank() }
                }
            }
        } while (continuation != null)

        return itemRefs.right()
    }

    private suspend fun getItemIds(
        session: FreshRssSession,
        streamId: String,
        excludeTag: String? = null,
    ): Either<FreshRssFailure, Set<String>> {
        val itemIds = linkedSetOf<String>()
        var continuation: String? = null

        do {
            val response =
                executeJson(
                    request =
                        Request
                            .Builder()
                            .url(
                                endpoint(session.apiUrl, "reader/api/0/stream/items/ids")
                                    .newBuilder()
                                    .addQueryParameter("output", "json")
                                    .addQueryParameter("s", streamId)
                                    .addQueryParameter("n", "1000")
                                    .apply {
                                        excludeTag?.let {
                                            addQueryParameter("xt", it)
                                        }
                                        continuation?.let {
                                            addQueryParameter("c", it)
                                        }
                                    }.build(),
                            ).header("Authorization", googleLoginHeader(session.authToken))
                            .build(),
                    requestKind = FreshRssRequestKind.API,
                    adapter = itemIdsAdapter,
                    apiUrl = session.apiUrl,
                )

            when (response) {
                is Either.Left -> return response
                is Either.Right -> {
                    response.value.itemRefs
                        .mapTo(itemIds) { it.id }
                    continuation = response.value.continuation?.takeIf { it.isNotBlank() }
                }
            }
        } while (continuation != null)

        return itemIds.right()
    }

    suspend fun getItemContents(
        session: FreshRssSession,
        itemIds: List<String>,
    ): Either<FreshRssFailure, List<FreshRssEntryDto>> {
        if (itemIds.isEmpty()) {
            return emptyList<FreshRssEntryDto>().right()
        }

        val formBody =
            FormBody
                .Builder()
                .add("output", "json")
                .apply {
                    itemIds.forEach { add("i", it) }
                }.build()

        return executeJson(
            request =
                Request
                    .Builder()
                    .url(endpoint(session.apiUrl, "reader/api/0/stream/items/contents"))
                    .header("Authorization", googleLoginHeader(session.authToken))
                    .post(formBody)
                    .build(),
            requestKind = FreshRssRequestKind.API,
            adapter = itemContentsAdapter,
            apiUrl = session.apiUrl,
        ).map { response ->
            response.items
        }
    }

    private suspend fun authenticate(
        apiUrl: URL,
        username: String,
        apiPassword: String,
    ): Either<FreshRssFailure, FreshRssSession> =
        login(
            apiUrl = apiUrl,
            username = username,
            apiPassword = apiPassword,
        ).flatMap { authToken ->
            fetchActionToken(apiUrl = apiUrl, authToken = authToken).map { actionToken ->
                FreshRssSession(
                    apiUrl = apiUrl,
                    authToken = authToken,
                    actionToken = actionToken,
                )
            }
        }

    private suspend fun login(
        apiUrl: URL,
        username: String,
        apiPassword: String,
    ): Either<FreshRssFailure, String> =
        executeText(
            request =
                Request
                    .Builder()
                    .url(endpoint(apiUrl, "accounts/ClientLogin"))
                    .post(
                        FormBody
                            .Builder()
                            .add("Email", username)
                            .add("Passwd", apiPassword)
                            .build(),
                    ).build(),
            requestKind = FreshRssRequestKind.LOGIN,
            apiUrl = apiUrl,
        ).flatMap { body ->
            parseGoogleLoginBody(body)["Auth"]?.takeIf { it.isNotBlank() }?.right()
                ?: FreshRssFailure.Protocol(
                    message = "FreshRSS login response did not contain Auth token",
                    body = body,
                ).left()
        }

    private suspend fun fetchActionToken(
        apiUrl: URL,
        authToken: String,
    ): Either<FreshRssFailure, String> =
        executeText(
            request =
                Request
                    .Builder()
                    .url(endpoint(apiUrl, "reader/api/0/token"))
                    .header("Authorization", googleLoginHeader(authToken))
                    .build(),
            requestKind = FreshRssRequestKind.API,
            apiUrl = apiUrl,
        ).flatMap { token ->
            token.trim().takeIf { it.isNotBlank() }?.right()
                ?: FreshRssFailure.Protocol(
                    message = "FreshRSS token response was empty",
                ).left()
        }

    private suspend fun executeUnit(
        request: Request,
        requestKind: FreshRssRequestKind,
        apiUrl: URL,
    ): Either<FreshRssFailure, Unit> =
        executeResponse(
            request = request,
            requestKind = requestKind,
            apiUrl = apiUrl,
        ).flatMap { response ->
            response.use {
                val body = it.body?.string()
                if (it.isSuccessful) {
                    Unit.right()
                } else {
                    classifyHttpFailure(
                        requestKind = requestKind,
                        apiUrl = apiUrl,
                        code = it.code,
                        body = body,
                    ).left()
                }
            }
        }

    private suspend fun executeText(
        request: Request,
        requestKind: FreshRssRequestKind,
        apiUrl: URL,
    ): Either<FreshRssFailure, String> =
        executeResponse(
            request = request,
            requestKind = requestKind,
            apiUrl = apiUrl,
        ).flatMap { response ->
            response.use {
                val body = it.body?.string().orEmpty()
                if (it.isSuccessful) {
                    body.right()
                } else {
                    classifyHttpFailure(
                        requestKind = requestKind,
                        apiUrl = apiUrl,
                        code = it.code,
                        body = body,
                    ).left()
                }
            }
        }

    private suspend fun <T> executeJson(
        request: Request,
        requestKind: FreshRssRequestKind,
        adapter: com.squareup.moshi.JsonAdapter<T>,
        apiUrl: URL,
    ): Either<FreshRssFailure, T> =
        executeText(
            request = request,
            requestKind = requestKind,
            apiUrl = apiUrl,
        ).flatMap { body ->
            adapter.fromJson(body)?.right()
                ?: FreshRssFailure.Protocol(
                    message = "FreshRSS returned an empty JSON payload",
                    body = body,
                ).left()
        }

    private suspend fun executeResponse(
        request: Request,
        requestKind: FreshRssRequestKind,
        apiUrl: URL,
    ): Either<FreshRssFailure, Response> =
        withContext(Dispatchers.IO) {
            try {
                okHttpClient
                    .newCall(request)
                    .execute()
                    .right()
            } catch (e: Throwable) {
                classifyThrowable(
                    throwable = e,
                    requestKind = requestKind,
                    apiUrl = apiUrl,
                ).left()
            }
        }

    private fun classifyThrowable(
        throwable: Throwable,
        requestKind: FreshRssRequestKind,
        apiUrl: URL,
    ): FreshRssFailure =
        when (throwable) {
            is SSLHandshakeException,
            is SSLException,
            -> FreshRssFailure.Tls(throwable)

            is SocketTimeoutException,
            is IOException,
            -> FreshRssFailure.Network(throwable)

            else ->
                FreshRssFailure.Protocol(
                    message = "FreshRSS request failed for ${apiUrl.host}: ${throwable.message}",
                    body = null,
                )
        }

    private fun classifyHttpFailure(
        requestKind: FreshRssRequestKind,
        apiUrl: URL,
        code: Int,
        body: String?,
    ): FreshRssFailure =
        when {
            requestKind == FreshRssRequestKind.LOGIN && code == 400 ->
                FreshRssFailure.InvalidUsername(code = code, body = body)

            requestKind == FreshRssRequestKind.LOGIN && code in listOf(401, 403) ->
                FreshRssFailure.InvalidApiPassword(code = code, body = body)

            code in listOf(401, 403) ->
                FreshRssFailure.InvalidCredentials(code = code, body = body)

            code == 404 ->
                FreshRssFailure.ApiEndpointNotFound(apiUrl = apiUrl, code = code, body = body)

            code == 503 ->
                FreshRssFailure.ApiNotEnabled(apiUrl = apiUrl, code = code, body = body)

            code in 500..599 ->
                FreshRssFailure.Server(code = code, body = body)

            else ->
                FreshRssFailure.Protocol(
                    message = "FreshRSS request failed with HTTP $code",
                    body = body,
                )
        }

    private fun endpoint(
        apiUrl: URL,
        relativePath: String,
    ): HttpUrl = "${apiUrl.toString().trimEnd('/')}/$relativePath".toHttpUrl()

    private fun parseGoogleLoginBody(body: String): Map<String, String> =
        body
            .lineSequence()
            .mapNotNull { line ->
                val key = line.substringBefore("=", missingDelimiterValue = "").trim()
                val value = line.substringAfter("=", missingDelimiterValue = "").trim()
                if (key.isNotBlank() && value.isNotBlank()) {
                    key to value
                } else {
                    null
                }
            }.toMap()

    private fun googleLoginHeader(authToken: String): String = "GoogleLogin auth=$authToken"

    private fun subscriptionStreamId(feedUrl: URL): String = "feed/$feedUrl"

    private fun subscriptionLabel(tag: String): String = "$FRESHRSS_LABEL_PREFIX$tag"
}

private enum class FreshRssRequestKind {
    LOGIN,
    API,
}
