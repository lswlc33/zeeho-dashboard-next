package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.LocalMallHostPort
import io.github.lswlc33.zeehocoui.platform.MallRegion
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaMallPage(route: String, state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val repository = LocalMediaRepository.current
    val account = state.account
    if (repository == null || account == null || account.token.isBlank() || account.userid.isBlank() || state.accountFailures[account.id] == AccountFailure.AuthExpired) {
        CouiPage(stringResource(Res.string.media_cmall_title), modifier, onBack = onBack, wide = isWideWindow()) {
            item { AndroidMediaCard { item { ArrowPreference(title = stringResource(Res.string.media_cmall_need_account), onClick = { onOpen("accounts") }) } } }
        }
        return
    }
    val host = LocalMallHostPort.current
    val identity = repository.captureFeatureIdentity()
    key(identity) {
        val scope = rememberCoroutineScope()
        val session = remember(repository, host, identity) { MallSession(repository, host, scope) }
        DisposableEffect(session) { onDispose { session.close() } }
        MallContent(route, session, onBack, modifier)
    }
}

private enum class MallPurchase { Cart, Buy }

@Composable
private fun MallContent(route: String, session: MallSession, onBack: () -> Unit, modifier: Modifier) {
    var navigation by remember { mutableStateOf(MallNavigation().let { nav -> when (route.substringAfter('/', "")) {
        "cart" -> nav.push(MallScreen.Cart); "addresses" -> nav.push(MallScreen.Addresses)
        "orders" -> nav.push(MallScreen.MyOrders); "ledger", "transactions" -> nav.push(MallScreen.Ledger); else -> nav
    } }) }
    val feedback = LocalCouiAppFeedback.current
    LaunchedEffect(session, session.failure, session.busy) {
        if (feedback != null && session.current() && !session.busy && session.failure.isNotBlank()) {
            feedback.showSnackbar(getString(mallFailure(session.failure)))
        }
    }
    val destination = navigation.current
    var selectedCart by remember { mutableStateOf<Set<String>>(emptySet()) }
    var cartEditor by remember { mutableStateOf<MallCartLine?>(null) }
    var purchase by remember { mutableStateOf<MallPurchase?>(null) }
    var addressEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MallAddress?>(null) }
    var integralText by remember { mutableStateOf("0") }
    fun closePanels() { session.dismissReview(); cartEditor = null; purchase = null; addressEditor = false }
    fun push(screen: MallScreen, id: String = "") { if (!session.busy) { closePanels(); navigation = navigation.push(screen, id) } }
    fun back() {
        when {
            session.review != null -> session.dismissReview()
            cartEditor != null || purchase != null || addressEditor -> closePanels()
            else -> { closePanels(); val previous = navigation.back(); if (previous == null) onBack() else navigation = previous }
        }
    }
    fun checkout(lines: List<MallOrderLine>) {
        if (session.writable) { integralText = "0"; push(MallScreen.Checkout); session.checkout(lines) }
    }
    fun reload() {
        session.dismissReview()
        when (destination.screen) {
            MallScreen.Browse -> session.browse(); MallScreen.Detail -> session.detail(destination.id)
            MallScreen.Cart -> session.cart(); MallScreen.Addresses, MallScreen.Checkout -> session.addresses()
            MallScreen.Ledger -> session.ledger(); MallScreen.MyOrders -> session.orders(session.orderFilter)
            MallScreen.OrderDetail -> session.order(destination.id); MallScreen.Order -> Unit
        }
    }
    var awaitingRead by remember(session, destination) { mutableStateOf(destination.screen != MallScreen.Checkout && destination.screen != MallScreen.Order) }
    LaunchedEffect(session, destination) {
        if (awaitingRead) {
            snapshotFlow { session.busy }.first { !it }
            reload()
            awaitingRead = false
        }
    }
    LaunchedEffect(session.cart) { selectedCart = selectedCart.intersect(session.cart.orEmpty().map { it.id }.toSet()) }
    LaunchedEffect(session.orderId) {
        if (session.orderId.isNotBlank() && destination.screen == MallScreen.Checkout) navigation = navigation.push(MallScreen.Order)
    }
    val registerBack = LocalRideBackHandler.current
    val currentBack = rememberUpdatedState { back() }
    val interceptBack = navigation.entries.size > 1 || addressEditor || cartEditor != null || purchase != null || session.review != null
    DisposableEffect(interceptBack, registerBack) {
        if (interceptBack) registerBack { currentBack.value() }
        onDispose { if (interceptBack) registerBack(null) }
    }
    val (refreshing, refresh) = rememberCouiPullRefresh(session.busy, ::reload)
    AnimatedContent(targetState = navigation, transitionSpec = {
        val direction = if (targetState.entries.size >= initialState.entries.size) 1 else -1
        (slideInHorizontally(tween(260)) { direction * it } + fadeIn(tween(220))) togetherWith
            (slideOutHorizontally(tween(260)) { -direction * it } + fadeOut(tween(180)))
    }, label = "shared-mall-page") { page ->
        val current = page.current
        val cartRows = session.cart.orEmpty().filter { it.id in selectedCart }
        val cartEditing = cartRows.singleOrNull()
        val detail = session.detail?.takeIf { current.screen == MallScreen.Detail && it.product.id == current.id }
        val detailOpen = session.writable && detail != null && detail.saleFlag == "1" && detail.skus.any { (detail.maximum(it) ?: 0) > 0 }
        val showsToolbar = current.screen in setOf(MallScreen.Browse, MallScreen.Detail, MallScreen.Cart, MallScreen.Addresses)
        CouiPageScaffold(title = stringResource(mallTitle(current.screen)), modifier = modifier, onBack = ::back, wide = isWideWindow(),
            actions = {
                if (current.screen != MallScreen.Order) IconButton(onClick = ::reload, enabled = !session.busy) {
                    Icon(COUIIcons.Refresh, stringResource(Res.string.media_cm_refresh))
                }
                if (current.screen == MallScreen.Browse || current.screen == MallScreen.Detail) {
                    IconButton(onClick = { push(MallScreen.Cart) }, enabled = !session.busy) { Icon(MallCartIcon, stringResource(Res.string.media_cmall_cart)) }
                    IconButton(onClick = { push(MallScreen.MyOrders) }, enabled = !session.busy) { Icon(MallOrderIcon, stringResource(Res.string.media_cmall_my_orders)) }
                    IconButton(onClick = { push(MallScreen.Ledger) }, enabled = !session.busy) { Icon(MallLedgerIcon, stringResource(Res.string.media_cmall_ledger)) }
                }
                if (current.screen == MallScreen.Cart) IconButton(onClick = { push(MallScreen.Addresses) }, enabled = !session.busy) {
                    Icon(COUIIcons.Location, stringResource(Res.string.media_cmall_addresses))
                }
            },
            topBarBottomContent = {
                if (current.screen == MallScreen.Browse) {
                    val categories = session.categories.orEmpty()
                    ChipTabRow(tabs = categories.map { it.name }.ifEmpty { listOf(stringResource(Res.string.media_cmall_categories)) },
                        selectedTabIndex = categories.indexOfFirst { it.id == session.category }.coerceAtLeast(0),
                        onTabSelected = { index -> if (!session.busy) categories.getOrNull(index)?.let { session.category(it.id) } },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
                }
                if (current.screen == MallScreen.MyOrders) ChipTabRow(tabs = mallOrderTabs.map { stringResource(it) },
                    selectedTabIndex = session.orderFilter, onTabSelected = { if (!session.busy) session.orders(it) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp))
            },
            floatingToolbar = {
                if (showsToolbar) {
                    FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                        when (current.screen) {
                            MallScreen.Browse -> {
                                FloatingEditToolbarItem(onClick = { push(MallScreen.Cart) }, icon = MallCartIcon, label = stringResource(Res.string.media_cmall_cart), enabled = !session.busy)
                                FloatingEditToolbarItem(onClick = { push(MallScreen.Addresses) }, icon = COUIIcons.Location, label = stringResource(Res.string.media_cmall_addresses), enabled = !session.busy)
                            }
                            MallScreen.Detail -> {
                                FloatingEditToolbarItem(onClick = { purchase = MallPurchase.Cart }, icon = MallCartIcon, label = stringResource(Res.string.media_cmall_add_cart), enabled = detailOpen)
                                FloatingEditToolbarItem(onClick = { purchase = MallPurchase.Buy }, icon = MallBuyIcon, label = stringResource(Res.string.media_cmall_buy), enabled = detailOpen)
                            }
                            MallScreen.Cart -> {
                                FloatingEditToolbarItem(onClick = { cartEditing?.let { cartEditor = it; session.editCart(it) } }, icon = COUIIcons.Edit,
                                    label = stringResource(Res.string.media_cmall_toolbar_edit), enabled = session.writable && cartEditing != null)
                                FloatingEditToolbarItem(onClick = { session.offerRemove(cartRows) }, icon = COUIIcons.Delete,
                                    label = stringResource(Res.string.media_cmall_toolbar_remove), enabled = session.writable && cartRows.isNotEmpty())
                                FloatingEditToolbarItem(onClick = { checkout(cartRows.map { it.orderLine() }) }, icon = MallPayIcon,
                                    label = stringResource(Res.string.media_cmall_checkout), enabled = session.writable && cartRows.isNotEmpty() && cartRows.all { row -> row.maximum?.let { row.quantity <= it } == true })
                            }
                            else -> {
                                val target = session.selectedAddress
                                FloatingEditToolbarItem(onClick = { editing = null; addressEditor = true }, icon = COUIIcons.Add, label = stringResource(Res.string.media_cmall_toolbar_add), enabled = session.writable)
                                FloatingEditToolbarItem(onClick = { editing = target; addressEditor = true }, icon = COUIIcons.Edit, label = stringResource(Res.string.media_cmall_toolbar_edit), enabled = session.writable && target != null)
                                FloatingEditToolbarItem(onClick = { target?.let(session::offerDefault) }, icon = COUIIcons.Pin, label = stringResource(Res.string.media_cmall_make_default), enabled = session.writable && target != null && !target.default)
                                FloatingEditToolbarItem(onClick = { target?.let(session::offerDelete) }, icon = COUIIcons.Delete, label = stringResource(Res.string.media_cmall_toolbar_remove), enabled = session.writable && target != null)
                            }
                        }
                    }
                }
            },
        ) { layout ->
            val listState = rememberLazyListState()
            val hasContent = when (current.screen) {
                MallScreen.Browse -> session.products != null && session.categories != null && session.productsCategory == session.category
                MallScreen.Detail -> detail != null
                MallScreen.Cart -> session.cart != null
                MallScreen.Addresses, MallScreen.Checkout -> session.addresses != null
                MallScreen.MyOrders -> session.orderList != null && session.orderListFilter == session.orderFilter
                MallScreen.OrderDetail -> session.orderDetail?.order?.id == current.id
                MallScreen.Ledger -> session.ledger != null
                MallScreen.Order -> session.orderId.isNotBlank()
            }
            val initialLoading = !hasContent && (session.busy || (current == destination && awaitingRead))
            val list: @Composable () -> Unit = {
                LazyColumn(state = listState, modifier = Modifier.couiPageScroll(layout), contentPadding = layout.contentPadding,
                    flingBehavior = io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior()) {
                    if ((!hasContent || feedback == null) && !initialLoading && current.screen != MallScreen.Order && (!hasContent || session.failure.isNotBlank())) item("failure") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_failed),
                        summary = stringResource(mallFailure(session.failure)), onClick = ::reload, enabled = !session.busy) } } }
                    if (!session.host.durableWrites) item("host") { AndroidMediaNote(stringResource(Res.string.mall_host_readonly)) }
                    if (session.writeUncertain) item("uncertain_write") { MallCard {
                        item { BasicComponent(title = stringResource(Res.string.media_cmall_write_unknown)) }
                        item { BasicComponent(title = stringResource(Res.string.media_cmall_reconcile), enabled = !session.busy, onClick = session::reconcile) }
                    } }
                    if (session.orderUncertain) item("uncertain_order") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_order_unknown), summary = stringResource(Res.string.media_cmall_order_unknown_hint)) } } }
                    if (initialLoading) item("initial_loading") { LoadingPlaceholder(height = 240.dp) }
                    if (hasContent) when (current.screen) {
                        MallScreen.Browse -> {
                            item("balance") { MallCard {
                                item { BasicComponent(title = stringResource(Res.string.media_cmall_balance), summary = session.totalPoints ?: stringResource(Res.string.media_cmall_unknown), onClick = { push(MallScreen.Ledger) }) }
                            } }
                            if (session.products?.isEmpty() == true) item("products_empty") { MallEmpty(Res.string.media_cmall_no_products) }
                            items(session.products.orEmpty().chunked(2), key = { "products_" + it.first().id }) { row ->
                                Row(Modifier.animateItem().fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    row.forEach { product -> MallProductTile(product, session, Modifier.weight(1f), !session.busy) { push(MallScreen.Detail, product.id) } }
                                    if (row.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            if (session.products.orEmpty().size < session.productTotal) item("products_more") { MallAction(Res.string.media_cmall_more, !session.busy, session::moreProducts) }
                        }
                        MallScreen.Detail -> if (detail != null) {
                            item("product") { Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    MallImage(detail.product.image, detail.product.name, session, height = 220.dp)
                                    Text(detail.product.name, style = COUITheme.textStyles.bodyL, modifier = Modifier.padding(top = 10.dp))
                                    Text(mallPrice(detail.product.price), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.primary)
                                }
                            } }
                            items(detail.images, key = { it }) { image -> MallImage(image, detail.product.name, session, Modifier.animateItem().padding(horizontal = 16.dp).padding(bottom = 12.dp), height = null) }
                        }
                        MallScreen.Cart -> {
                            val rows = session.cart
                            if (rows?.isEmpty() == true) item("cart_empty") { MallEmpty(Res.string.media_cmall_cart_empty) }
                            if (!rows.isNullOrEmpty()) item("selection") { MallCard {
                                item { CheckboxPreference(title = stringResource(Res.string.media_cmall_select_all), checked = rows.all { it.id in selectedCart },
                                    onCheckedChange = { selectedCart = if (it) rows.map { row -> row.id }.toSet() else emptySet() }, enabled = !session.busy) }
                                item { BasicComponent(title = stringResource(Res.string.media_cmall_cart_quote), onClick = { session.calculateCart(cartRows) }, enabled = !session.busy && cartRows.isNotEmpty()) }
                            } }
                            items(rows.orEmpty(), key = { "cart_" + it.id }) { row -> Box(Modifier.animateItem()) { MallCard { item {
                                val priced = session.cartQuote?.firstOrNull { it.id == row.id }
                                CheckboxPreference(title = row.product.name, summary = listOf(row.description, mallPrice(priced?.product?.price ?: row.product.price), stringResource(Res.string.media_cmall_quantity_value, row.quantity)).filter(String::isNotBlank).joinToString(" · "),
                                    checked = row.id in selectedCart, onCheckedChange = { selectedCart = if (it) selectedCart + row.id else selectedCart - row.id },
                                    startAction = { MallImage(row.product.image, row.product.name, session, Modifier.size(44.dp), height = 44.dp, thumbnail = true) },
                                    checkboxLocation = CheckboxLocation.End, enabled = !session.busy)
                            } } } }
                        }
                        MallScreen.Addresses -> {
                            if (session.addresses?.isEmpty() == true) item("addresses_empty") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_address_empty), summary = stringResource(Res.string.media_cmall_address_empty_hint)) } } }
                            items(session.addresses.orEmpty(), key = { "address_" + it.id }) { address -> Box(Modifier.animateItem()) { MallCard { item {
                                RadioButtonPreference(title = address.name + " · " + address.phone, summary = address.formatted + if (address.default) " · " + stringResource(Res.string.media_cmall_default) else "",
                                    selected = session.selectedAddress?.id == address.id, onClick = { session.selectAddress(address) }, radioButtonLocation = RadioButtonLocation.End, enabled = !session.busy)
                            } } } }
                        }
                        MallScreen.MyOrders -> {
                            if (session.orderList?.isEmpty() == true) item("orders_empty") { MallEmpty(Res.string.media_cmall_order_empty) }
                            items(session.orderList.orEmpty(), key = { "order_" + it.id }) { order -> Box(Modifier.animateItem()) { MallOrderCard(order, session) { push(MallScreen.OrderDetail, order.id) } } }
                            if (session.orderMore) item("orders_more") { MallAction(Res.string.media_cmall_more, !session.busy) { session.orders(session.orderFilter, true) } }
                        }
                        MallScreen.OrderDetail -> session.orderDetail?.takeIf { it.order.id == current.id }?.let { orderDetail -> mallOrderDetails(orderDetail, session) }
                        MallScreen.Checkout -> {
                            item("shipping") { MallCard { item { ArrowPreference(title = stringResource(Res.string.media_cmall_shipping_address),
                                summary = session.selectedAddress?.let { it.name + " · " + it.phone + "\n" + it.formatted } ?: stringResource(Res.string.media_cmall_address_required),
                                enabled = !session.busy, onClick = { push(MallScreen.Addresses) }) } } }
                            items(session.orderLines, key = { it.productId + "_" + it.skuId }) { line -> Box(Modifier.animateItem()) { MallCard { item { BasicComponent(title = line.name, summary = stringResource(Res.string.media_cmall_quantity_value, line.quantity)) } } } }
                            item("integral") { MallCard {
                                item { InputPreference(title = stringResource(Res.string.media_cmall_points_to_use), value = integralText, onValueChange = { value ->
                                    integralText = value.filter { it in '0'..'9' }.take(12); session.integral(integralText.ifBlank { "0" })
                                }, hint = stringResource(Res.string.media_cmall_points_hint), maxCount = 12, enabled = session.writable && session.orderId.isBlank()) }
                                item { BasicComponent(title = stringResource(Res.string.media_cmall_quote), summary = stringResource(Res.string.media_cmall_quote_hint),
                                    enabled = session.writable && integralText.isNotBlank() && session.orderId.isBlank() && session.selectedAddress?.valid() == true, onClick = session::calculateOrder) }
                            } }
                            session.quote?.let { quote -> item("quote") { MallQuoteCard(quote) } }
                            item("payment") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_payment_title), summary = stringResource(Res.string.media_cmall_payment_pending)) } } }
                            item("place_order") { MallAction(Res.string.media_cmall_place_order, session.writable && session.quote != null && session.orderId.isBlank(), session::offerOrder) }
                        }
                        MallScreen.Ledger -> {
                            item("balance") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_balance), endActions = {
                                Text(session.totalPoints ?: stringResource(Res.string.media_cmall_unknown), style = COUITheme.textStyles.headlineM)
                            }) } } }
                            if (session.ledger?.isEmpty() == true) item("ledger_empty") { MallEmpty(Res.string.media_cmall_ledger_empty) }
                            items(session.ledger.orEmpty().size, key = { "ledger_" + it }) { index ->
                                val row = session.ledger.orEmpty()[index]
                                Box(Modifier.animateItem()) { MallCard { item { BasicComponent(title = row.name, summary = row.date, endActions = {
                                    val positive = !row.amount.startsWith('-') && row.amount != "0"
                                    Text(if (positive) "+" + row.amount else row.amount.replace('-', '−'), style = COUITheme.textStyles.headlineS,
                                        color = if (positive) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary)
                                }) } } }
                            }
                            if (session.ledger != null) item("ledger_recent") { AndroidMediaNote(stringResource(Res.string.media_cmall_ledger_recent)) }
                        }
                        MallScreen.Order -> item("created") { MallCard {
                            item { BasicComponent(title = stringResource(Res.string.media_cmall_order_created), summary = session.orderId) }
                            item { BasicComponent(title = stringResource(Res.string.media_cmall_payment_title), summary = stringResource(Res.string.media_cmall_payment_pending)) }
                            item { ArrowPreference(title = stringResource(Res.string.media_cmall_order_detail), onClick = { push(MallScreen.OrderDetail, session.orderId) }) }
                        } }
                    }
                    item("toolbar_tail") { Spacer(Modifier.height(88.dp)) }
                }
            }
            Box(Modifier.fillMaxSize()) {
                if (current.screen == MallScreen.Order) list() else CouiPullToRefresh(refreshing, refresh, layout.contentPadding, list)
                if (showsToolbar) FloatingNavigationBarScrim(Modifier.align(Alignment.BottomCenter))
                // Only the active animation entry owns dialogs and editors.
                if (current == destination) {
                    MallReviewDialog(session)
                    MallAddressEditor(addressEditor, editing, session.regions, !session.writable, onDismiss = { addressEditor = false }, onSave = { addressEditor = false; session.offerSave(it) })
                    MallSkuSheet(cartEditor != null, Res.string.media_cmall_toolbar_edit, session.cartEdit, cartEditor?.skuId.orEmpty(), cartEditor?.quantity ?: 1,
                        !session.writable, session.busy, true, onDismiss = { cartEditor = null }, onSave = { sku, count -> val row = cartEditor; cartEditor = null; row?.let { session.offerCartLine(it, sku, count) } })
                    MallSkuSheet(purchase != null, if (purchase == MallPurchase.Buy) Res.string.media_cmall_buy else Res.string.media_cmall_add_cart,
                        detail, "", 1, !session.writable, session.busy, false, onDismiss = { purchase = null }, onSave = { sku, count ->
                            val intent = purchase; purchase = null
                            detail?.let { val line = MallOrderLine(it.product.id, it.product.name, sku, count); if (intent == MallPurchase.Buy) checkout(listOf(line)) else session.offerAdd(line) }
                        })
                }
            }
        }
    }
}

