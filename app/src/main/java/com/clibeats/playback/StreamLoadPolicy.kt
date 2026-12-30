package com.clibeats.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException

internal class StreamVariantChanged : IOException("Cached audio uses a different stream format")

internal class StreamLookupFailed(cause: Throwable) : IOException("Playback URL lookup failed", cause)

/** Non-retryable bot-check block from YouTube: stop Media3/recovery loops and surface an actionable message. */
internal class StreamBotCheckFailed(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Give the app a chance to replace a rejected link instead of repeatedly opening it in Media3. */
@OptIn(UnstableApi::class)
internal class StreamLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        val status = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val stopRetrying =
            error is StreamVariantChanged ||
                error is StreamLookupFailed ||
                error is StreamBotCheckFailed ||
                status in rejectedLinks
        return if (stopRetrying) {
            C.TIME_UNSET
        } else {
            super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private companion object {
        val rejectedLinks =
            setOf(
                java.net.HttpURLConnection.HTTP_FORBIDDEN,
                java.net.HttpURLConnection.HTTP_NOT_FOUND,
                java.net.HttpURLConnection.HTTP_GONE,
            )
    }
}
