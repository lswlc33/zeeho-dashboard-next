package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaMallPage(route: String, state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    var screen by remember { mutableStateOf(route.substringAfter('/', "browse")) }
    var orderFilter by remember { mutableStateOf(0) }
    var addressEditor by remember { mutableStateOf(false) }
    var receiver by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var province by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var region by remember { mutableStateOf("") }
    var street by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    val title = when {
        addressEditor -> Res.string.media_cmall_add_address
        screen == "cart" -> Res.string.media_cmall_cart
        screen == "addresses" -> Res.string.media_cmall_addresses
        screen == "orders" -> Res.string.media_cmall_my_orders
        screen == "ledger" -> Res.string.media_cmall_ledger
        else -> Res.string.media_cmall_title
    }
    AndroidMediaFloatingPage(title = stringResource(title), modifier = modifier,
        onBack = { if (addressEditor) addressEditor = false else if (screen != "browse") screen = "browse" else onBack() },
        actions = {
            IconButton(onClick = { reason = Res.string.media_mall_unavailable }) { Icon(COUIIcons.Refresh, stringResource(Res.string.media_cm_refresh)) }
            if (screen == "browse") {
                IconButton(onClick = { screen = "cart" }) { Icon(MallCartIcon, stringResource(Res.string.media_cmall_cart)) }
                IconButton(onClick = { screen = "orders" }) { Icon(MallOrderIcon, stringResource(Res.string.media_cmall_my_orders)) }
                IconButton(onClick = { screen = "ledger" }) { Icon(MallLedgerIcon, stringResource(Res.string.media_cmall_ledger)) }
            }
        },
        topBarBottomContent = {
            if (!addressEditor && screen == "browse") ChipTabRow(tabs = listOf(stringResource(Res.string.media_cmall_categories)), selectedTabIndex = 0,
                onTabSelected = { reason = Res.string.media_mall_unavailable }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp))
            if (!addressEditor && screen == "orders") ChipTabRow(tabs = listOf(Res.string.media_cmall_order_tab_all, Res.string.media_cmall_order_tab_unpaid,
                Res.string.media_cmall_order_tab_unshipped, Res.string.media_cmall_order_tab_shipped, Res.string.media_cmall_order_tab_uncommented).map { stringResource(it) },
                selectedTabIndex = orderFilter, onTabSelected = { orderFilter = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp))
        },
        floatingToolbar = {
            if (!addressEditor && screen in listOf("browse", "cart", "addresses")) Box(Modifier.navigationBarsPadding()) {
                FloatingEditToolbar(visible = true, materialEffect = true) {
                    when (screen) {
                        "browse" -> {
                            FloatingEditToolbarItem(onClick = { screen = "cart" }, icon = MallCartIcon, label = stringResource(Res.string.media_cmall_cart))
                            FloatingEditToolbarItem(onClick = { screen = "addresses" }, icon = COUIIcons.Location, label = stringResource(Res.string.media_cmall_addresses))
                        }
                        "cart" -> {
                            FloatingEditToolbarItem(onClick = {}, icon = COUIIcons.Edit, label = stringResource(Res.string.media_cmall_toolbar_edit), enabled = false)
                            FloatingEditToolbarItem(onClick = {}, icon = COUIIcons.Delete, label = stringResource(Res.string.media_cmall_toolbar_remove), enabled = false)
                            FloatingEditToolbarItem(onClick = {}, icon = MallPayIcon, label = stringResource(Res.string.media_cmall_checkout), enabled = false)
                        }
                        else -> {
                            FloatingEditToolbarItem(onClick = { addressEditor = true }, icon = COUIIcons.Add, label = stringResource(Res.string.media_cmall_toolbar_add))
                            FloatingEditToolbarItem(onClick = {}, icon = COUIIcons.Edit, label = stringResource(Res.string.media_cmall_toolbar_edit), enabled = false)
                            FloatingEditToolbarItem(onClick = {}, icon = COUIIcons.Pin, label = stringResource(Res.string.media_cmall_make_default), enabled = false)
                            FloatingEditToolbarItem(onClick = {}, icon = COUIIcons.Delete, label = stringResource(Res.string.media_cmall_toolbar_remove), enabled = false)
                        }
                    }
                }
            }
        },
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        if (addressEditor) {
            item("address_form") { AndroidMediaCard {
                item { InputPreference(title = stringResource(Res.string.media_cmall_receiver), value = receiver, onValueChange = { receiver = it }) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_phone), value = phone, onValueChange = { phone = it }) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_province), value = province, onValueChange = { province = it }) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_city), value = city, onValueChange = { city = it }) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_region), value = region, onValueChange = { region = it }) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_street), value = street, onValueChange = { street = it }) }
            } }
            item("address_save") { AndroidMediaAction(stringResource(Res.string.media_cmall_save_address), { reason = Res.string.media_mall_unavailable }) }
            item("draft") { AndroidMediaNote(stringResource(Res.string.media_draft_note)) }
        } else {
            if (state.account == null) item("account") { AndroidMediaCard { item { ArrowPreference(title = stringResource(Res.string.media_cmall_need_account), onClick = { onOpen("accounts") }) } } }
            if (screen in listOf("browse", "ledger")) item("balance") { AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_balance), summary = stringResource(Res.string.media_cmall_unknown)) } } }
            item("empty") { AndroidMediaCard { item { BasicComponent(title = stringResource(when (screen) {
                "cart" -> Res.string.media_cmall_cart_empty
                "addresses" -> Res.string.media_cmall_address_empty
                "orders" -> Res.string.media_cmall_order_empty
                "ledger" -> Res.string.media_cmall_ledger_empty
                else -> Res.string.media_cmall_no_products
            }), summary = stringResource(Res.string.media_no_verified_records), onClick = { reason = Res.string.media_mall_unavailable }) } } }
            if (screen == "cart") item("addresses") { AndroidMediaCard { item { ArrowPreference(title = stringResource(Res.string.media_cmall_addresses), onClick = { screen = "addresses" }) } } }
        }
    }
}

