@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.suqi8.coui.kmp.nav.core.NavBackStack
import io.github.suqi8.coui.kmp.nav.core.NavEntry
import io.github.suqi8.coui.kmp.nav.core.NavEntryBuilder
import io.github.suqi8.coui.kmp.nav.core.navBackStackOf
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * COUI 2.1.0's Android navigation reified helpers contain JVM 21 bytecode. Keep the app's
 * JVM 17 contract by invoking the same pinned, non-inline registration primitive. This is
 * deliberately scoped alongside the existing 2.1.0 overlay adapter; review both on upgrade.
 */
internal fun NavEntryBuilder.appEntry(route: AppRoute, content: @Composable () -> Unit) {
    appRouteEntry(route) { content() }
}

/** Parameterized destinations render their actual restored trip or audio key. */
internal fun NavEntryBuilder.appRouteEntry(route: AppRoute, content: @Composable (AppRoute) -> Unit) {
    register(route::class) { key ->
        NavEntry(key = key, contentKey = key, metadata = emptyMap()) { content(key as AppRoute) }
    }
}

@Composable
internal fun rememberAppBackStack(): NavBackStack {
    val saver = remember {
        val serializer = ListSerializer(AppRoute.serializer())
        Saver<NavBackStack, String>(
            save = { stack -> Json.encodeToString(serializer, stack.map { it as AppRoute }) },
            restore = { encoded ->
                val routes = Json.decodeFromString(serializer, encoded)
                navBackStackOf(*(routes.ifEmpty { listOf(AppRoute.Home) }).toTypedArray())
            },
        )
    }
    return rememberSaveable(saver = saver) { navBackStackOf(AppRoute.Home) }
}
