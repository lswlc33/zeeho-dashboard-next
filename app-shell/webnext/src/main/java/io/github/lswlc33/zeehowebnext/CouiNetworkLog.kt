package io.github.lswlc33.zeehowebnext

/** Converts a captured scope to metadata-only journal operations; never receives request payloads. */
internal object CouiNetworkLog {
    fun request(scope: AppLog.Scope, endpoint: CouiEndpoint): CouiRequestObservation {
        val log = AppLog.startNetwork(scope, endpoint.id, endpoint.method)
        return object : CouiRequestObservation {
            override fun executing() = log.executing()
            override fun sent() = log.sent()
            override fun headers(status: Int) = log.headers(status)
            override fun complete(code: String, ok: Boolean, unknown: Boolean) = log.complete(code, ok, unknown)
            override fun failed(reason: String) = log.failed(reason)
            override fun cancelled() = log.cancelled()
            override fun timeout() = log.timeout()
            override fun rejected() = log.rejected()
            override fun adopted() = log.adopted()
            override fun discarded() = log.discarded()
        }
    }
}
