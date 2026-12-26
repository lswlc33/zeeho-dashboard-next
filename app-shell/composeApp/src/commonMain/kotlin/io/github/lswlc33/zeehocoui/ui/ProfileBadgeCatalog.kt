package io.github.lswlc33.zeehocoui.profile

/** Known 3.2 badge families. Families are matched by name; representative ids seed detail loads. */
internal data class ProfileBadgeCatalogEntry(
    val badgeId: String,
    val name: String,
    val badgeType: String,
) {
    val initialLevel: String get() = if (badgeType == "3") "0" else "1"
}

internal val profileBadgeCatalog: List<ProfileBadgeCatalogEntry> = listOf(
    ProfileBadgeCatalogEntry("1", "社区老熟人", "0"),
    ProfileBadgeCatalogEntry("5", "高光显眼包", "0"),
    ProfileBadgeCatalogEntry("9", "签到小劳模", "0"),
    ProfileBadgeCatalogEntry("13", "活动特种兵", "1"),
    ProfileBadgeCatalogEntry("17", "极核人脉王", "1"),
    ProfileBadgeCatalogEntry("21", "首席评论员", "1"),
    ProfileBadgeCatalogEntry("25", "社区赞斗士", "1"),
    ProfileBadgeCatalogEntry("29", "圈内小喇叭", "1"),
    ProfileBadgeCatalogEntry("33", "热门制造机", "1"),
    ProfileBadgeCatalogEntry("37", "人气侦察兵", "1"),
    ProfileBadgeCatalogEntry("41", "人气王", "1"),
    ProfileBadgeCatalogEntry("45", "骑行总里程", "2"),
    ProfileBadgeCatalogEntry("50", "连续骑行", "2"),
    ProfileBadgeCatalogEntry("54", "闻机骑舞", "2"),
    ProfileBadgeCatalogEntry("58", "通勤达人", "2"),
    ProfileBadgeCatalogEntry("62", "熬夜冠军", "2"),
    ProfileBadgeCatalogEntry("68", "妇女节限定", "3"),
    ProfileBadgeCatalogEntry("69", "愚人节限定", "3"),
    ProfileBadgeCatalogEntry("70", "劳动节限定", "3"),
    ProfileBadgeCatalogEntry("71", "儿童节限定", "3"),
    ProfileBadgeCatalogEntry("72", "端午节限定", "3"),
    ProfileBadgeCatalogEntry("73", "七夕节限定", "3"),
    ProfileBadgeCatalogEntry("74", "中秋节限定", "3"),
    ProfileBadgeCatalogEntry("79", "2026生日限定", "3"),
    ProfileBadgeCatalogEntry("80", "2027生日限定", "3"),
    ProfileBadgeCatalogEntry("81", "2028生日限定", "3"),
    ProfileBadgeCatalogEntry("82", "2029生日限定", "3"),
)

internal fun profileBadgeCatalogType(badgeId: String, name: String): String =
    profileBadgeCatalog.firstOrNull { it.badgeId == badgeId }?.badgeType
        ?: profileBadgeCatalog.firstOrNull { it.name == name }?.badgeType
        ?: ""
