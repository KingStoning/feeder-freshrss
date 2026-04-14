package com.nononsenseapps.feeder.sync.freshrss

import com.nononsenseapps.feeder.util.Either
import com.nononsenseapps.feeder.util.left
import com.nononsenseapps.feeder.util.right
import com.nononsenseapps.feeder.util.sloppyLinkToStrictURL
import java.net.URI
import java.net.URL

fun normalizeFreshRssApiUrl(rawInput: String): Either<FreshRssFailure, URL> {
    val trimmed = rawInput.trim()
    if (trimmed.isBlank()) {
        return FreshRssFailure.InvalidServerAddress(
            rawInput = rawInput,
            message = "Server address is blank",
        ).left()
    }

    val candidateUrl =
        try {
            sloppyLinkToStrictURL(trimmed)
        } catch (e: Exception) {
            return FreshRssFailure.InvalidServerAddress(
                rawInput = rawInput,
                message = e.message ?: "Invalid server address",
            ).left()
        }

    if (candidateUrl.host.isNullOrBlank()) {
        return FreshRssFailure.InvalidServerAddress(
            rawInput = rawInput,
            message = "Server address is missing a host",
        ).left()
    }

    if (candidateUrl.protocol !in setOf("http", "https")) {
        return FreshRssFailure.InvalidServerAddress(
            rawInput = rawInput,
            message = "FreshRSS server address must use http or https",
        ).left()
    }

    val rawPath = candidateUrl.path.orEmpty().trim()
    val normalizedPath =
        when {
            rawPath.isBlank() || rawPath == "/" -> "/api/greader.php"
            "greader.php" in rawPath ->
                rawPath.substringBefore("greader.php") + "greader.php"

            else -> rawPath.trimEnd('/') + "/api/greader.php"
        }.replace(Regex("/{2,}"), "/")

    return try {
        URI(
            candidateUrl.protocol,
            candidateUrl.userInfo,
            candidateUrl.host,
            candidateUrl.port,
            normalizedPath,
            null,
            null,
        ).toURL().right()
    } catch (e: Exception) {
        FreshRssFailure.InvalidServerAddress(
            rawInput = rawInput,
            message = e.message ?: "Invalid server address",
        ).left()
    }
}
