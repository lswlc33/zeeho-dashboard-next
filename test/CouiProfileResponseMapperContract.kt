package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

fun main() {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    fun obj(value: String) = Json.parseToJsonElement(value).jsonObject
    fun reply(value: String) = AppReply(ok = true, data = obj(value))
    fun ProfileModel.knownUser(): ProfileUserModel = requireNotNull(user)
    val account = AppAccount("fixture-account", "fixture-private-token", "fixture-user", name = "Local name")
    val base = AppState(accounts = listOf(account), currentAccountId = account.id, selectedVin = "fixture-vin")
    fun map(vararg replies: Pair<String, AppReply>) = profileModelFromResponses(base.copy(responses = mapOf(*replies)), "Display label", localDate = "2026-11-01")
    val empty = profileModelFromResponses(AppState(), "No account")
    expect(empty == ProfileModel(), "Fresh install has no account, readings or sample data")
    val noCurrent = profileModelFromResponses(base.copy(currentAccountId = "missing", responses = mapOf("user_info" to reply("""{"nickName":"stale"}"""))), "No account")
    expect(noCurrent.user == null && noCurrent.accounts.count == 1 && noCurrent.accounts.currentLabel.isEmpty(), "No current account cannot borrow stale profile")
    val missing = map()
    expect(missing.knownUser().nickname == "Local name", "Account display name is retained without exposing UID")
    expect(missing.accounts.currentLabel == "Display label" && missing.accounts.credentialSummary.isEmpty(), "Only supplied display label enters account summary")
    expect(missing.ride == ProfileRideModel(), "Missing ride response has no month, zero or duration")
    expect(missing.knownUser().serviceDaysLeft == null && missing.knownUser().serviceEndDate == "", "Missing service is unknown")
    expect(missing.knownUser().signDays == "—" && missing.knownUser().points == "—" && missing.knownUser().green == "—", "Missing statistics stay unknown")
    expect(map("signin_count" to reply("""{"data":{"signCount":"13"}}""")).knownUser().signDays == "13", "Wrapped sign count")
    expect(map("signin_info" to reply("""{"signCount":11}""")).knownUser().signDays == "11", "Calendar sign count")
    expect(map("signin_count" to reply("""{"count":0}"""), "signin_info" to reply("""{"signCount":11}""")).knownUser().signDays == "0", "Zero is authoritative")
    expect(map("signin_info" to reply("""{"uid":"other","signCount":11}""")).knownUser().signDays == "—", "Other user ignored")
    val full = map(
        "user_info" to reply("""{"uid":"fixture-user","nickName":"Remote name","avatar":"fixture-avatar","signature":"signature","score":12,"postsNum":3,"followCount":4,"fansCount":5}"""),
        "integral_total" to reply("""{"integralTotal":99}"""),
        "vehicle_home" to reply("""{"greenContribution":2.5}"""),
        "profile:analyse:2026-11" to reply("""{"month":"2026-11","rideMileage":82.5,"ridingTimeUnitMinute":90,"maxSpeed":60,"accelerationTimes":2,"brakesTimes":3,"extremeSpeedNumber":1}"""),
    )
    expect(full.knownUser().nickname == "Remote name" && full.knownUser().signature == "signature" && full.knownUser().avatarUrl == "fixture-avatar", "User metadata comes from successful user_info")
    expect(full.knownUser().points == "12", "Profile score wins over integral total exactly as Android")
    expect(full.knownUser().posts == "3" && full.knownUser().follows == "4" && full.knownUser().fans == "5", "Primary social keys map")
    expect(full.knownUser().green == "2.5", "Green contribution comes from vehicle_home")
    expect(full.ride == ProfileRideModel("2026-11", "82.5", "1h30m", "60", "2", "3", "1"), "Current Android ride fields map from the requested monthly analyse")
    for (name in listOf("nickName", "nickname", "userName", "username")) {
        val value = map("user_info" to reply("""{"data":{"userInfo":{"$name":"  Alias name  "}}}"""))
        expect(value.knownUser().nickname == "Alias name", "Supported Android name alias: $name")
    }
    val precedence = map("user_info" to reply("""{"nickName":"outer","data":{"nickname":"inner"}}"""))
    expect(precedence.knownUser().nickname == "inner", "Inner profile takes precedence over envelope metadata")
    for (uid in listOf("uid", "userId", "userid")) {
        expect(map("user_info" to reply("""{"$uid":"another-user","nickName":"Other"}""")).knownUser().nickname == "Local name", "Reject mismatched explicit identity alias: $uid")
        expect(map("user_info" to reply("""{"$uid":"fixture-user","nickName":"Own"}""")).knownUser().nickname == "Own", "Accept matching identity alias: $uid")
    }
    expect(map("user_info" to reply("""{"uid":"another-user","data":{"uid":"fixture-user","nickName":"Other envelope"}}""")).knownUser().nickname == "Local name", "Mismatch in any wrapper rejects the profile")
    val numericUid = account.copy(userid = "42")
    expect(profileModelFromResponses(base.copy(accounts = listOf(numericUid), responses = mapOf("user_info" to reply("""{"uid":42,"nickName":"Numeric own"}"""))), "Display label").knownUser().nickname == "Numeric own", "Numeric UID matches Android string normalization")
    val profileRecord = map("user_info" to reply("""{"id":"profile-record","nickName":"Record id","avatar":"fixture-avatar"}"""))
    expect(profileRecord.knownUser().nickname == "Record id" && profileRecord.knownUser().avatarUrl == "fixture-avatar", "Generic profile id is retained without acting as account identity")
    val sanitized = map("user_info" to reply("""{"nickname":7,"avatar":123,"signature":false,"postsNum":8,"data":{"nickName":"NULL","signature":"bad\u0001text"}}"""))
    expect(sanitized.knownUser().nickname == "Local name" && sanitized.knownUser().avatarUrl == "" && sanitized.knownUser().signature == "", "Text profile fields reject booleans, numeric text aliases, null and control characters")
    expect(sanitized.knownUser().posts == "8", "Numeric social metadata remains usable")
    for (id in listOf("user_info", "integral_total", "vehicle_home", "profile:analyse:2026-11", "signin_count", "service_recharge", "account_uid_like")) {
        val data = reply("""{"nickName":"Rejected","score":99,"integralTotal":99,"greenContribution":99,"rideMileage":99,"signCount":99,"serviceRechargeVehicleList":[{"lastUseDate":99}],"ps0004_01_004_VO":{"score":99}}""")
        expect(map(id to data.copy(ok = false)) == missing, "Rejected response is not displayed: $id")
        expect(map(id to data.copy(auth = true)) == missing, "Authentication-failed response is not displayed: $id")
    }
    expect(map("integral_total" to reply("""{"integralTotal":0}""")).knownUser().points == "0", "A reported zero remains a reported value")
    expect(map("integral_total" to reply("""{"integralTotal":"","availableIntegralTotal":6}""")).knownUser().points == "6", "Integral fallback uses Android availableIntegralTotal")
    val aliases = map(
        "user_info" to reply("""{"postCount":3,"attentionNum":4,"fans":5}"""),
        "vehicle_home" to reply("""{"green":6}"""),
        "signin_count" to reply("""{"count":7}"""),
    )
    expect(aliases.knownUser().posts == "3" && aliases.knownUser().follows == "4" && aliases.knownUser().fans == "5", "Android secondary social aliases map")
    expect(aliases.knownUser().green == "6" && aliases.knownUser().signDays == "7", "Android green and sign-in aliases map")
    // Vendor setting/other contract (legacy MODEL.user): followersNum = following, fansNum = fans.
    for (key in listOf("user_info", "profile:user_info")) {
        val following = map(key to reply("""{"uid":"fixture-user","nickName":"Own","postsNum":2,"followersNum":11,"fansNum":5}"""))
        expect(following.knownUser().follows == "11" && following.knownUser().fans == "5",
            "Vendor followersNum is following and stays separate from fansNum: $key")
        val zero = map(key to reply("""{"uid":"fixture-user","data":{"followersNum":0,"fansNum":7}}"""))
        expect(zero.knownUser().follows == "0" && zero.knownUser().fans == "7", "Reported following zero stays known: $key")
    }
    for (value in listOf("null", "\"\"", "\"null\"", "false", "{}", "[]")) {
        expect(map("user_info" to reply("""{"followersNum":$value,"fansNum":5}""")).knownUser().follows == "—",
            "Missing or invalid following is not converted to zero or fans: $value")
    }
    expect(map("user_info" to reply("""{"fansNum":5}""")).knownUser().follows == "—", "Fans alone do not supply following")
    for (voKey in listOf("ps0004_01_002_VO", "ps0004_01_004_VO")) {
        val stats = reply("""{"$voKey":{"uid":"fixture-user","followersNum":"9","fansNum":2},"ps0004_02_002_VO":{"tzList":[{"followersNum":99}]}}""")
        for (key in listOf("account_uid_like", "profile:account_uid_like")) {
            val fromStats = map(key to stats)
            expect(fromStats.knownUser().follows == "9" && fromStats.knownUser().fans == "2", "UID-stat extracts the own profile, not liked posts: $key/$voKey")
            for (rejected in listOf(stats.copy(ok = false), stats.copy(auth = true),
                reply("""{"$voKey":{"uid":"another-user","followersNum":99,"fansNum":99}}"""))) {
                expect(map(key to rejected).knownUser().follows == "—", "Rejected UID-stat cannot supply following: $key/$voKey")
            }
        }
    }
    val splitStats = reply("""{"ps0004_01_002_VO":{"uid":"fixture-user","nickName":"Primary VO","postsNum":2},"ps0004_01_004_VO":{"uid":"fixture-user","followersNum":13,"fansNum":6}}""")
    val statFallback = map("user_info" to reply("""{"uid":"fixture-user","nickName":"Own"}"""), "profile:account_uid_like" to splitStats)
    expect(statFallback.knownUser().nickname == "Own" && statFallback.knownUser().follows == "13" && statFallback.knownUser().fans == "6",
        "UID-stat _004 supplies missing statistics when user_info only has metadata")
    val primaryStats = map("profile:user_info" to reply("""{"uid":"fixture-user","followersNum":0,"fansNum":5}"""), "profile:account_uid_like" to splitStats)
    expect(primaryStats.knownUser().follows == "0" && primaryStats.knownUser().fans == "5", "Reported user_info statistics win over UID-stat fallback")
    val postsOnly = map("account_uid_like" to reply("""{"ps0004_02_002_VO":{"tzList":[{"followersNum":99,"fansNum":99}]}}"""))
    expect(postsOnly.knownUser().follows == "—" && postsOnly.knownUser().fans == "—", "Liked post statistics cannot supply own profile statistics")
    for (rejected in listOf(reply("""{"uid":"fixture-user","followersNum":99}""").copy(ok = false),
        reply("""{"uid":"fixture-user","followersNum":99}""").copy(auth = true),
        reply("""{"uid":"another-user","followersNum":99}"""),
        reply("""{"uid":"another-user","data":{"uid":"fixture-user","followersNum":99}}"""))) {
        expect(map("profile:user_info" to rejected).knownUser().follows == "—", "Failed or wrong-account following is rejected")
    }
    val vo = map("account_uid_like" to reply("""{"ps0004_01_002_VO":{"nickName":"Primary VO","postsNum":2},"ps0004_01_004_VO":{"nickName":"Fallback VO","avatar":"fallback-avatar","signature":"fallback-signature","followCount":3,"followersNum":4,"fansCount":5,"fansNum":6}}"""))
    expect(vo.knownUser().nickname == "Primary VO" && vo.knownUser().posts == "2", "Profile response then _002 VO then _004 VO selection is preserved")
    expect(vo.knownUser().avatarUrl == "fallback-avatar" && vo.knownUser().signature == "fallback-signature", "Missing metadata falls back to _004 VO")
    expect(vo.knownUser().follows == "3" && vo.knownUser().fans == "6", "Existing followCount and fansNum alias priorities are preserved")
    val service = map("service_recharge" to reply("""{"serviceRechargeVehicleList":[{"vinNo":"another-vin","rechargeEndDate":"2027-01-01","lastUseDate":9},{"vinNo":"fixture-vin","rechargeEndTime":"2027-02-03T12:30:00","lastUseDate":"12"}]}"""))
    expect(service.knownUser().serviceEndDate == "2027-02-03" && service.knownUser().serviceDaysLeft == 12, "Service selects VIN, uses date alias and explicit remaining days")
    val serviceFirst = map("service_recharge" to reply("""{"serviceRechargeVehicleList":[{"vinNo":"another-vin","rechargeEndDate":"2027-01-01"}]}"""))
    expect(serviceFirst.knownUser().serviceEndDate == "" && serviceFirst.knownUser().serviceDaysLeft == null, "A different vehicle never supplies the selected vehicle service")
    for ((minutes, expected) in listOf("35.9" to "35m", "60" to "1h", "61" to "1h1m", "0" to "—", "-1" to "—", "NaN" to "—", "Infinity" to "—")) {
        expect(map("profile:analyse:2026-11" to reply("""{"ridingTime":"$minutes"}""")).ride.duration == expected, "Minute duration mapping: $minutes")
    }
    expect(map("profile:analyse:2026-11" to reply("""{"ridingTimeUnitMinute":"bad","ridingTime":9}""")).ride.duration == "9m", "Invalid primary duration uses Android ridingTime fallback")
    expect(map("profile:analyse:2026-11" to reply("""{"brakesTimes":0,"extremeSpeedNumber":-1}""")).ride.let { it.brakes == null && it.overspeed == null }, "Optional nonpositive ride metrics remain absent")
    expect(map("profile:analyse:2026-11" to reply("""{"brakesTimes":"NaN","extremeSpeedNumber":"Infinity"}""")).ride.let { it.brakes == null && it.overspeed == null }, "Optional nonfinite ride metrics remain absent")
    val unrelated = map("user_info" to reply("""{"points":55,"post":55,"followers":55}"""), "profile:analyse:2026-11" to reply("""{"mileage":55,"duration":55,"topSpeed":55}"""))
    expect(unrelated.knownUser().points == "—" && unrelated.knownUser().posts == "—" && unrelated.knownUser().follows == "—" && unrelated.ride == ProfileRideModel(month = "2026-11"), "Unknown fields do not become readings; requested month remains known")
    expect(!full.toString().contains("fixture-private-token") && !full.toString().contains("fixture-user"), "Mapper diagnostics do not expose native credentials or UID")
    val vehicle = AppVehicle("fixture-vin", "Vehicle label", account.id)
    val vehicleBase = base.copy(vehicles = listOf(vehicle), selectedVehicleAccountId = account.id)
    val vehicleHome = reply("""{"vehicleType":"Vehicle type","activationDate":"2025-01-02","iotProperties":[{"identify":"OTHER","value":"ignore"},{"identify":"TBOX_Firmware","value":"firmware-value"}]}""")
    val withVehicle = profileModelFromResponses(vehicleBase.copy(responses = mapOf("vehicle_home" to vehicleHome)), "Display label")
    expect(withVehicle.vehicle == ProfileVehicleModel("Vehicle label", "Vehicle type", "fixture-vin", "firmware-value", "2025-01-02"), "Vehicle properties use the Android type, T-Box and activation fields")
    val unknownVehicle = profileModelFromResponses(vehicleBase, "Display label").vehicle
    expect(unknownVehicle.name == "Vehicle label" && unknownVehicle.vin == "fixture-vin" && unknownVehicle.model.isEmpty() && unknownVehicle.cloudBoxVersion.isEmpty() && unknownVehicle.activationDate.isEmpty(), "Missing vehicle measurements are not fabricated from membership data")
    for (rejected in listOf(vehicleHome.copy(ok = false), vehicleHome.copy(auth = true))) {
        expect(profileModelFromResponses(vehicleBase.copy(responses = mapOf("vehicle_home" to rejected)), "Display label").vehicle == unknownVehicle, "Failed vehicle response retains membership only")
    }
    expect(profileModelFromResponses(vehicleBase.copy(selectedVehicleAccountId = "different-owner", responses = mapOf("vehicle_home" to vehicleHome)), "Display label").vehicle == ProfileVehicleModel(), "Wrong-owner same-VIN membership never populates the profile")
    expect(profileModelFromResponses(vehicleBase.copy(currentAccountId = "missing", responses = mapOf("vehicle_home" to vehicleHome)), "Display label").vehicle == ProfileVehicleModel(), "No account cannot borrow a retained vehicle response")
    expect(!withVehicle.toString().contains("fixture-vin") && !withVehicle.toString().contains("Vehicle label"), "Vehicle profile diagnostics redact VIN and name")
    val unnamed = base.copy(accounts = listOf(account.copy(name = "", confirmedName = "")))
    val ownReply = reply("""{"uid":"fixture-user","data":{"userInfo":{"nickname":"Verified name"}}}""")
    val signedIn = profileModelFromResponses(unnamed.copy(responses = mapOf("user_info" to ownReply)),
        "Current account", credentialPresent = true, credentialPresentLabel = "Set")
    expect(signedIn.accounts.currentLabel == "Verified name", "Account card uses the same verified nickname as the profile header")
    expect(signedIn.accounts.credentialSummary == "Set", "A present credential cannot render the missing fallback")
    expect(!signedIn.accounts.credentialSummary.contains(account.token), "Credential content is never projected")
    expect(profileModelFromResponses(unnamed, "Current account", false, "Set").accounts.credentialSummary.isEmpty(),
        "Absent credentials retain the missing fallback")
    expect(profileModelFromResponses(AppState(), "Current account", true, "Set") == ProfileModel(),
        "No current account cannot borrow credential presence")
    for (rejected in listOf(ownReply.copy(ok = false), ownReply.copy(auth = true),
        reply("""{"uid":"another-user","nickName":"Other name"}"""))) {
        expect(profileModelFromResponses(unnamed.copy(responses = mapOf("user_info" to rejected)),
            "Current account").accounts.currentLabel == "Current account",
            "Rejected profile names cannot enter the account card")
    }
    expect(full.accounts.currentLabel == "Remote name" && vo.accounts.currentLabel == "Primary VO",
        "Account card uses verified user_info and supported social fallback names")
    val configs = reply("""{"data":{"userGrowthTaskConfigList":[
        {"taskName":"Fixture","taskDescription":"First","taskDesc":"Legacy","singleGrowthValue":8},
        {"taskName":"Fixture","taskDescription":"First","singleGrowthValue":8},
        {"taskName":"Fixture","taskDescription":"Second","singleGrowthValue":8},
        {"taskName":"Hidden","ifEnable":0}
    ]}}""")
    val tasks = requireNotNull(profileGrowthTasks(configs))
    expect(tasks.map { it.growthTaskDescription() } == listOf("First", "Second"), "Use task descriptions, deduplicate configurations, omit disabled tasks")
    val history = reply("""{"rows":[
        {"taskName":"Fixture","createDate":"2030-02-02","singleGrowthValue":8,"totalGrowthValue":16},
        {"taskName":"Fixture","createDate":"2030-02-01","singleGrowthValue":8,"totalGrowthValue":8}
    ]}""")
    val entries = requireNotNull(profileGrowthHistory(history))
    expect(entries.map { it.text("createDate") } == listOf("2030-02-02", "2030-02-01"), "Preserve repeated rewards in server order")
    expect(profileSignedGrowth(entries.first().text("singleGrowthValue")) == "+8" && profileSignedGrowth("-2") == "-2", "Use signed growth per event")
    val fullCatalog = AppReply(ok = true, data = buildJsonArray {
        repeat(12) { index -> add(buildJsonObject {
            put("taskName", "Task $index")
            put("taskDescription", "Description $index")
            put("taskType", (index % 4 + 1).toString())
            put("singleGrowthValue", 1)
            put("ifEnable", 1)
        }) }
    })
    val allTasks = requireNotNull(profileGrowthTasks(fullCatalog))
    expect(allTasks.size == 12 && allTasks.map { it.text("taskType") }.toSet() == setOf("1", "2", "3", "4"), "Read the full unpaged task catalog across task types")
    expect(profileGrowthTasks(AppReply(ok = true, data = JsonArray(emptyList())))?.isEmpty() == true, "Keep empty catalog distinct from request failure")
    expect(profileGrowthTasks(history) == null && profileGrowthHistory(configs) == null, "Do not substitute task configuration for history or vice versa")
    expect(profileGrowthHistory(history.copy(auth = true)) == null && profileGrowthTasks(configs.copy(ok = false)) == null, "Ignore unavailable growth responses")
    expect(profileGrowthHistory(reply("""{"rows":[]}"""))?.isEmpty() == true, "Keep empty growth history distinct from failure")
    expect(base.responses.isEmpty(), "Projection never mutates repository state")
    println("PASS production profile response mapper: $checks field/alias/identity/unknown/success-only assertions")
}
