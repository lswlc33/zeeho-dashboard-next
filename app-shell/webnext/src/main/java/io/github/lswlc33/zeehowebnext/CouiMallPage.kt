package io.github.lswlc33.zeehowebnext

import android.util.Log
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.CheckboxLocation
import io.github.suqi8.coui.kmp.preference.CheckboxPreference
import io.github.suqi8.coui.kmp.preference.RadioButtonLocation
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.StepperPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.ChevronBackward
import io.github.suqi8.coui.kmp.icon.extended.Edit
import io.github.suqi8.coui.kmp.icon.extended.Ok
import io.github.suqi8.coui.kmp.icon.extended.Pin
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import java.math.BigDecimal

/** Native, account-bound mall. Every mutation is dispatched by an explicit confirmation. */
@Composable
fun CouiMallPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val identity = CouiMallIdentity.from(state)
    if (identity == null) {
        CouiPage(title = stringResource(R.string.cmall_title), modifier = modifier, onBack = onBack, wide = isWideWindow()) {
            item { EmptyState(title = stringResource(R.string.cmall_need_account), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
        }
        return
    }
    key(identity) { MallContent(repository, identity, onBack, modifier) }
}

@Composable
private fun MallContent(repository: CouiRepository, identity: CouiMallIdentity, onBack: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val journal = remember(context) { mallWriteJournal(context) }
    val session = remember(repository, identity, journal) { CouiMallSession(repository, identity, journal = journal) }
    DisposableEffect(session) { onDispose { session.close() } }
    var navigation by remember { mutableStateOf(CouiMallNavigation()) }
    val destination = navigation.current
    val canWrite = !session.busy && !session.writeUncertain && !session.orderUncertain
    var selectedSku by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf("1") }
    var selectedCart by remember { mutableStateOf<Set<String>>(emptySet()) }
    var cartEditor by remember { mutableStateOf<CouiMallCartLine?>(null) }
    var purchase by remember { mutableStateOf<MallPurchase?>(null) }
    var editing by remember { mutableStateOf<CouiMallAddress?>(null) }
    var selectedAddress by remember { mutableStateOf<CouiMallAddress?>(null) }
    var addressEditor by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmTitle by remember { mutableStateOf(0) }
    var integralText by remember { mutableStateOf("0") }
    fun push(screen: CouiMallScreen, product: String = "") {
        if (!session.busy) { confirm = null; addressEditor = false; cartEditor = null; purchase = null; navigation = navigation.push(screen, product) }
    }
    fun back() {
        confirm = null; addressEditor = false; cartEditor = null; purchase = null
        val previous = navigation.back()
        if (previous != null) navigation = previous else onBack()
    }
    fun ask(title: Int, action: () -> Unit) {
        if (!session.busy && !session.writeUncertain && !session.orderUncertain) { confirmTitle = title; confirm = action }
    }
    fun checkout(lines: List<CouiMallOrderLine>) {
        if (canWrite) {
            integralText = "0"; push(CouiMallScreen.Checkout); session.checkout(lines)
        }
    }
    fun reload() {
        when (destination.screen) {
            CouiMallScreen.Browse -> session.browse()
            CouiMallScreen.Detail -> session.detail(destination.productId)
            CouiMallScreen.Cart -> session.cart()
            CouiMallScreen.Addresses -> session.addresses()
            CouiMallScreen.Ledger -> session.ledger()
            CouiMallScreen.Checkout -> session.addresses()
            CouiMallScreen.Order -> Unit
            CouiMallScreen.MyOrders -> session.orders(session.orderFilter)
            CouiMallScreen.OrderDetail -> session.order(destination.productId)
        }
    }
    LaunchedEffect(destination) { selectedSku = ""; quantity = "1"; reload() }
    // A single-spec product has nothing to choose, so preselect it instead of blocking the buy buttons.
    // The address list preselects the default row once it lands, so the top-bar actions stay usable.
    LaunchedEffect(session.addresses) {
        if (selectedAddress == null) selectedAddress = session.addresses?.firstOrNull { it.default } ?: session.addresses?.firstOrNull()
    }
    LaunchedEffect(session.detail) {
        if (selectedSku.isBlank()) session.detail?.skus?.singleOrNull()?.let { selectedSku = it.id }
    }
    LaunchedEffect(session.orderId) {
        if (session.orderId.isNotBlank() && destination.screen == CouiMallScreen.Checkout)
            navigation = navigation.push(CouiMallScreen.Order)
    }
    BackHandler(onBack = ::back)
    val (refreshing, refresh) = rememberCouiPullRefresh(session.busy, ::reload)
    // The detail page buys from the top bar, so its purchasable state has to live above CouiPage.
    val detailProduct = session.detail?.takeIf { destination.screen == CouiMallScreen.Detail }
    val chosenCount = quantity.toIntOrNull()
    // The detail page no longer picks a spec or an amount by itself: both purchase entries open the same
    // sheet the cart uses, and only its own top-bar save button starts the write.
    val detailOpen = detailProduct != null && !session.busy && !session.writeUncertain &&
        !session.orderUncertain && detailProduct.saleFlag == "1" &&
        (detailProduct.skus.isEmpty() || detailProduct.skus.any { (detailProduct.maximum(it) ?: 0) > 0 })
    // Page switches slide sideways like the rest of the app. The back-stack depth decides the
    // direction, so pushing enters from the right and popping mirrors it.
    AnimatedContent(
        targetState = navigation,
        transitionSpec = {
            val forward = targetState.entries.size >= initialState.entries.size
            val direction = if (forward) 1 else -1
            (slideInHorizontally(tween(260)) { width -> direction * width } + fadeIn(tween(220))) togetherWith
                (slideOutHorizontally(tween(260)) { width -> -direction * width } + fadeOut(tween(180)))
        },
        label = "mall-page",
    ) { page ->
        // The page body reads destination for its title, actions and items, so shadow it with the
        // animating entry: while sliding, both pages must render their own screen.
        val destination = page.current
        // The title belongs to the animating entry, not the newest one, or the leaving page would
        // already wear the incoming title while it slides out.
        val title = when (destination.screen) {
            CouiMallScreen.Browse -> R.string.cmall_title
            CouiMallScreen.Detail -> R.string.cmall_detail
            CouiMallScreen.Cart -> R.string.cmall_cart
            CouiMallScreen.Addresses -> R.string.cmall_addresses
            CouiMallScreen.Checkout -> R.string.cmall_checkout
            CouiMallScreen.Ledger -> R.string.cmall_ledger
            CouiMallScreen.Order -> R.string.cmall_order
            CouiMallScreen.MyOrders -> R.string.cmall_my_orders
            CouiMallScreen.OrderDetail -> R.string.cmall_order_detail
        }
        CouiPage(
            title = stringResource(title), modifier = modifier, onBack = ::back, wide = isWideWindow(),
            refreshing = refreshing, onRefresh = if (destination.screen == CouiMallScreen.Order) null else refresh,
            actions = {
                // Navigation shortcuts only appear where they open something new: never the current
                // page, never a sibling and never the parent that back already returns to.
                val showsCart = destination.screen == CouiMallScreen.Browse || destination.screen == CouiMallScreen.Detail
                val showsLedger = showsCart
                if (showsCart) IconButton(onClick = { push(CouiMallScreen.Cart) }, enabled = !session.busy) {
                    Box(Modifier.size(28.dp)) {
                        Icon(MallCartIcon, stringResource(R.string.cmall_cart), Modifier.align(Alignment.Center).size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                        session.cartCount?.takeIf { it > 0 }?.let { count ->
                            Box(
                                Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp).size(16.dp).clip(CircleShape).background(COUITheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(count.coerceAtMost(99).toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.onPrimary, textAlign = TextAlign.Center, maxLines = 1)
                            }
                        }
                    }
                }
                if (showsCart) IconButton(onClick = { push(CouiMallScreen.MyOrders) }, enabled = !session.busy) {
                    Icon(MallOrderIcon, stringResource(R.string.cmall_my_orders), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                }
                if (showsLedger) IconButton(onClick = { push(CouiMallScreen.Ledger) }, enabled = !session.busy) {
                    Icon(MallLedgerIcon, stringResource(R.string.cmall_ledger), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                }
                if (destination.screen == CouiMallScreen.Cart) {
                    IconButton(onClick = { push(CouiMallScreen.Addresses) }, enabled = !session.busy) {
                        Icon(COUIIcons.Location, stringResource(R.string.cmall_addresses), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                    }
                }
            },

            topBarBottomContent = when (destination.screen) {
                CouiMallScreen.Browse -> {
                    {
                        val categories = session.categories.orEmpty()
                        val selectedCategory = categories.indexOfFirst { it.id == session.category }.coerceAtLeast(0)
                        // Categories are content-sized and scroll horizontally: the contour tab row splits the
                        // row into equal slots, which truncated every longer category name.
                        ChipTabRow(
                            tabs = categories.map { it.name }.ifEmpty { listOf(stringResource(R.string.cmall_categories)) },
                            selectedTabIndex = selectedCategory.coerceAtMost((categories.size - 1).coerceAtLeast(0)),
                            onTabSelected = { index -> categories.getOrNull(index)?.let { if (!session.busy) session.category(it.id) } },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp)
                        )
                    }
                }
                // The order list is filtered by the same status tabs the capture paged through.
                CouiMallScreen.MyOrders -> {
                    {
                        val tabs = listOf(R.string.cmall_order_tab_all, R.string.cmall_order_tab_unpaid, R.string.cmall_order_tab_unshipped,
                            R.string.cmall_order_tab_shipped, R.string.cmall_order_tab_uncommented)
                        ChipTabRow(
                            tabs = tabs.map { stringResource(it) },
                            selectedTabIndex = session.orderFilter.coerceIn(0, tabs.size - 1),
                            onTabSelected = { index -> if (!session.busy) session.orders(index) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp)
                        )
                    }
                }
                else -> {
                    {}
                }
            },
            floatingToolbar = {
                val cartRows = session.cart.orEmpty()
                val cartSelected = cartRows.filter { it.id in selectedCart }
                val cartEditing = cartSelected.singleOrNull()
                // Each screen owns its capsule: browse launches the two sub-screens, while the cart and the
                // address list are edit toolbars whose entries grey out until a row is selected. Screens
                // without a task (detail, ledger, checkout, order) compose no capsule at all, because COUI
                // only translates a hidden toolbar instead of removing it.
                if (destination.screen == CouiMallScreen.Browse || destination.screen == CouiMallScreen.Cart ||
                    destination.screen == CouiMallScreen.Addresses || destination.screen == CouiMallScreen.Detail) Box(Modifier.navigationBarsPadding()) {
                    FloatingEditToolbar(visible = true, materialEffect = true) {
                        when (destination.screen) {
                            CouiMallScreen.Browse -> {
                                FloatingEditToolbarItem(onClick = { push(CouiMallScreen.Cart) }, icon = MallCartIcon,
                                    label = stringResource(R.string.cmall_cart), enabled = !session.busy)
                                FloatingEditToolbarItem(onClick = { push(CouiMallScreen.Addresses) }, icon = COUIIcons.Location,
                                    label = stringResource(R.string.cmall_addresses), enabled = !session.busy)
                            }
                            CouiMallScreen.Detail -> {
                                // Buying sits in the capsule so the detail sheet stays a pure picture gallery;
                                // both entries open the spec/quantity sheet instead of writing straight away.
                                FloatingEditToolbarItem(onClick = { purchase = MallPurchase.Cart }, icon = MallCartIcon,
                                    label = stringResource(R.string.cmall_add_cart), enabled = detailOpen)
                                FloatingEditToolbarItem(onClick = { purchase = MallPurchase.Buy }, icon = MallBuyIcon,
                                    label = stringResource(R.string.cmall_buy), enabled = detailOpen)
                            }
                            CouiMallScreen.Cart -> {
                                // Browsing back is the top-left arrow's job; the capsule only edits, removes
                                // and checks out, and re-specifying a line needs exactly one selected row.
                                val cartReady = canWrite && !session.busy && !session.writeUncertain && !session.orderUncertain
                                val checkoutReady = cartReady && cartSelected.isNotEmpty() &&
                                    cartSelected.all { row -> row.maximum?.let { row.quantity <= it } == true }
                                FloatingEditToolbarItem(onClick = { cartEditing?.let { cartEditor = it } }, icon = COUIIcons.Edit,
                                    label = stringResource(R.string.cmall_toolbar_edit), enabled = cartReady && cartEditing != null)
                                FloatingEditToolbarItem(onClick = {
                                    ask(R.string.cmall_remove_cart) { session.removeCart(cartSelected); selectedCart = emptySet() }
                                }, icon = COUIIcons.Delete, label = stringResource(R.string.cmall_toolbar_remove),
                                    enabled = cartReady && cartSelected.isNotEmpty())
                                FloatingEditToolbarItem(onClick = { checkout(cartSelected.map { it.orderLine() }) },
                                    icon = MallPayIcon, label = stringResource(R.string.cmall_checkout), enabled = checkoutReady)
                            }
                            else -> {
                                // Address list: every entry greys out until it has a target, and "set default"
                                // stays grey while the selected address is already the default one.
                                val target = selectedAddress
                                FloatingEditToolbarItem(onClick = { editing = null; addressEditor = true },
                                    icon = COUIIcons.Add, label = stringResource(R.string.cmall_toolbar_add), enabled = canWrite && !session.busy)
                                FloatingEditToolbarItem(onClick = { target?.let { editing = it; addressEditor = true } },
                                    icon = COUIIcons.Edit, label = stringResource(R.string.cmall_toolbar_edit),
                                    enabled = canWrite && !session.busy && target != null)
                                FloatingEditToolbarItem(onClick = {
                                    target?.let { row -> ask(R.string.cmall_make_default) { session.defaultAddress(row) } }
                                }, icon = COUIIcons.Pin, label = stringResource(R.string.cmall_make_default),
                                    enabled = canWrite && !session.busy && target != null && !target.default)
                                FloatingEditToolbarItem(onClick = {
                                    target?.let { row -> ask(R.string.cmall_delete_address) { session.deleteAddress(row); selectedAddress = null } }
                                }, icon = COUIIcons.Delete, label = stringResource(R.string.cmall_toolbar_remove),
                                    enabled = canWrite && !session.busy && target != null)
                            }
                        }
                    }
                }
            },
            overlays = {
                CouiOverlayDialog(show = confirm != null, title = if (confirmTitle != 0) stringResource(confirmTitle) else "",
                    summary = stringResource(if (confirmTitle == R.string.cmall_place_order) R.string.cmall_order_confirm else R.string.cmall_confirm_change),
                    onDismissRequest = { confirm = null }) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(stringResource(R.string.cmall_cancel)) { confirm = null },
                        positive = DialogButtonBarAction(stringResource(R.string.cmall_confirm), recommended = true, enabled = canWrite) {
                            val action = confirm; confirm = null; action?.invoke()
                        },
                    )
                }
                MallAddressEditor(addressEditor, editing, session.busy || session.writeUncertain || session.orderUncertain, onDismiss = { addressEditor = false }, onSave = {
                    addressEditor = false
                    ask(R.string.cmall_save_address) { session.saveAddress(it) }
                })
                MallCartLineEditor(cartEditor, session.cartEdit, session.busy || session.writeUncertain || session.orderUncertain,
                    onLoad = { session.editCartLine(it) },
                    onDismiss = { cartEditor = null },
                    onSave = { row, skuId, count ->
                        cartEditor = null
                        ask(R.string.cmall_save) { session.cartLine(row, skuId, count) }
                    })
                MallSkuSheet(show = purchase != null && detailProduct != null,
                    title = if (purchase == MallPurchase.Buy) R.string.cmall_buy else R.string.cmall_add_cart,
                    detail = detailProduct, initialSku = selectedSku, initialCount = chosenCount ?: 1,
                    busy = !canWrite, changedOnly = false,
                    onDismiss = { purchase = null },
                    onSave = { skuId, count ->
                        val product = detailProduct
                        val intent = purchase
                        selectedSku = skuId
                        quantity = count.toString()
                        purchase = null
                        if (product != null) {
                            val line = CouiMallOrderLine(product.product.id, product.product.name, skuId, count)
                            if (intent == MallPurchase.Buy) checkout(listOf(line)) else ask(R.string.cmall_add_cart) { session.addToCart(line) }
                        }
                    })
            },
        ) {
            if (session.busy) item(key = "loading") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_loading)) } } }
            if (session.failure.isNotBlank()) item(key = "failure") {
                MallCard { item { BasicComponent(title = stringResource(R.string.cmall_failed), summary = stringResource(mallFailure(session.failure)),
                    enabled = !session.busy, onClick = ::reload) } }
            }
            if (session.writeUncertain) item(key = "pending_write") { MallCard {
                item { BasicComponent(title = stringResource(R.string.cmall_failed), summary = stringResource(R.string.cmall_write_unknown)) }
                item { BasicComponent(title = stringResource(R.string.cmall_reconcile), enabled = !session.busy, onClick = session::reconcileWrites) }
            } }
            if (session.orderUncertain && destination.screen != CouiMallScreen.Checkout) item(key = "pending_order") { MallCard {
                item { BasicComponent(title = stringResource(R.string.cmall_order_unknown), summary = stringResource(R.string.cmall_order_unknown_hint)) }
            } }
            when (destination.screen) {
                CouiMallScreen.Browse -> {

                    if (session.products?.isEmpty() == true) item { MallEmpty(R.string.cmall_no_products) }
                    if (session.products != null) item(key = "product_grid") {
                        ResponsiveGrid(session.products.orEmpty(), !session.busy) { product -> push(CouiMallScreen.Detail, product.id) }
                    }
                    if (session.products != null && session.products.orEmpty().size < (session.productTotal ?: 0)) item { MallAction(R.string.cmall_more, !session.busy, session::moreProducts) }
                }
                CouiMallScreen.Detail -> {
                    val detail = session.detail
                    if (detail != null) {
                        item(key = "product") { MallDetailHeader(detail.product) }
                        // The detail sheet is pictures only: the announcement text is never rendered, and every
                        // picture keeps its own aspect ratio so a long sheet reads as one continuous image.
                        detail.images.forEachIndexed { index, image ->
                            item(key = "detail_image_" + index) { MallImage(image, detail.product.name, height = null, crop = false) }
                        }
                        // No spec or quantity block here: both live in the purchase sheet the capsule opens,
                        // so this page stays a pure picture gallery.
                    }
                }
                CouiMallScreen.Cart -> {
                    val rows = session.cart
                    if (rows?.isEmpty() == true) item { MallEmpty(R.string.cmall_cart_empty) }
                    items(rows.orEmpty(), key = { "cart_" + it.id }) { row ->
                        MallCartLineRow(row, row.id in selectedCart, session.busy || session.writeUncertain || session.orderUncertain,
                            onSelected = { checked -> selectedCart = if (checked) selectedCart + row.id else selectedCart - row.id })
                    }
                }
                CouiMallScreen.Addresses -> {
                    val rows = session.addresses.orEmpty()
                    val checkedId = selectedAddress?.id ?: rows.firstOrNull { it.default }?.id
                    if (session.addresses?.isEmpty() == true) item(key = "address_empty") { MallCard { item {
                        BasicComponent(title = stringResource(R.string.cmall_address_empty), summary = stringResource(R.string.cmall_address_empty_hint))
                    } } }
                    items(rows, key = { "address_" + it.id }) { address ->
                        MallCard { item {
                            // One radio row per address with the mark on the trailing edge; the default address
                            // is preselected so the capsule actions always have a target.
                            RadioButtonPreference(
                                title = address.name + " · " + address.phone,
                                summary = address.formatted + if (address.default) " · " + stringResource(R.string.cmall_default) else "",
                                selected = checkedId == address.id,
                                onClick = { selectedAddress = address; session.selectAddress(address) },
                                radioButtonLocation = RadioButtonLocation.End,
                                enabled = !session.busy,
                            )
                        } }
                    }
                }
                CouiMallScreen.MyOrders -> {
                    val rows = session.orderList.orEmpty()
                    if (session.orderList != null && rows.isEmpty()) item(key = "orders_empty") { MallEmpty(R.string.cmall_order_empty) }
                    items(rows, key = { "order_" + it.id }) { order ->
                        MallOrderCard(order) { push(CouiMallScreen.OrderDetail, order.id) }
                    }
                    if (session.orderMore) item(key = "orders_more") { MallAction(R.string.cmall_more, !session.busy) { session.orders(session.orderFilter, more = true) } }
                }
                CouiMallScreen.OrderDetail -> {
                    val detail = session.orderDetail
                    if (detail == null) {
                        if (!session.busy) item(key = "order_detail_empty") { MallEmpty(R.string.cmall_request_failed) }
                    } else {
                        item(key = "od_head") { MallCard {
                            item { BasicComponent(title = stringResource(mallOrderState(detail.order.state)),
                                summary = stringResource(R.string.cmall_order_no) + " " + detail.order.id) }
                        } }
                        item(key = "od_address") { MallCard { item {
                            BasicComponent(title = stringResource(R.string.cmall_shipping_address),
                                summary = listOf(detail.receiveName + " · " + detail.receivePhone, detail.region, detail.address)
                                    .filter(String::isNotBlank).joinToString("\n"))
                        } } }
                        detail.order.items.forEachIndexed { index, line ->
                            item(key = "od_item_" + index) { MallCard { item {
                                BasicComponent(title = line.name,
                                    summary = listOf(line.spec, stringResource(R.string.cmall_quantity_value, line.quantity))
                                        .filter(String::isNotBlank).joinToString(" · "),
                                    startAction = { MallThumb(line.image, line.name) })
                            } } }
                        }
                        item(key = "od_amount") { MallCard {
                            item { BasicComponent(title = stringResource(R.string.cmall_cash_total), summary = detail.order.cashTotal?.toPlainString() ?: stringResource(R.string.cmall_unknown)) }
                            item { BasicComponent(title = stringResource(R.string.cmall_shipping), summary = detail.freight?.toPlainString() ?: stringResource(R.string.cmall_unknown)) }
                            item { BasicComponent(title = stringResource(R.string.cmall_cash_due), summary = detail.order.cash?.toPlainString() ?: stringResource(R.string.cmall_unknown)) }
                            item { BasicComponent(title = stringResource(R.string.cmall_points_due), summary = detail.order.integral?.toPlainString() ?: stringResource(R.string.cmall_unknown)) }
                        } }
                        if (detail.order.deliveryNo.isNotBlank()) item(key = "od_delivery") { MallCard { item {
                            BasicComponent(title = stringResource(R.string.cmall_order_logistics),
                                summary = listOf(detail.order.deliveryCompany, detail.order.deliveryNo).filter(String::isNotBlank).joinToString(" · "))
                        } } }
                        val times = listOf(
                            R.string.cmall_order_create_time to detail.createDate,
                            R.string.cmall_order_pay_time to detail.payTime,
                            R.string.cmall_order_delivery_time to detail.deliveryTime,
                            R.string.cmall_order_receipt_time to detail.receiptTime,
                        ).filter { it.second.isNotBlank() }
                        if (times.isNotEmpty()) item(key = "od_time") { MallCard {
                            times.forEach { (label, value) -> item { BasicComponent(title = stringResource(label), summary = value) } }
                        } }
                    }
                }
                CouiMallScreen.Checkout -> {
                    item(key = "shipping") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_shipping_address),
                        summary = session.selectedAddress?.let { it.name + " · " + it.phone + "\n" + it.formatted } ?: stringResource(R.string.cmall_address_required),
                        enabled = !session.busy, onClick = { push(CouiMallScreen.Addresses) }) } } }
                    items(session.orderLines, key = { "order_line_" + it.skuId }) { line -> MallCard { item { BasicComponent(title = line.name, summary = stringResource(R.string.cmall_quantity_value, line.quantity)) } } }
                    item(key = "integral") { MallCard {
                        item { InputPreference(value = integralText, onValueChange = { value ->
                            integralText = value.filter(Char::isDigit).take(12)
                            session.integral(integralText.toBigDecimalOrNull() ?: BigDecimal.ZERO)
                        }, title = stringResource(R.string.cmall_points_to_use), hint = stringResource(R.string.cmall_points_hint), maxCount = 12, enabled = canWrite && session.orderId.isBlank()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_quote), summary = stringResource(R.string.cmall_quote_hint),
                            enabled = canWrite && session.orderId.isBlank() && integralText.toBigDecimalOrNull() != null && session.selectedAddress?.valid() == true,
                            onClick = session::calculateOrder) }
                    } }
                    session.quote?.let { quote -> item(key = "quote") { MallCard {
                        item { BasicComponent(title = stringResource(R.string.cmall_cash_total), summary = quote.cashTotal.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_points_total), summary = quote.integralTotal.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_shipping), summary = quote.shipping.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_coupon_discount), summary = quote.coupon.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_points_discount), summary = quote.integralDiscount.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_cash_due), summary = quote.cash.toPlainString()) }
                        item { BasicComponent(title = stringResource(R.string.cmall_points_due), summary = quote.integral.toPlainString()) }
                    } } }
                    if (session.orderUncertain) item { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_order_unknown), summary = stringResource(R.string.cmall_order_unknown_hint)) } } }
                    item(key = "payment_limit") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_payment_title), summary = stringResource(R.string.cmall_payment_pending)) } } }
                    item(key = "place_order") { MallAction(R.string.cmall_place_order, !session.busy && !session.writeUncertain && !session.orderUncertain && session.orderId.isBlank() && session.quote != null) { ask(R.string.cmall_place_order, session::createOrder) } }
                }
                CouiMallScreen.Ledger -> {
                    item(key = "balance") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_balance), endActions = {
                        Text(session.totalPoints?.stripTrailingZeros()?.toPlainString() ?: stringResource(R.string.cmall_unknown),
                            style = COUITheme.textStyles.headlineM, color = COUITheme.colorScheme.labelPrimary)
                    }) } } }
                    if (session.ledger?.isEmpty() == true) item { MallEmpty(R.string.cmall_ledger_empty) }
                    items(session.ledger.orEmpty().size, key = { "ledger_" + it }) { index ->
                        val row = session.ledger.orEmpty()[index]
                        val score = CouiMallContract.text(row, "integralScore").toBigDecimalOrNull()
                        val amount = score?.let { value -> MallLedgerAmount(value) } ?: stringResource(R.string.cmall_unknown)
                        MallCard { item { BasicComponent(title = CouiMallContract.text(row, "name").ifBlank { stringResource(R.string.cmall_ledger_record) },
                            summary = CouiMallContract.text(row, "myDateStr").ifBlank { CouiMallContract.text(row, "createDateStr") },
                            endActions = {
                                Text(amount, style = COUITheme.textStyles.headlineS,
                                    color = if (score != null && score.signum() > 0) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary)
                            }) } }
                    }
                    item(key = "ledger_scope") { MallCard { item { BasicComponent(summary = stringResource(R.string.cmall_ledger_recent)) } } }
                }
                CouiMallScreen.Order -> {
                    item(key = "created_order") { MallCard {
                        item { BasicComponent(title = stringResource(R.string.cmall_order_created), summary = session.orderId) }
                        item { BasicComponent(title = stringResource(R.string.cmall_payment_title), summary = stringResource(R.string.cmall_payment_pending)) }
                        item { BasicComponent(title = stringResource(R.string.cmall_order_status), summary = stringResource(R.string.cmall_order_status_unknown)) }
                    } }
                }
            }
        }
    }
}

