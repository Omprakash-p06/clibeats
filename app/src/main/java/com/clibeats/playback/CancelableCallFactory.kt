package com.clibeats.playback

import okhttp3.Call
import okhttp3.Request
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-DataSource OkHttp [Call.Factory] wrapper that tracks the active HTTP call so [cancelActive]
 * immediately aborts a blocked socket read during seeks, prebuffer preemption, or track changes
 * (< 1 ms instead of waiting up to the 20s read timeout).
 */
class CancelableCallFactory(
    private val delegate: Call.Factory,
) : Call.Factory {
    private val activeCall = AtomicReference<Call?>(null)

    override fun newCall(request: Request): Call {
        val call = delegate.newCall(request)
        activeCall.getAndSet(call)?.let { previous ->
            if (!previous.isCanceled()) previous.cancel()
        }
        return call
    }

    fun cancelActive() {
        activeCall.getAndSet(null)?.cancel()
    }
}
