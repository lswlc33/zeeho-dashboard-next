package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import io.github.lswlc33.zeehocoui.data.AppCredentials
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import kotlinx.serialization.json.*

/** Only these three explicit authentication operations are exposed to the shared page. */
public interface PhoneLoginHostPort {
    public val supported: Boolean
    public fun nowMillis(): Long
    public fun uptimeMillis(): Long
    public suspend fun fetchCaptcha(phone: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): PhoneLoginCaptcha
    public suspend fun sendSms(phone: String, captcha: PhoneLoginCaptcha, track: PhoneLoginTrack,
        owner: AppFeatureIdentity, isCurrent: () -> Boolean)
    public suspend fun login(phone: String, code: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): String
}

public val LocalPhoneLoginHostPort = staticCompositionLocalOf<PhoneLoginHostPort> { UnsupportedPhoneLoginHostPort }

private object UnsupportedPhoneLoginHostPort : PhoneLoginHostPort {
    override val supported: Boolean = false
    override fun nowMillis(): Long = 0L
    override fun uptimeMillis(): Long = 0L
    override suspend fun fetchCaptcha(phone: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): PhoneLoginCaptcha = unavailable()
    override suspend fun sendSms(phone: String, captcha: PhoneLoginCaptcha, track: PhoneLoginTrack,
        owner: AppFeatureIdentity, isCurrent: () -> Boolean): Unit = unavailable()
    override suspend fun login(phone: String, code: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): String = unavailable()
    private fun unavailable(): Nothing = throw AppFailure("PHONE_LOGIN_UNSUPPORTED")
}

/** In-memory image challenge; neither images nor the challenge id belong in saved state or logs. */
public class PhoneLoginCaptcha(
    public val id: String,
    public val background: ImageBitmap,
    public val piece: ImageBitmap,
    public val sliderWidth: Int,
    public val sliderHeight: Int,
    public val pieceY: Int,
) {
    init {
        require(id.isNotBlank() && id.length <= 1024)
        require(background.width == 720 && background.height == 360 && piece.height == 360 && piece.width in 1..719)
        require(sliderWidth in 1..720 && sliderHeight in 1..360 && pieceY in 0..359)
    }
    public val stripWidth: Float get() = piece.width.toFloat() * 360f / piece.height
    public val maxLeft: Int get() = (720 - piece.width).coerceAtLeast(0)
    override fun toString(): String = "PhoneLoginCaptcha(redacted)"
}

public data class PhoneLoginSample(val type: String, val x: Int, val elapsed: Long) {
    override fun toString(): String = "PhoneLoginSample(redacted)"
}

public class PhoneLoginTrack(public val startTime: Long, public val endTime: Long, samples: List<PhoneLoginSample>) {
    public val samples: List<PhoneLoginSample> = samples.toList()
    override fun toString(): String = "PhoneLoginTrack(redacted)"
}

/** Vendor request fields mirror CouiPhoneLoginPage. There is no inferred gap or generated movement. */
public object PhoneLoginProtocol {
    public fun validPhone(value: String): Boolean = Regex("1[3-9][0-9]{9}").matches(value)
    public fun validCode(value: String): Boolean = value.length in 4..8 && value.all { it in '0'..'9' }
    public fun captchaBody(phone: String): JsonObject {
        if (!validPhone(phone)) throw AppFailure("PHONE_LOGIN_PHONE_INVALID")
        return buildJsonObject { put("phone", phone) }
    }
    public fun loginBody(phone: String, code: String): JsonObject {
        if (!validPhone(phone) || !validCode(code)) throw AppFailure("PHONE_LOGIN_CODE_INVALID")
        return buildJsonObject {
            put("phone", phone); put("authCode", code)
            put("province", ""); put("city", ""); put("latitude", ""); put("longitude", ""); put("referralCode", "")
        }
    }
    public fun smsBody(phone: String, captcha: PhoneLoginCaptcha, track: PhoneLoginTrack): JsonObject =
        smsBody(phone, captcha.id, captcha.sliderWidth, captcha.sliderHeight, captcha.pieceY, captcha.maxLeft, track)

    public fun smsBody(phone: String, captchaId: String, sliderWidth: Int, sliderHeight: Int,
        pieceY: Int, maxLeft: Int, track: PhoneLoginTrack): JsonObject {
        if (!validPhone(phone) || captchaId.isBlank() || captchaId.length > 1024 ||
            sliderWidth !in 1..720 || sliderHeight !in 1..360 || pieceY !in 0..359 || maxLeft !in 1..719 ||
            track.startTime < 0 || track.endTime < track.startTime || track.endTime - track.startTime > 600_000 ||
            track.samples.size !in 2..4096 || track.samples.first().type != "down" || track.samples.first().elapsed != 0L ||
            track.samples.last().type != "up" || track.samples.withIndex().any { (index, sample) ->
                sample.x !in 0..maxLeft || sample.elapsed < 0 || sample.elapsed > 600_000 ||
                    index in 1 until track.samples.lastIndex && sample.type != "move" ||
                    index > 0 && sample.elapsed < track.samples[index - 1].elapsed
            }) throw AppFailure("PHONE_LOGIN_TRACK_INVALID")
        return buildJsonObject {
            put("areaCode", "86"); put("phone", phone); put("imageCaptchaId", captchaId)
            put("imageCaptchaTrackBO", buildJsonObject {
                put("bgImageWidth", 720); put("bgImageHeight", 360)
                put("sliderImageWidth", sliderWidth); put("sliderImageHeight", sliderHeight)
                put("startSlidingTime", track.startTime.toString()); put("endSlidingTime", track.endTime.toString())
                put("trackList", buildJsonArray { track.samples.forEach { sample -> add(buildJsonObject {
                    put("t", sample.elapsed); put("type", sample.type); put("x", sample.x); put("y", pieceY)
                }) } })
            })
        }
    }
    public fun accessToken(data: JsonObject): String {
        fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val token = (data["tokenInfo"] as? JsonObject)?.text("access_token").orEmpty()
            .ifBlank { data.text("access_token").ifBlank { data.text("token") } }
        if (!AppCredentials.validToken(token) || token == "null") throw AppFailure("PHONE_LOGIN_NO_TOKEN")
        return token
    }
}
