package io.github.lswlc33.zeehowebnext

/** 把作用域转成日志操作；默认只写元数据，详细模式开启且调用方主动提供时才写头/正文。 */
internal object CouiNetworkLog {
    fun request(scope: AppLog.Scope, endpoint: CouiEndpoint): CouiRequestObservation {
        val log = AppLog.startNetwork(scope, endpoint.id, endpoint.method, endpoint.path)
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
            override fun detail(headers: Map<String, String>, body: String?) {
                log.detailHeaders(java.util.LinkedHashMap(headers))
                log.detailBody(body)
            }
            override fun detailResponse(body: String?) = log.detailResponse(body)
        }
    }
}
