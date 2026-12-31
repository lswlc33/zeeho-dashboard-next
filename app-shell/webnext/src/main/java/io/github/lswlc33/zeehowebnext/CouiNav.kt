package io.github.lswlc33.zeehowebnext

/**
 * 导航 key：把现有的字符串路由包成 NavDisplay 认识的 key。
 *
 * 只用 runtime 的 `NavKey`（不引 serialization 插件），所以这里自己实现
 * `equals`/`hashCode`——`NavDisplay` 靠 key 的相等性判断是不是同一目的地，
 * 用 data class 之外的类必须显式给。
 */
internal class CouiRoute(val id: String) : androidx.navigation3.runtime.NavKey {
    override fun equals(other: Any?): Boolean = other is CouiRoute && other.id == id
    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = "CouiRoute($id)"
}
