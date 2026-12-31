package io.github.lswlc33.zeehocoui.data

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Optional observer inherited only by the host's first refresh and its children. No request data. */
public abstract class StartupTiming : AbstractCoroutineContextElement(Key) {
    public companion object Key : CoroutineContext.Key<StartupTiming>

    public enum class Stage {
        REFRESH_STARTED, RESTORED, LIST_START, LIST_END, OWNER_LIST_END, ALL_LISTS, HOME_START, HOME_END,
        BATTERY_START, BATTERY_END, CORE_WAIT_END, GARAGE_LOCKED, GARAGE_COMMIT, GARAGE_SAVED, HOME_PUBLISHED,
        BATTERY_PUBLISHED, FIRST_DRAW, CACHE_DRAW, LIVE_DRAW, COMPLETE_DRAW, REFRESH_END
    }

    public abstract fun mark(stage: Stage)
}