private val mallOrderTabs = listOf(Res.string.media_cmall_order_tab_all, Res.string.media_cmall_order_tab_unpaid,
    Res.string.media_cmall_order_tab_unshipped, Res.string.media_cmall_order_tab_shipped, Res.string.media_cmall_order_tab_uncommented)
private fun mallTitle(screen: MallScreen): StringResource = when (screen) {
    MallScreen.Browse -> Res.string.media_cmall_title; MallScreen.Detail -> Res.string.media_cmall_detail
    MallScreen.Cart -> Res.string.media_cmall_cart; MallScreen.Addresses -> Res.string.media_cmall_addresses
    MallScreen.Checkout -> Res.string.media_cmall_checkout; MallScreen.Ledger -> Res.string.media_cmall_ledger
    MallScreen.Order -> Res.string.media_cmall_order; MallScreen.MyOrders -> Res.string.media_cmall_my_orders; MallScreen.OrderDetail -> Res.string.media_cmall_order_detail
}
private fun mallOrderState(state: MallOrderState): StringResource = when (state) {
    MallOrderState.Unpaid -> Res.string.media_cmall_order_tab_unpaid; MallOrderState.Unshipped -> Res.string.media_cmall_order_tab_unshipped
    MallOrderState.Shipped -> Res.string.media_cmall_order_tab_shipped; MallOrderState.Uncommented -> Res.string.media_cmall_order_tab_uncommented
    MallOrderState.Done -> Res.string.media_cmall_order_tab_done; MallOrderState.Unknown -> Res.string.media_cmall_unknown
}
private fun mallFailure(reason: String): StringResource = when (reason) {
    "AUTH", "STALE", "STALE_RESULT", "AUTH_REQUIRED", "NO_ACCOUNT", "ACCOUNT_UNVERIFIED" -> Res.string.media_cmall_auth_changed
    "STOCK" -> Res.string.media_cmall_stock_changed; "ADDRESS" -> Res.string.media_cmall_address_required
    "QUOTE", "CONFIRMATION_EXPIRED" -> Res.string.media_cmall_quote_expired; "ORDER_UNKNOWN" -> Res.string.media_cmall_order_unknown_hint
    "WRITE_UNKNOWN" -> Res.string.media_cmall_write_unknown; "HOST" -> Res.string.mall_host_readonly; else -> Res.string.media_cmall_request_failed
}
@Composable private fun MallCard(content: CardListGroupScope.() -> Unit) { Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) } }
@Composable private fun MallEmpty(title: StringResource) { EmptyState(title = stringResource(title), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
@Composable private fun MallAction(title: StringResource, enabled: Boolean, onClick: () -> Unit) { MallCard { item { BasicComponent(title = stringResource(title), enabled = enabled, onClick = onClick) } } }
@Composable private fun mallPrice(price: MallPrice): String = listOf(
    price.cash?.let { stringResource(Res.string.media_cmall_price_cash, it) } ?: stringResource(Res.string.media_cmall_cash_unknown),
    price.integral?.let { stringResource(Res.string.media_cmall_price_points, it) } ?: stringResource(Res.string.media_cmall_points_unknown),
).joinToString(" · ")

@Composable
private fun MallImage(url: String, name: String, session: MallSession, modifier: Modifier = Modifier,
    height: Dp? = 148.dp, thumbnail: Boolean = false) {
    var bitmap by remember(session, url) { mutableStateOf<ImageBitmap?>(session.cachedImage(url)) }
    LaunchedEffect(session, url) {
        bitmap = try {
            if (url.isBlank()) null else session.image(url)
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val picture = bitmap
    val ratio = picture?.let { it.width.toFloat() / it.height.coerceAtLeast(1) }?.takeIf { it > 0.02f }
    val dimensions = if (thumbnail) Modifier else Modifier.fillMaxWidth().then(when { height != null -> Modifier.height(height); ratio != null -> Modifier.aspectRatio(ratio); else -> Modifier.height(240.dp) })
    Box(modifier.then(dimensions).clip(RoundedCornerShape(COUIRoundCorner.Normal.L)).background(COUITheme.colorScheme.backgroundWithCard), contentAlignment = Alignment.Center) {
        if (picture != null) {
            DashboardCardVisibility(visible = true, modifier = Modifier.fillMaxSize(), animateInitial = true) { active ->
                if (active) Image(picture, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        } else if (!thumbnail) Text(stringResource(Res.string.media_cmall_image_unavailable), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}
@Composable
private fun MallProductTile(product: MallProduct, session: MallSession, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Card(modifier.height(244.dp).clickable(enabled = enabled, onClick = onClick)) {
        Column(Modifier.padding(10.dp).fillMaxWidth()) {
            MallImage(product.image, product.name, session)
            Text(product.name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            Text(mallPrice(product.price), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable
private fun MallOrderCard(order: MallOrder, session: MallSession, onClick: () -> Unit) {
    MallCard {
        item { BasicComponent(title = stringResource(mallOrderState(order.state)), summary = listOf(stringResource(Res.string.media_cmall_order_no) + " " + order.id,
            order.cash?.let { stringResource(Res.string.media_cmall_price_cash, it) }, order.integral?.let { stringResource(Res.string.media_cmall_price_points, it) }).filterNotNull().joinToString(" · "), onClick = onClick) }
        order.items.take(3).forEach { line -> item { BasicComponent(title = line.name, summary = line.spec + " · " + stringResource(Res.string.media_cmall_quantity_value, line.quantity),
            startAction = { MallImage(line.image, line.name, session, Modifier.size(44.dp), thumbnail = true) }, onClick = onClick) } }
    }
}
private fun LazyListScope.mallOrderDetails(detail: MallOrderDetail, session: MallSession) {
    item("head") { MallCard { item { BasicComponent(title = stringResource(mallOrderState(detail.order.state)), summary = stringResource(Res.string.media_cmall_order_no) + " " + detail.order.id) } } }
    item("address") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_shipping_address), summary = listOf(detail.receiveName + " · " + detail.receivePhone, detail.region, detail.address).filter(String::isNotBlank).joinToString("\n")) } } }
    items(detail.order.items.size, key = { "item_" + it }) { index -> val line = detail.order.items[index]
        MallCard { item { BasicComponent(title = line.name, summary = line.spec + " · " + stringResource(Res.string.media_cmall_quantity_value, line.quantity), startAction = { MallImage(line.image, line.name, session, Modifier.size(44.dp), thumbnail = true) }) } }
    }
    item("amount") { MallCard {
        listOf(Res.string.media_cmall_cash_total to detail.order.cashTotal, Res.string.media_cmall_shipping to detail.freight,
            Res.string.media_cmall_cash_due to detail.order.cash, Res.string.media_cmall_points_due to detail.order.integral).forEach { (label, value) ->
            item { BasicComponent(title = stringResource(label), summary = value ?: stringResource(Res.string.media_cmall_unknown)) }
        }
    } }
    if (detail.order.deliveryNo.isNotBlank()) item("delivery") { MallCard { item { BasicComponent(title = stringResource(Res.string.media_cmall_order_logistics), summary = listOf(detail.order.deliveryCompany, detail.order.deliveryNo).filter(String::isNotBlank).joinToString(" · ")) } } }
    item("times") { MallCard {
        listOf(Res.string.media_cmall_order_create_time to detail.createDate, Res.string.media_cmall_order_pay_time to detail.payTime,
            Res.string.media_cmall_order_delivery_time to detail.deliveryTime, Res.string.media_cmall_order_receipt_time to detail.receiptTime)
            .filter { it.second.isNotBlank() }.forEach { (label, value) -> item { BasicComponent(title = stringResource(label), summary = value) } }
    } }
}
@Composable
private fun MallQuoteCard(quote: MallQuote) { MallCard {
    listOf(Res.string.media_cmall_cash_total to quote.cashTotal, Res.string.media_cmall_points_total to quote.integralTotal,
        Res.string.media_cmall_shipping to quote.shipping, Res.string.media_cmall_coupon_discount to quote.coupon,
        Res.string.media_cmall_points_discount to quote.integralDiscount, Res.string.media_cmall_cash_due to quote.cash,
        Res.string.media_cmall_points_due to quote.integral).forEach { (label, value) -> item { BasicComponent(title = stringResource(label), summary = value) } }
} }
@Composable
private fun MallReviewDialog(session: MallSession) {
    val held = session.review
    val title = when (held?.kind) {
        MallReviewKind.AddCart -> Res.string.media_cmall_add_cart; MallReviewKind.EditCart -> Res.string.media_cmall_save
        MallReviewKind.RemoveCart -> Res.string.media_cmall_remove_cart; MallReviewKind.SaveAddress -> Res.string.media_cmall_save_address
        MallReviewKind.DefaultAddress -> Res.string.media_cmall_make_default; MallReviewKind.DeleteAddress -> Res.string.media_cmall_delete_address
        MallReviewKind.CreateOrder -> Res.string.media_cmall_place_order; null -> Res.string.media_cmall_confirm
    }
    val order = held?.kind == MallReviewKind.CreateOrder
    val destructive = held?.kind in setOf(MallReviewKind.DeleteAddress, MallReviewKind.RemoveCart)
    val totals = if (order) session.quote?.let { "\n" + stringResource(Res.string.media_cmall_cash_due) + ": " + it.cash + "\n" + stringResource(Res.string.media_cmall_points_due) + ": " + it.integral }.orEmpty() else ""
    CouiOverlayDialog(show = held != null, title = stringResource(title),
        summary = stringResource(if (order) Res.string.media_cmall_order_confirm else Res.string.media_cmall_confirm_change) + "\n\n" + held?.summary.orEmpty() + totals,
        onDismissRequest = session::dismissReview) {
        val confirm = DialogButtonBarAction(stringResource(Res.string.media_cmall_confirm), recommended = !destructive, enabled = session.writable) { session.confirmReview() }
        DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.media_cmall_cancel)) { session.dismissReview() },
            positive = if (!destructive) confirm else null, neutral = if (destructive) confirm else null)
    }
}

@Composable
private fun MallSkuSheet(show: Boolean, title: StringResource, detail: MallDetail?, initialSku: String, initialCount: Int,
    busy: Boolean, loading: Boolean, changedOnly: Boolean, onDismiss: () -> Unit, onSave: (String, Int) -> Unit) {
    var skuId by remember(show, initialSku, initialCount) { mutableStateOf(initialSku) }
    var count by remember(show, initialSku, initialCount) { mutableStateOf(initialCount.coerceAtLeast(1)) }
    val skus = detail?.skus.orEmpty()
    LaunchedEffect(skus, show) { if (show && skus.none { it.id == skuId }) skus.firstOrNull { (detail?.maximum(it) ?: 0) > 0 }?.let { skuId = it.id } }
    val chosen = skus.singleOrNull { it.id == skuId }
    val maximum = chosen?.let { detail?.maximum(it) }
    val ready = !busy && detail?.saleFlag == "1" && chosen != null && maximum != null && count in 1..maximum && (!changedOnly || skuId != initialSku || count != initialCount)
    CouiBottomSheet(show = show, title = stringResource(title), onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            if (detail == null && loading) {
                LoadingPlaceholder(height = 180.dp)
            } else {
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { CardListGroup {
                item { StepperPreference(value = count, onValueChange = { count = it }, title = stringResource(Res.string.media_cmall_quantity), minValue = 1, maxValue = (maximum ?: 1).coerceAtLeast(1), enabled = !busy && maximum != null && maximum > 0) }
            } }
            PreferenceCategory(title = stringResource(Res.string.media_cmall_specification))
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { CardListGroup {
                if (skus.isEmpty()) item { BasicComponent(title = stringResource(if (busy) Res.string.media_cmall_loading else Res.string.media_cmall_stock_unknown)) }
                skus.forEach { sku -> item { RadioButtonPreference(title = sku.description.ifBlank { stringResource(Res.string.media_cmall_standard_sku) },
                    summary = mallPrice(sku.price) + " · " + (detail?.maximum(sku)?.let { stringResource(Res.string.media_cmall_available, it) } ?: stringResource(Res.string.media_cmall_stock_unknown)),
                    selected = skuId == sku.id, onClick = { skuId = sku.id; count = count.coerceAtMost((detail?.maximum(sku) ?: 1).coerceAtLeast(1)) },
                    radioButtonLocation = RadioButtonLocation.End, enabled = !busy && detail != null && detail.saleFlag == "1" && (detail.maximum(sku) ?: 0) > 0) } }
            } }
            }
            DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.media_cmall_cancel)) { onDismiss() },
                positive = DialogButtonBarAction(stringResource(Res.string.media_cmall_save), recommended = true, enabled = ready) { if (ready) onSave(skuId, count) })
        }
    }
}

@Composable
private fun MallAddressEditor(show: Boolean, address: MallAddress?, table: List<MallRegion>, busy: Boolean, onDismiss: () -> Unit, onSave: (MallAddress) -> Unit) {
    var name by remember(show, address) { mutableStateOf(address?.name.orEmpty()) }
    var phone by remember(show, address) { mutableStateOf(address?.phone.orEmpty()) }
    var province by remember(show, address) { mutableStateOf(address?.province.orEmpty()) }
    var city by remember(show, address) { mutableStateOf(address?.city.orEmpty()) }
    var region by remember(show, address) { mutableStateOf(address?.region.orEmpty()) }
    var street by remember(show, address) { mutableStateOf(address?.detail.orEmpty()) }
    var default by remember(show, address) { mutableStateOf(address?.default ?: false) }
    val provinceNode = table.firstOrNull { it.code == province }
    val cities = provinceNode?.children.orEmpty()
    val cityNode = cities.firstOrNull { it.code == city }
    val districts = cityNode?.children.orEmpty()
    val regionName = listOfNotNull(provinceNode?.name, cityNode?.name?.takeUnless { it == "市辖区" }, districts.firstOrNull { it.code == region }?.name).joinToString("")
    val draft = MallAddress(address?.id.orEmpty(), name, phone, province, city, region, street, default, regionName.ifBlank { address?.regionName.orEmpty() })
    val placeholder = stringResource(Res.string.media_cmall_region_select)
    CouiBottomSheet(show = show, title = stringResource(if (address == null) Res.string.media_cmall_add_address else Res.string.media_cmall_edit_address), onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { CardListGroup {
                item { InputPreference(title = stringResource(Res.string.media_cmall_receiver), value = name, onValueChange = { name = it.take(40) }, maxCount = 40, enabled = !busy) }
                item { InputPreference(title = stringResource(Res.string.media_cmall_phone), value = phone, onValueChange = { phone = it.take(20) }, maxCount = 20, enabled = !busy) }
            } }
            if (table.isEmpty()) AndroidMediaNote(stringResource(Res.string.mall_regions_unavailable))
            if (province.isNotBlank() && provinceNode == null) AndroidMediaNote(stringResource(Res.string.media_cmall_region_unsupported))
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { CardListGroup {
                item { OverlayDropdownPreference(title = stringResource(Res.string.media_cmall_province), items = listOf(placeholder) + table.map { it.name },
                    selectedIndex = table.indexOfFirst { it.code == province } + 1, enabled = !busy && table.isNotEmpty(), onSelectedIndexChange = { index ->
                        table.getOrNull(index - 1)?.let { province = it.code; val onlyCity = it.children.singleOrNull(); city = onlyCity?.code.orEmpty(); region = onlyCity?.children?.singleOrNull()?.code.orEmpty() }
                    }) }
                item { OverlayDropdownPreference(title = stringResource(Res.string.media_cmall_city), items = listOf(placeholder) + cities.map { if (it.name == "市辖区") provinceNode?.name ?: it.name else it.name },
                    selectedIndex = cities.indexOfFirst { it.code == city } + 1, enabled = !busy && cities.isNotEmpty(), onSelectedIndexChange = { index ->
                        cities.getOrNull(index - 1)?.let { city = it.code; region = it.children.singleOrNull()?.code.orEmpty() }
                    }) }
                item { OverlayDropdownPreference(title = stringResource(Res.string.media_cmall_region), items = listOf(placeholder) + districts.map { it.name },
                    selectedIndex = districts.indexOfFirst { it.code == region } + 1, enabled = !busy && districts.isNotEmpty(), onSelectedIndexChange = { index -> districts.getOrNull(index - 1)?.let { region = it.code } }) }
            } }
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) { CardListGroup {
                item { InputPreference(title = stringResource(Res.string.media_cmall_street), value = street, onValueChange = { street = it.take(200) }, maxCount = 200, enabled = !busy) }
                item { SwitchPreference(title = stringResource(Res.string.media_cmall_default), checked = default, onCheckedChange = { default = it }, enabled = !busy) }
            } }
            DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.media_cmall_cancel)) { onDismiss() },
                positive = DialogButtonBarAction(stringResource(Res.string.media_cmall_save_address), recommended = true, enabled = !busy && draft.valid()) { if (!busy && draft.valid()) onSave(draft) })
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
