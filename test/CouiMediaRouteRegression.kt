package io.github.lswlc33.zeehowebnext

fun main() {
    var checks = 0
    val failures = mutableListOf<String>()
    fun expect(label: String, actual: Any?, expected: Any?) {
        checks++
        if (actual != expected) failures += "$label: expected <$expected>, got <$actual>"
    }

    // Synthetic resource ID; these calls never start media, Android or network work.
    val audio = CouiRoutePolicy.open(listOf(""), "audio")
    expect("audio entry", audio, listOf("", "audio"))
    val local = CouiRoutePolicy.open(audio, "sound_apply")
    expect("local sound opens", local, listOf("", "audio", "sound_apply"))
    expect("local sound returns to audio", CouiRoutePolicy.back(local), audio)
    expect("restored local sound pops one layer",
        CouiRoutePolicy.back(listOf("", "audio", "sound_apply")), listOf("", "audio"))
    expect("local sound repeat deduplicates", CouiRoutePolicy.open(local, "sound_apply"), local)
    val resourceRoute = CouiRoutePolicy.soundApply("123456")
    expect("resource sound route", resourceRoute, "sound_apply/123456")
    val slotted = CouiRoutePolicy.soundApply("123456", 4)
    expect("selection carries slot", slotted, "sound_apply/123456/4")
    expect("slotted route retains resource", CouiRoutePolicy.soundApplyArgs(slotted), "123456")
    expect("slotted route retains slot", CouiRoutePolicy.soundApplySlot(slotted), 4)
    expect("slotted route opens", CouiRoutePolicy.open(audio, slotted), audio + slotted)
    expect("slotted route returns", CouiRoutePolicy.back(audio + slotted), audio)
    expect("plain resource has no slot", CouiRoutePolicy.soundApplySlot(resourceRoute), null)
    for (invalid in listOf("sound_apply/123456/0", "sound_apply/123456/5", "sound_apply/123456/4/extra", "sound_apply/x/4")) {
        expect("reject malformed resource route $invalid", CouiRoutePolicy.soundApplyArgs(invalid), null)
        expect("reject malformed slot route $invalid", CouiRoutePolicy.soundApplySlot(invalid), null)
    }
    val resource = CouiRoutePolicy.open(audio, resourceRoute)
    expect("resource sound opens", resource, listOf("", "audio", "sound_apply/123456"))
    expect("resource sound keeps resource ID", CouiRoutePolicy.soundApplyArgs(resource.last()), "123456")
    expect("resource sound returns to audio", CouiRoutePolicy.back(resource), audio)
    expect("restored resource sound pops one layer",
        CouiRoutePolicy.back(listOf("", "audio", "sound_apply/123456")), listOf("", "audio"))
    expect("resource sound repeat deduplicates", CouiRoutePolicy.open(resource, resourceRoute), resource)
    val nested = CouiRoutePolicy.open(local, resourceRoute)
    expect("opening resource preserves local sound", nested,
        listOf("", "audio", "sound_apply", "sound_apply/123456"))
    expect("resource returns one layer to local sound", CouiRoutePolicy.back(nested), local)
    expect("opening earlier local sound truncates stack", CouiRoutePolicy.open(nested, "sound_apply"), local)
    expect("opening audio truncates sound stack", CouiRoutePolicy.open(nested, "audio"), audio)

    val wallpapers = CouiRoutePolicy.open(listOf(""), "wallpapers")
    expect("wallpaper entry", wallpapers, listOf("", "wallpapers"))
    val experimental = CouiRoutePolicy.open(wallpapers, "wallpaper_experimental")
    expect("experimental wallpaper opens", experimental,
        listOf("", "wallpapers", "wallpaper_experimental"))
    expect("experimental wallpaper returns to wallpapers", CouiRoutePolicy.back(experimental), wallpapers)
    expect("experimental wallpaper repeat deduplicates",
        CouiRoutePolicy.open(experimental, "wallpaper_experimental"), experimental)
    val accounts = CouiRoutePolicy.open(experimental, "accounts")
    expect("opening child preserves experimental wallpaper", accounts,
        listOf("", "wallpapers", "wallpaper_experimental", "accounts"))
    expect("child returns one layer to experimental wallpaper", CouiRoutePolicy.back(accounts), experimental)
    expect("restored child preserves experimental wallpaper",
        CouiRoutePolicy.back(listOf("", "wallpapers", "wallpaper_experimental", "accounts")),
        listOf("", "wallpapers", "wallpaper_experimental"))
    expect("opening earlier experimental wallpaper truncates stack",
        CouiRoutePolicy.open(accounts, "wallpaper_experimental"), experimental)

    val ordinary = listOf("", "tasks", "automation", "logs")
    expect("ordinary routes preserve history", CouiRoutePolicy.open(listOf("", "tasks", "automation"), "logs"), ordinary)
    expect("ordinary back pops one layer", CouiRoutePolicy.back(ordinary), listOf("", "tasks", "automation"))
    expect("ordinary repeated top deduplicates", CouiRoutePolicy.open(ordinary, "logs"), ordinary)
    expect("ordinary earlier route truncates", CouiRoutePolicy.open(ordinary, "tasks"), listOf("", "tasks"))
    for (history in listOf(emptyList(), listOf("orphan", "audio"))) {
        expect("missing root open resets history $history", CouiRoutePolicy.open(history, "sound_apply"), listOf("", "sound_apply"))
        expect("missing root back resets history $history", CouiRoutePolicy.back(history), listOf(""))
    }
    expect("open root clears sound history", CouiRoutePolicy.open(nested, ""), listOf(""))
    expect("open root clears wallpaper history", CouiRoutePolicy.open(accounts, ""), listOf(""))
    expect("back at root preserves root", CouiRoutePolicy.back(listOf("")), listOf(""))
    expect("audio returns to root", CouiRoutePolicy.back(audio), listOf(""))
    expect("wallpapers return to root", CouiRoutePolicy.back(wallpapers), listOf(""))

    check(failures.isEmpty()) { failures.joinToString("\n", prefix = "Media route regression failed:\n") }
    println("PASS $checks production media route assertions (offline open/back)")
}
