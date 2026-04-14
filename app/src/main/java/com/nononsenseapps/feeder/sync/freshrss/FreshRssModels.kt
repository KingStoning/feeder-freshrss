package com.nononsenseapps.feeder.sync.freshrss

import com.nononsenseapps.feeder.util.sloppyLinkToStrictURLOrNull
import com.squareup.moshi.Json
import java.net.URL

data class FreshRssSession(
    val apiUrl: URL,
    val authToken: String,
    val actionToken: String,
)

sealed class FreshRssFailure(
    open val message: String,
    open val throwable: Throwable? = null,
) {
    data class InvalidServerAddress(
        val rawInput: String,
        override val message: String,
    ) : FreshRssFailure(message = message)

    data class ApiEndpointNotFound(
        val apiUrl: URL,
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS Google Reader API endpoint was not found at $apiUrl ($code)")

    data class ApiNotEnabled(
        val apiUrl: URL,
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS Google Reader API unavailable at $apiUrl ($code)")

    data class InvalidUsername(
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS username was rejected ($code)")

    data class InvalidApiPassword(
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS API password was rejected ($code)")

    data class InvalidCredentials(
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS credentials were rejected ($code)")

    data class Network(
        override val throwable: Throwable,
    ) : FreshRssFailure(message = throwable.message ?: "Network error", throwable = throwable)

    data class Tls(
        override val throwable: Throwable,
    ) : FreshRssFailure(message = throwable.message ?: "TLS error", throwable = throwable)

    data class Server(
        val code: Int,
        val body: String?,
    ) : FreshRssFailure(message = "FreshRSS server error ($code)")

    data class Protocol(
        override val message: String,
        val body: String? = null,
    ) : FreshRssFailure(message = message)
}

data class FreshRssSubscriptionListResponse(
    val subscriptions: List<FreshRssSubscriptionDto> = emptyList(),
)

data class FreshRssSubscriptionDto(
    val id: String = "",
    val title: String = "",
    val url: String? = null,
    @Json(name = "htmlUrl")
    val htmlUrl: String? = null,
    @Json(name = "iconUrl")
    val iconUrl: String? = null,
    val categories: List<FreshRssCategoryDto> = emptyList(),
)

data class FreshRssCategoryDto(
    val id: String = "",
    val label: String? = null,
)

data class FreshRssItemIdsResponse(
    @Json(name = "itemRefs")
    val itemRefs: List<FreshRssItemRefDto> = emptyList(),
    val continuation: String? = null,
)

data class FreshRssItemRefDto(
    val id: String = "",
    val timestampUsec: String? = null,
)

data class FreshRssItemsContentsResponse(
    @Json(name = "items")
    val items: List<FreshRssEntryDto> = emptyList(),
)

data class FreshRssEntryDto(
    val id: String = "",
    val title: String? = null,
    val author: String? = null,
    val published: Long? = null,
    val updated: Long? = null,
    val categories: List<String> = emptyList(),
    val alternate: List<FreshRssLinkDto> = emptyList(),
    val origin: FreshRssOriginDto? = null,
    val summary: FreshRssContentDto? = null,
    val content: FreshRssContentDto? = null,
)

data class FreshRssLinkDto(
    val href: String? = null,
)

data class FreshRssOriginDto(
    @Json(name = "streamId")
    val streamId: String? = null,
    val title: String? = null,
    @Json(name = "htmlUrl")
    val htmlUrl: String? = null,
)

data class FreshRssContentDto(
    val content: String? = null,
)

internal val FreshRssSubscriptionDto.feedUrl: URL?
    get() =
        sloppyLinkToStrictURLOrNull(
            url ?: id.removePrefix("feed/"),
        )

internal val FreshRssSubscriptionDto.userTags: List<String>
    get() =
        categories
            .asSequence()
            .mapNotNull(FreshRssCategoryDto::userTag)
            .distinct()
            .toList()

internal val FreshRssSubscriptionDto.primaryTag: String
    get() = userTags.firstOrNull() ?: ""

internal val FreshRssSubscriptionDto.icon: URL?
    get() = iconUrl?.let(::sloppyLinkToStrictURLOrNull)

internal val FreshRssEntryDto.isRead: Boolean
    get() = FRESHRSS_READ_TAG in categories

internal val FreshRssEntryDto.isStarred: Boolean
    get() = FRESHRSS_STARRED_TAG in categories

internal val FreshRssEntryDto.feedUrl: URL?
    get() = origin?.streamId?.removePrefix("feed/")?.let(::sloppyLinkToStrictURLOrNull)

internal val FreshRssEntryDto.feedTitle: String
    get() = origin?.title ?: ""

internal val FreshRssEntryDto.feedHomePageUrl: String?
    get() = origin?.htmlUrl

internal val FreshRssEntryDto.articleLink: String?
    get() = alternate.firstOrNull()?.href

internal val FreshRssEntryDto.articleBody: String
    get() = content?.content ?: summary?.content ?: ""

internal const val FRESHRSS_READING_LIST_TAG = "user/-/state/com.google/reading-list"
internal const val FRESHRSS_READ_TAG = "user/-/state/com.google/read"
internal const val FRESHRSS_STARRED_TAG = "user/-/state/com.google/starred"
internal const val FRESHRSS_LABEL_PREFIX = "user/-/label/"

private fun FreshRssCategoryDto.userTag(): String? {
    if (id.startsWith("user/-/state/com.google/")) {
        return null
    }

    return label?.ifBlank { null }
        ?: id
            .takeIf { it.startsWith(FRESHRSS_LABEL_PREFIX) }
            ?.removePrefix(FRESHRSS_LABEL_PREFIX)
            ?.takeIf { it.isNotBlank() }
}
