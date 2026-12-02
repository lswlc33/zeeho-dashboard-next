package io.github.lswlc33.zeehowebnext

import com.example.carwithin.CarLifeKeyAction
import com.example.carwithin.CarLifeKeyBinding

internal val CarLifeKeyBinding.label: Int
    get() = when (this) {
        CarLifeKeyBinding.UP -> R.string.cl_keys_up
        CarLifeKeyBinding.DOWN -> R.string.cl_keys_down
        CarLifeKeyBinding.SET -> R.string.cl_keys_set
        CarLifeKeyBinding.BACK -> R.string.cl_keys_back
        CarLifeKeyBinding.STAR_TAP -> R.string.cl_keys_star_tap
        CarLifeKeyBinding.STAR_DOUBLE -> R.string.cl_keys_star_double
        CarLifeKeyBinding.STAR_HOLD -> R.string.cl_keys_star_hold
    }

internal val CarLifeKeyAction.label: Int
    get() = when (this) {
        CarLifeKeyAction.NONE -> R.string.cl_keys_action_none
        CarLifeKeyAction.UP -> R.string.cl_keys_action_up
        CarLifeKeyAction.DOWN -> R.string.cl_keys_action_down
        CarLifeKeyAction.SELECT -> R.string.cl_keys_action_select
        CarLifeKeyAction.BACK -> R.string.cl_keys_action_back
        CarLifeKeyAction.HOME -> R.string.cl_keys_action_home
        CarLifeKeyAction.PLAY_PAUSE -> R.string.cl_keys_action_play_pause
        CarLifeKeyAction.VOICE -> R.string.cl_keys_action_voice
        CarLifeKeyAction.PREVIOUS -> R.string.cl_keys_action_previous
        CarLifeKeyAction.NEXT -> R.string.cl_keys_action_next
    }
