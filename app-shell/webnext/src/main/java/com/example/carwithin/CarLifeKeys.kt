package com.example.carwithin

// CarLife hard-key values belong to the projection channel, independently of Android KeyEvent codes.
internal enum class CarLifeKeyAction(val wireCode: Int) {
    NONE(0), UP(0x07), DOWN(0x06), SELECT(0x14), BACK(0x0e), HOME(0x1e),
    PLAY_PAUSE(-1), VOICE(0x21), PREVIOUS(0x0f), NEXT(0x10),
}

internal enum class CarLifeKeyBinding(val defaultAction: CarLifeKeyAction) {
    UP(CarLifeKeyAction.UP), DOWN(CarLifeKeyAction.DOWN), SET(CarLifeKeyAction.SELECT),
    BACK(CarLifeKeyAction.BACK), STAR_TAP(CarLifeKeyAction.HOME),
    STAR_DOUBLE(CarLifeKeyAction.PLAY_PAUSE), STAR_HOLD(CarLifeKeyAction.VOICE),
}

/** Called on the main looper. Media system keys have no press/release marker. */
internal class CarLifeKeys(
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val action: (CarLifeKeyBinding) -> CarLifeKeyAction,
    private val send: (CarLifeKeyAction) -> Unit,
    private val exit: () -> Unit,
) {
    private var repeatKey = 0
    private var repeats = 0
    private var starDown = false
    private var starLong = false
    private var starWaiting = false
    private var setDown = false
    private var backDown = false
    private var backLong = false
    private var echoKey = 0
    private var echoAt = 0L

    private fun send(binding: CarLifeKeyBinding) = send(action(binding))
    private val starTap = Runnable { starWaiting = false; send(CarLifeKeyBinding.STAR_TAP) }
    private val starHold = Runnable { starLong = true; send(CarLifeKeyBinding.STAR_HOLD) }
    private val backHold = Runnable { backLong = true; exit() }
    private val repeat = object : Runnable {
        override fun run() {
            if (repeatKey == 0 || repeats++ >= 30) return
            send(if (repeatKey == 0x1050) CarLifeKeyBinding.UP else CarLifeKeyBinding.DOWN)
            post(this, 150)
        }
    }

    fun handle(code: Int, type: Int, now: Long) {
        if (type == 4) {
            if (code != 0x0412 && code != 0x0414) return
            if (echoKey == code && now - echoAt <= 550) {
                echoKey = 0
                return
            }
            echoKey = code
            echoAt = now
            if (code == 0x0412) send(CarLifeKeyAction.HOME)
            else if (!backDown) send(CarLifeKeyBinding.BACK)
            return
        }
        val down = type == 1 || type == 2
        if (!down && type != 0) return
        when (code) {
            0x0414, 0x1020, 0x2012 -> if (down && !backDown) {
                backDown = true
                backLong = false
                post(backHold, 600)
            } else if (!down && backDown) {
                cancel(backHold)
                backDown = false
                if (!backLong) send(CarLifeKeyBinding.BACK)
            }
            0x1030 -> if (down && !starDown) {
                starDown = true
                starLong = false
                if (starWaiting) {
                    cancel(starTap)
                    starWaiting = false
                    starLong = true
                    send(CarLifeKeyBinding.STAR_DOUBLE)
                } else {
                    post(starHold, 450)
                }
            } else if (!down && starDown) {
                starDown = false
                cancel(starHold)
                if (!starLong) {
                    if (action(CarLifeKeyBinding.STAR_DOUBLE) == CarLifeKeyAction.NONE) send(CarLifeKeyBinding.STAR_TAP)
                    else {
                        starWaiting = true
                        post(starTap, 280)
                    }
                }
            }
            0x1050, 0x1051 -> if (down && repeatKey != code) {
                cancel(repeat)
                val mapped = action(if (code == 0x1050) CarLifeKeyBinding.UP else CarLifeKeyBinding.DOWN)
                send(mapped)
                repeatKey = code
                repeats = 0
                if (mapped == CarLifeKeyAction.UP || mapped == CarLifeKeyAction.DOWN) post(repeat, 400)
            } else if (!down && repeatKey == code) {
                repeatKey = 0
                cancel(repeat)
            }
            0x1070 -> {
                if (down && !setDown) send(CarLifeKeyBinding.SET)
                setDown = down
            }
        }
    }

    fun reset() {
        cancel(repeat)
        cancel(starTap)
        cancel(starHold)
        cancel(backHold)
        repeatKey = 0
        setDown = false
        starDown = false
        starWaiting = false
        backDown = false
        echoKey = 0
    }
}
