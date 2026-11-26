package io.github.lswlc33.zeehowebnext

/** 根路由固定保留；重复打开已有页面回到该层，系统返回与顶栏返回共用一次弹栈。 */
internal object CouiRoutePolicy {
    fun open(history: List<String>, route: String): List<String> {
        val stack = history.takeIf { it.firstOrNull() == "" } ?: listOf("")
        if (route.isEmpty()) return listOf("")
        if (stack.last() == route) return stack
        val index = stack.indexOf(route)
        return if (index >= 0) stack.take(index + 1) else stack + route
    }
    fun back(history: List<String>): List<String> =
        if (history.size > 1 && history.first() == "") history.dropLast(1) else listOf("")
}