@Composable
private fun MallCard(content: io.github.suqi8.coui.kmp.basic.CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun MallEmpty(title: Int) { EmptyState(title = stringResource(title), modifier = Modifier.fillMaxWidth().padding(16.dp)) }

@Composable
private fun MallOrderCard(order: CouiMallOrder, onClick: () -> Unit) {
    MallCard {
        item {
            BasicComponent(
                title = stringResource(mallOrderState(order.state)),
                summary = listOf(stringResource(R.string.cmall_order_no) + " " + order.id,
                    order.cash?.toPlainString()?.let { stringResource(R.string.cmall_price_cash, it) },
                    order.integral?.toPlainString()?.let { stringResource(R.string.cmall_price_points, it) })
                    .filterNotNull().joinToString(" · "),
                onClick = onClick,
            )
        }
        order.items.take(3).forEach { line ->
            item {
                BasicComponent(title = line.name,
                    summary = listOf(line.spec, stringResource(R.string.cmall_quantity_value, line.quantity))
                        .filter(String::isNotBlank).joinToString(" · "),
                    startAction = { MallThumb(line.image, line.name) }, onClick = onClick)
            }
        }
    }
}

// Signed point amounts read as a spend or a reward: "−2600" spent, "+120" earned.
private fun MallLedgerAmount(value: BigDecimal): String {
    val sign = when {
        value.signum() > 0 -> "+"
        value.signum() < 0 -> "\u2212"
        else -> ""
    }
    return sign + value.abs().stripTrailingZeros().toPlainString()
}

private fun mallOrderState(state: CouiMallOrderState): Int = when (state) {
    CouiMallOrderState.Unpaid -> R.string.cmall_order_tab_unpaid
    CouiMallOrderState.Unshipped -> R.string.cmall_order_tab_unshipped
    CouiMallOrderState.Shipped -> R.string.cmall_order_tab_shipped
    CouiMallOrderState.Uncommented -> R.string.cmall_order_tab_uncommented
    CouiMallOrderState.Done -> R.string.cmall_order_tab_done
    CouiMallOrderState.Unknown -> R.string.cmall_unknown
}

@Composable
private fun MallAction(title: Int, enabled: Boolean, action: () -> Unit) { MallCard { item { BasicComponent(title = stringResource(title), enabled = enabled, onClick = action) } } }

@Composable
private fun mallPrice(price: CouiMallPrice): String = listOf(
    price.cash?.let { stringResource(R.string.cmall_price_cash, it.toPlainString()) } ?: stringResource(R.string.cmall_cash_unknown),
    price.integral?.let { stringResource(R.string.cmall_price_points, it.toPlainString()) } ?: stringResource(R.string.cmall_points_unknown),
).joinToString(" · ")

@Composable
private fun MallImage(url: String, name: String, height: Dp? = 148.dp, crop: Boolean = true) {
    var bitmap by remember(url) { mutableStateOf(CouiMallImageLoader.peek(url)) }
    LaunchedEffect(url) {
        // A blank URL means the contract mapped no picture at all, which is a different bug from a
        // rejected download; the loader only logs the latter.
        if (bitmap == null) {
            if (url.isBlank()) Log.w("CouiMallImage", "blank-url name=$name") else bitmap = CouiMallImageLoader.load(url)
        }
    }
    val picture = bitmap
    // A null height means "as tall as the picture is": detail sheets are long screenshots, so a fixed
    // height would only ever show a crop of the first screen.
    val ratio = picture?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }?.takeIf { it > 0.02f }
    val size = when {
        height != null -> Modifier.height(height)
        ratio != null -> Modifier.aspectRatio(ratio)
        else -> Modifier.height(240.dp)
    }
    // Pictures live inside cards, so the bitmap is clipped to the card corner family; a square bitmap
    // otherwise cuts straight across the rounded corner of the card holding it.
    Box(modifier = Modifier.fillMaxWidth().then(size).clip(RoundedCornerShape(COUIRoundCorner.Normal.L))
        .background(COUITheme.colorScheme.backgroundWithCard), contentAlignment = Alignment.Center) {
        if (picture != null) {
            Image(picture.asImageBitmap(), name, Modifier.fillMaxSize(), contentScale = if (crop) ContentScale.Crop else ContentScale.FillBounds)
        } else {
            Text(stringResource(R.string.cmall_image_unavailable), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
        }
    }
}

/** Detail pages show one product, so it gets the full card width instead of a half-width grid cell. */
@Composable
private fun MallDetailHeader(product: CouiMallProduct) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            MallImage(product.image, product.name, 220.dp)
            Text(product.name, style = COUITheme.textStyles.bodyL, modifier = Modifier.padding(top = 10.dp))
            Text(mallPrice(product.price), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResponsiveGrid(products: List<CouiMallProduct>, enabled: Boolean, onClick: (CouiMallProduct) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        maxItemsInEachRow = 2,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        products.forEach { product ->
            // The whole tile is the target: tapping the picture used to do nothing, because only the
            // caption carried the click handler.
            Card(Modifier.fillMaxWidth(0.48f).height(244.dp).clickable(enabled = enabled) { onClick(product) }) {
                Column(Modifier.padding(10.dp).fillMaxWidth()) {
                    MallImage(product.image, product.name)
                    Text(product.name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text(mallPrice(product.price), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** One cart line: a checkbox row whose start slot carries the product picture. */
@Composable
private fun MallCartLineRow(row: CouiMallCartLine, selected: Boolean, busy: Boolean, onSelected: (Boolean) -> Unit) {
    MallCard {
        item { CheckboxPreference(
            title = row.product.name,
            summary = listOf(row.description, mallPrice(row.product.price), "×" + row.quantity).filter(String::isNotBlank).joinToString(" · "),
            checked = selected,
            onCheckedChange = onSelected,
            startAction = { MallThumb(row.product.image, row.product.name) },
            checkboxLocation = CheckboxLocation.End,
            enabled = !busy,
        ) }
    }
}

/** Square product picture used inside a preference's icon slot (cart rows and the edit sheet). */
@Composable
private fun MallThumb(url: String, name: String, size: Dp = 44.dp) {
    var bitmap by remember(url) { mutableStateOf(CouiMallImageLoader.peek(url)) }
    LaunchedEffect(url) { if (bitmap == null && url.isNotBlank()) bitmap = CouiMallImageLoader.load(url) }
    Box(Modifier.size(size).clip(RoundedCornerShape(COUIRoundCorner.Normal.M)).background(COUITheme.colorScheme.backgroundWithCard),
        contentAlignment = Alignment.Center) {
        val picture = bitmap
        if (picture != null) Image(picture.asImageBitmap(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** Which purchase the detail sheet is collecting a spec and an amount for. */
private enum class MallPurchase { Cart, Buy }

/**
 * Cart line editor: the cart row is the sheet's seed and the only thing a save may change.
 */
@Composable
private fun MallCartLineEditor(row: CouiMallCartLine?, detail: CouiMallDetail?, busy: Boolean,
    onLoad: (CouiMallCartLine) -> Unit, onDismiss: () -> Unit, onSave: (CouiMallCartLine, String, Int) -> Unit) {
    val line = row
    LaunchedEffect(row) { row?.let(onLoad) }
    MallSkuSheet(show = line != null, title = R.string.cmall_toolbar_edit, detail = detail,
        initialSku = line?.skuId.orEmpty(), initialCount = line?.quantity ?: 1, busy = busy, changedOnly = true,
        onDismiss = onDismiss, onSave = { skuId, count -> line?.let { onSave(it, skuId, count) } })
}

/**
 * Spec (single choice) + amount (stepper) sheet, shared by the cart editor and both detail purchase entries.
 * Saving and closing live in the sheet's own top bar action icons, as requested.
 */
@Composable
private fun MallSkuSheet(show: Boolean, title: Int, detail: CouiMallDetail?, initialSku: String, initialCount: Int,
    busy: Boolean, changedOnly: Boolean, onDismiss: () -> Unit, onSave: (String, Int) -> Unit) {
    var skuId by remember(show, initialSku, initialCount) { mutableStateOf(initialSku) }
    var count by remember(show, initialSku, initialCount) { mutableStateOf(initialCount.coerceAtLeast(1)) }
    val skus = detail?.skus.orEmpty()
    LaunchedEffect(skus, show) {
        if (show && skus.none { it.id == skuId }) {
            val first = skus.firstOrNull { (detail?.maximum(it) ?: 0) > 0 } ?: skus.firstOrNull()
            first?.let { skuId = it.id }
        }
    }
    val chosen = skus.singleOrNull { it.id == skuId }
    val maximum = chosen?.let { detail?.maximum(it) }
    val target = detail
    val ready = !busy && target != null && chosen != null && count > 0 &&
        (maximum?.let { count <= it } != false) && (!changedOnly || chosen.id != initialSku || count != initialCount)
    CouiBottomSheet(
        show = show,
        title = stringResource(title),
        onDismiss = onDismiss,
        startAction = {
            IconButton(onClick = onDismiss) {
                Icon(COUIIcons.ChevronBackward, stringResource(R.string.cmall_cancel), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
        },
        endAction = {
            IconButton(onClick = { val picked = chosen ?: return@IconButton; if (ready) onSave(picked.id, count) }, enabled = ready) {
                Icon(COUIIcons.Ok, stringResource(R.string.cmall_save), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            CardListGroup {
                item { StepperPreference(value = count, onValueChange = { count = it }, title = stringResource(R.string.cmall_quantity),
                    minValue = 1, maxValue = maximum ?: 99, enabled = !busy) }
            }
            Text(stringResource(R.string.cmall_specification), Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            CardListGroup {
                if (skus.isEmpty()) item { BasicComponent(title = stringResource(R.string.cmall_stock_unknown), enabled = false) }
                skus.forEach { sku -> item {
                    RadioButtonPreference(
                        title = sku.description.ifBlank { stringResource(R.string.cmall_standard_sku) },
                        selected = sku.id == skuId,
                        onClick = { skuId = sku.id; if (maximum != null && count > maximum) count = maximum },
                        summary = mallPrice(sku.price) + " · " + (target?.maximum(sku)?.let { stringResource(R.string.cmall_available, it) }
                            ?: stringResource(R.string.cmall_stock_unknown)),
                        radioButtonLocation = RadioButtonLocation.End,
                        enabled = !busy && target != null && target.saleFlag == "1" && (target.maximum(sku) ?: 0) > 0,
                    )
                } }
            }
        }
    }
}

@Composable
private fun MallAddressEditor(show: Boolean, address: CouiMallAddress?, busy: Boolean, onDismiss: () -> Unit, onSave: (CouiMallAddress) -> Unit) {
    val context = LocalContext.current
    val table = remember(context) { CouiMallRegions.all(context) }
    var name by remember(show, address) { mutableStateOf(address?.name.orEmpty()) }
    var phone by remember(show, address) { mutableStateOf(address?.phone.orEmpty()) }
    var province by remember(show, address) { mutableStateOf(address?.province.orEmpty()) }
    var city by remember(show, address) { mutableStateOf(address?.city.orEmpty()) }
    var region by remember(show, address) { mutableStateOf(address?.region.orEmpty()) }
    var detail by remember(show, address) { mutableStateOf(address?.detail.orEmpty()) }
    var default by remember(show, address) { mutableStateOf(address?.default ?: false) }
    val provinceNode = table.firstOrNull { it.code == province }
    val cities = provinceNode?.children.orEmpty()
    val cityNode = cities.firstOrNull { it.code == city }
    val districts = cityNode?.children.orEmpty()
    // A region outside the bundled table (an older address, or Hong Kong / Macao / Taiwan) keeps its raw
    // codes until the user picks one here; nothing is rewritten behind their back.
    val unresolved = province.isNotBlank() && provinceNode == null
    val regionName = listOfNotNull(provinceNode?.name, cityNode?.label(provinceNode), districts.firstOrNull { it.code == region }?.name)
        .joinToString("")
    val draft = CouiMallAddress(address?.id.orEmpty(), name, phone, province, city, region, detail, default,
        regionName.ifBlank { address?.regionName.orEmpty() })
    val placeholder = stringResource(R.string.cmall_region_select)
    val provinceNames = table.map { it.name }
    val cityNames = if (cities.isEmpty()) listOf(placeholder) else cities.map { it.label(provinceNode) }
    val districtNames = if (districts.isEmpty()) listOf(placeholder) else districts.map { it.name }
    CouiBottomSheet(
        show = show,
        title = stringResource(if (address == null) R.string.cmall_add_address else R.string.cmall_edit_address),
        onDismiss = onDismiss,
        startAction = {
            IconButton(onClick = onDismiss) {
                Icon(COUIIcons.ChevronBackward, stringResource(R.string.cmall_cancel), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
        },
        endAction = {
            IconButton(onClick = { if (!busy && draft.valid()) onSave(draft) }, enabled = !busy && draft.valid()) {
                Icon(COUIIcons.Ok, stringResource(R.string.cmall_save_address), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            CardListGroup {
                item { InputPreference(value = name, onValueChange = { name = it.take(40) }, title = stringResource(R.string.cmall_receiver), maxCount = 40, enabled = !busy) }
                item { InputPreference(value = phone, onValueChange = { phone = it.take(20) }, title = stringResource(R.string.cmall_phone), maxCount = 20, enabled = !busy) }
            }
            if (unresolved) {
                Text(stringResource(R.string.cmall_region_unsupported), Modifier.padding(start = 4.dp, top = 12.dp),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
            CardListGroup {
                // Names instead of codes: the picker keeps the six-digit code the service stores.
                item { OverlayDropdownPreference(
                    items = provinceNames,
                    selectedIndex = table.indexOfFirst { it.code == province }.coerceAtLeast(0),
                    title = stringResource(R.string.cmall_province),
                    enabled = !busy,
                    onSelectedIndexChange = { index ->
                        val picked = table.getOrNull(index) ?: return@OverlayDropdownPreference
                        province = picked.code
                        val onlyCity = picked.children.singleOrNull()
                        city = onlyCity?.code.orEmpty()
                        region = onlyCity?.children?.singleOrNull()?.code.orEmpty()
                    },
                ) }
                item { OverlayDropdownPreference(
                    items = cityNames,
                    selectedIndex = cities.indexOfFirst { it.code == city }.coerceAtLeast(0),
                    title = stringResource(R.string.cmall_city),
                    enabled = !busy && cities.isNotEmpty(),
                    onSelectedIndexChange = { index ->
                        val picked = cities.getOrNull(index) ?: return@OverlayDropdownPreference
                        city = picked.code
                        region = picked.children.singleOrNull()?.code.orEmpty()
                    },
                ) }
                item { OverlayDropdownPreference(
                    items = districtNames,
                    selectedIndex = districts.indexOfFirst { it.code == region }.coerceAtLeast(0),
                    title = stringResource(R.string.cmall_region),
                    enabled = !busy && districts.isNotEmpty(),
                    onSelectedIndexChange = { index -> districts.getOrNull(index)?.let { region = it.code } },
                ) }
            }
            CardListGroup {
                item { InputPreference(value = detail, onValueChange = { detail = it.take(200) }, title = stringResource(R.string.cmall_street), maxCount = 200, enabled = !busy) }
                item { SwitchPreference(checked = default, onCheckedChange = { default = it }, title = stringResource(R.string.cmall_default), enabled = !busy) }
            }
        }
    }
}
private fun mallFailure(reason: String): Int = when (reason) {
    "AUTH", "STALE" -> R.string.cmall_auth_changed
    "STOCK" -> R.string.cmall_stock_changed
    "ADDRESS" -> R.string.cmall_address_required
    "QUOTE" -> R.string.cmall_quote_expired
    "ORDER_UNKNOWN" -> R.string.cmall_order_unknown_hint
    "WRITE_UNKNOWN" -> R.string.cmall_write_unknown
    else -> R.string.cmall_request_failed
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