// Product-specific toolbar artwork; colors follow COUI Icon tint.
private val MallCartIcon by lazy { ImageVector.Builder("MallCart", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) { moveTo(2f, 3f); lineTo(5f, 3f); lineTo(8f, 15f); lineTo(19f, 15f); lineTo(22f, 6f); lineTo(7f, 6f); lineTo(6f, 2f); lineTo(2f, 2f); close(); moveTo(8f, 8f); lineTo(19f, 8f); lineTo(17.5f, 13f); lineTo(9.5f, 13f); close() }
    path(fill = SolidColor(Color.Black)) { moveTo(8f, 18f); lineTo(11f, 18f); lineTo(11f, 21f); lineTo(8f, 21f); close(); moveTo(17f, 18f); lineTo(20f, 18f); lineTo(20f, 21f); lineTo(17f, 21f); close() }
}.build() }
private val MallPayIcon by lazy { ImageVector.Builder("MallPay", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(11.2f, 12.4f); lineTo(5.6f, 3.6f); lineTo(7.4f, 3.6f); lineTo(12f, 10.8f); lineTo(16.6f, 3.6f); lineTo(18.4f, 3.6f)
        lineTo(12.8f, 12.4f); lineTo(12.8f, 20.4f); lineTo(11.2f, 20.4f); close()
        moveTo(7.4f, 13.6f); lineTo(16.6f, 13.6f); lineTo(16.6f, 15.2f); lineTo(7.4f, 15.2f); close()
        moveTo(7.4f, 17f); lineTo(16.6f, 17f); lineTo(16.6f, 18.6f); lineTo(7.4f, 18.6f); close()
    }
}.build() }

private val MallBuyIcon by lazy { ImageVector.Builder("MallBuy", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) { moveTo(13f, 2f); lineTo(4f, 14f); lineTo(10.5f, 14f); lineTo(9.5f, 22f); lineTo(20f, 10f); lineTo(12.5f, 10f); close() }
}.build() }

// A receipt with two ruled lines: the order ledger entry in the mall top bar.
private val MallOrderIcon by lazy { ImageVector.Builder("MallOrder", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(4f, 3f); lineTo(6.2f, 3f); lineTo(6.2f, 21f); lineTo(4f, 21f); close()
        moveTo(17.8f, 3f); lineTo(20f, 3f); lineTo(20f, 21f); lineTo(17.8f, 21f); close()
        moveTo(6.2f, 3f); lineTo(20f, 3f); lineTo(20f, 5.2f); lineTo(6.2f, 5.2f); close()
        moveTo(6.2f, 18.8f); lineTo(20f, 18.8f); lineTo(20f, 21f); lineTo(6.2f, 21f); close()
        moveTo(9f, 8f); lineTo(17.5f, 8f); lineTo(17.5f, 10f); lineTo(9f, 10f); close()
        moveTo(9f, 12.5f); lineTo(17.5f, 12.5f); lineTo(17.5f, 14.5f); lineTo(9f, 14.5f); close()
    }
}.build() }

// A ring with clock hands: the point history reads differently from the receipt used for orders.
private val MallLedgerIcon by lazy { ImageVector.Builder("MallLedger", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
        // Outer dial, then the inner dial knocked out by the even-odd rule.
        moveTo(12f, 3f); arcTo(9f, 9f, 0f, true, true, 12f, 21f); arcTo(9f, 9f, 0f, true, true, 12f, 3f); close()
        moveTo(12f, 5.6f); arcTo(6.4f, 6.4f, 0f, true, true, 12f, 18.4f); arcTo(6.4f, 6.4f, 0f, true, true, 12f, 5.6f); close()
    }
    path(fill = SolidColor(Color.Black)) {
        // Minute and hour hands overlap at the hub, so they live in their own path and fill by winding.
        moveTo(11.2f, 7.4f); lineTo(12.8f, 7.4f); lineTo(12.8f, 12.6f); lineTo(11.2f, 12.6f); close()
        moveTo(11.8f, 11.2f); lineTo(16.4f, 11.2f); lineTo(16.4f, 12.8f); lineTo(11.8f, 12.8f); close()
        moveTo(12f, 10.7f); arcTo(1.3f, 1.3f, 0f, true, true, 12f, 13.3f); arcTo(1.3f, 1.3f, 0f, true, true, 12f, 10.7f); close()
    }
}.build() }
