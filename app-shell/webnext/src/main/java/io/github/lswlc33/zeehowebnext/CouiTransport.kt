package io.github.lswlc33.zeehowebnext

/** 网络边界只接收已捕获身份的单次请求，便于用离线回执验证切车期间的真实仓库逻辑。 */
internal fun interface CouiTransport {
    suspend fun execute(request: CouiApi.Request): CouiReply
}
