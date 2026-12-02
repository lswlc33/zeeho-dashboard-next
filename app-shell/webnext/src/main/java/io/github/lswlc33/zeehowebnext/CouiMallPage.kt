package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.theme.COUITheme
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
    var editing by remember { mutableStateOf<CouiMallAddress?>(null) }
    var selectedAddress by remember { mutableStateOf<CouiMallAddress?>(null) }
    var addressEditor by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmTitle by remember { mutableStateOf(0) }
    var integralText by remember { mutableStateOf("0") }
    fun push(screen: CouiMallScreen, product: String = "") {
        if (!session.busy) { confirm = null; addressEditor = false; navigation = navigation.push(screen, product) }
    }
    fun back() {
        confirm = null; addressEditor = false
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
        }
    }
    LaunchedEffect(destination) { selectedSku = ""; quantity = "1"; reload() }
    LaunchedEffect(session.orderId) {
        if (session.orderId.isNotBlank() && destination.screen == CouiMallScreen.Checkout)
            navigation = navigation.push(CouiMallScreen.Order)
    }
    BackHandler(onBack = ::back)
    val (refreshing, refresh) = rememberCouiPullRefresh(session.busy, ::reload)
    val title = when (destination.screen) {
        CouiMallScreen.Browse -> R.string.cmall_title
        CouiMallScreen.Detail -> R.string.cmall_detail
        CouiMallScreen.Cart -> R.string.cmall_cart
        CouiMallScreen.Addresses -> R.string.cmall_addresses
        CouiMallScreen.Checkout -> R.string.cmall_checkout
        CouiMallScreen.Ledger -> R.string.cmall_ledger
        CouiMallScreen.Order -> R.string.cmall_order
    }
    CouiPage(
        title = stringResource(title), modifier = modifier, onBack = ::back, wide = isWideWindow(),
        refreshing = refreshing, onRefresh = if (destination.screen == CouiMallScreen.Order) null else refresh,
        actions = {
            IconButton(onClick = { push(CouiMallScreen.Cart) }, enabled = !session.busy) {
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
            IconButton(onClick = { push(CouiMallScreen.Ledger) }, enabled = !session.busy) {
                Icon(MallLedgerIcon, stringResource(R.string.cmall_ledger), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
            if (destination.screen == CouiMallScreen.Cart) {
                IconButton(onClick = { push(CouiMallScreen.Addresses) }, enabled = !session.busy) {
                    Icon(COUIIcons.Location, stringResource(R.string.cmall_addresses), Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                }
            }
        },

        topBarBottomContent = if (destination.screen == CouiMallScreen.Browse) {
            {
                val categories = session.categories.orEmpty()
                val selectedCategory = categories.indexOfFirst { it.id == session.category }.coerceAtLeast(0)
                TabRowWithContour(
                    tabs = categories.map { it.name }.ifEmpty { listOf(stringResource(R.string.cmall_categories)) },
                    selectedTabIndex = selectedCategory.coerceAtMost((categories.size - 1).coerceAtLeast(0)),
                    onTabSelected = { index -> categories.getOrNull(index)?.let { if (!session.busy) session.category(it.id) } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp)
                )
            }
        } else {
            {}
        },
        floatingToolbar = {
            FloatingEditToolbar(visible = destination.screen == CouiMallScreen.Addresses, materialEffect = true) {
                    FloatingEditToolbarItem(
                        onClick = { if (canWrite) { editing = null; addressEditor = true } },
                        icon = COUIIcons.Add,
                        label = stringResource(R.string.cmall_add_address),
                        enabled = canWrite
                    )
                    FloatingEditToolbarItem(
                        onClick = { if (canWrite) { editing = selectedAddress; addressEditor = true } },
                        icon = COUIIcons.Settings,
                        label = stringResource(R.string.cmall_edit_address),
                        enabled = canWrite && selectedAddress != null
                    )
                    FloatingEditToolbarItem(
                        onClick = { selectedAddress?.let { target -> ask(R.string.cmall_delete_address) { session.deleteAddress(target); selectedAddress = null } } },
                        icon = COUIIcons.Delete,
                        label = stringResource(R.string.cmall_delete_address),
                        enabled = canWrite && selectedAddress != null
                    )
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
                    item(key = "product") { ResponsiveGrid(listOf(detail.product), false) {} }
                    item(key = "description") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_description), summary = detail.description.ifBlank { stringResource(R.string.cmall_description_empty) }) } } }
                    if (detail.detailImage.isNotBlank()) item(key = "detail_image") { MallImage(detail.detailImage, detail.product.name) }
                    item(key = "skus_title") { PreferenceCategory(title = stringResource(R.string.cmall_select_sku)) }
                    item(key = "sku_choices") { MallCard { detail.skus.forEach { sku -> item {
                        BasicComponent(title = sku.description.ifBlank { stringResource(R.string.cmall_standard_sku) },
                            summary = mallPrice(sku.price) + " · " + (detail.maximum(sku)?.let { stringResource(R.string.cmall_available, it) } ?: stringResource(R.string.cmall_stock_unknown)) +
                                if (selectedSku == sku.id) " · " + stringResource(R.string.cmall_selected) else "",
                            enabled = !session.busy && detail.saleFlag == "1" && (detail.maximum(sku) ?: 0) > 0,
                            onClick = { selectedSku = sku.id; quantity = "1" })
                    } } } }
                    val sku = detail.skus.singleOrNull { it.id == selectedSku }
                    val count = quantity.toIntOrNull()
                    val purchasable = !session.busy && !session.writeUncertain && !session.orderUncertain && sku != null && count != null && count > 0 && detail.saleFlag == "1" && detail.maximum(sku)?.let { count <= it } == true
                    item(key = "quantity") { MallCard { item { InputPreference(value = quantity,
                        onValueChange = { quantity = it.filter(Char::isDigit).take(6) }, title = stringResource(R.string.cmall_quantity), maxCount = 6, enabled = !session.busy) } } }
                    item(key = "add_cart") { MallAction(R.string.cmall_add_cart, purchasable) {
                        val line = CouiMallOrderLine(detail.product.id, detail.product.name, selectedSku, count ?: 0)
                        ask(R.string.cmall_add_cart) { session.addToCart(line) }
                    } }
                    item(key = "buy") { MallAction(R.string.cmall_buy, purchasable) { checkout(listOf(CouiMallOrderLine(detail.product.id, detail.product.name, selectedSku, count ?: 0))) } }
                }
            }
            CouiMallScreen.Cart -> {
                val rows = session.cart
                if (rows?.isEmpty() == true) item { MallEmpty(R.string.cmall_cart_empty) }
                items(rows.orEmpty(), key = { "cart_" + it.id }) { row ->
                    MallCartRow(row, row.id in selectedCart, session.busy || session.writeUncertain || session.orderUncertain,
                        onSelected = { checked -> selectedCart = if (checked) selectedCart + row.id else selectedCart - row.id },
                        onQuantity = { value -> ask(R.string.cmall_change_quantity) { session.cartQuantity(row, value) } },
                        onRemove = { ask(R.string.cmall_remove_cart) { session.removeCart(listOf(row)) } },
                        onDetail = { push(CouiMallScreen.Detail, row.product.id) })
                }
                val selected = rows.orEmpty().filter { it.id in selectedCart }
                val valid = selected.isNotEmpty() && selected.all { row -> row.maximum?.let { row.quantity <= it } == true }
                item(key = "cart_actions") { MallCard {
                    item { BasicComponent(title = stringResource(R.string.cmall_select_all), enabled = !session.busy && !rows.isNullOrEmpty(), onClick = { selectedCart = rows.orEmpty().map { it.id }.toSet() }) }
                    item { BasicComponent(title = stringResource(R.string.cmall_cart_quote), enabled = !session.busy && valid, onClick = { session.calculateCart(selected) }) }
                    item { BasicComponent(title = stringResource(R.string.cmall_checkout), enabled = canWrite && valid, onClick = { checkout(selected.map { it.orderLine() }) }) }
                    item { BasicComponent(title = stringResource(R.string.cmall_remove_selected), enabled = canWrite && selected.isNotEmpty(), onClick = { ask(R.string.cmall_remove_cart) { session.removeCart(selected) } }) }
                } }
                session.cartQuote?.takeIf { priced -> priced.map { it.id to it.orderLine() }.toSet() == selected.map { it.id to it.orderLine() }.toSet() }?.let { priced -> items(priced, key = { "quoted_" + it.id }) { row ->
                    MallCard { item { BasicComponent(title = row.product.name, summary = stringResource(R.string.cmall_quoted_price, mallPrice(row.product.price))) } }
                } }
            }
            CouiMallScreen.Addresses -> {
                if (session.addresses?.isEmpty() == true) item { MallEmpty(R.string.cmall_address_empty) }
                items(session.addresses.orEmpty(), key = { "address_" + it.id }) { address ->
                    MallCard {
                        item { BasicComponent(title = address.name + " · " + address.phone, summary = address.formatted + if (address.default) " · " + stringResource(R.string.cmall_default) else "",
                            enabled = !session.busy, onClick = { selectedAddress = address; session.selectAddress(address) }) }
                        if (!address.default) item { BasicComponent(title = stringResource(R.string.cmall_make_default), enabled = canWrite, onClick = { ask(R.string.cmall_make_default) { session.defaultAddress(address) } }) }
                    }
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
                item(key = "balance") { MallCard { item { BasicComponent(title = stringResource(R.string.cmall_balance), summary = session.totalPoints?.toPlainString() ?: stringResource(R.string.cmall_unknown)) } } }
                if (session.ledger?.isEmpty() == true) item { MallEmpty(R.string.cmall_ledger_empty) }
                items(session.ledger.orEmpty().size, key = { "ledger_" + it }) { index ->
                    val row = session.ledger.orEmpty()[index]
                    val score = CouiMallContract.text(row, "integralScore").toBigDecimalOrNull()
                    MallCard { item { BasicComponent(title = CouiMallContract.text(row, "name").ifBlank { stringResource(R.string.cmall_ledger_record) },
                        summary = listOf(CouiMallContract.text(row, "myDateStr").ifBlank { CouiMallContract.text(row, "createDateStr") }, score?.toPlainString() ?: stringResource(R.string.cmall_unknown)).filter(String::isNotBlank).joinToString(" · ")) } }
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

@Composable
private fun MallCard(content: io.github.suqi8.coui.kmp.basic.CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun MallEmpty(title: Int) { EmptyState(title = stringResource(title), modifier = Modifier.fillMaxWidth().padding(16.dp)) }

@Composable
private fun MallAction(title: Int, enabled: Boolean, action: () -> Unit) { MallCard { item { BasicComponent(title = stringResource(title), enabled = enabled, onClick = action) } } }

@Composable
private fun mallPrice(price: CouiMallPrice): String = listOf(
    price.cash?.let { stringResource(R.string.cmall_price_cash, it.toPlainString()) } ?: stringResource(R.string.cmall_cash_unknown),
    price.integral?.let { stringResource(R.string.cmall_price_points, it.toPlainString()) } ?: stringResource(R.string.cmall_points_unknown),
).joinToString(" · ")

@Composable
private fun MallImage(url: String, name: String) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (bitmap == null && url.isNotBlank()) {
            bitmap = runCatching { CouiMallImageLoader.load(url) }.getOrNull()
        }
    }
    Box(modifier = Modifier.fillMaxWidth().height(148.dp).background(COUITheme.colorScheme.backgroundWithCard), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap!!.asImageBitmap(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(stringResource(R.string.cmall_image_unavailable), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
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
            Card(Modifier.fillMaxWidth(0.48f).height(244.dp)) {
                Column(Modifier.padding(10.dp).fillMaxWidth()) {
                    MallImage(product.image, product.name)
                    Text(product.name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).clickable(enabled = enabled) { onClick(product) })
                    Text(mallPrice(product.price), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun MallCartRow(row: CouiMallCartLine, selected: Boolean, busy: Boolean, onSelected: (Boolean) -> Unit,
    onQuantity: (Int) -> Unit, onRemove: () -> Unit, onDetail: () -> Unit) {
    var value by remember(row.id, row.quantity) { mutableStateOf(row.quantity.toString()) }
    MallCard {
        item { SwitchPreference(
            checked = selected,
            onCheckedChange = onSelected,
            title = row.product.name,
            summary = listOf(row.description, mallPrice(row.product.price), "×" + row.quantity).filter(String::isNotBlank).joinToString(" · "),
            enabled = !busy
        ) }
        if (row.product.image.isNotBlank()) item { MallImage(row.product.image, row.product.name) }
        item { BasicComponent(title = stringResource(R.string.cmall_detail), summary = listOf(row.description, mallPrice(row.product.price), stringResource(R.string.cmall_quantity_value, row.quantity)).filter(String::isNotBlank).joinToString(" · "), enabled = !busy, onClick = onDetail) }
        item { InputPreference(value = value, onValueChange = { value = it.filter(Char::isDigit).take(6) }, title = stringResource(R.string.cmall_quantity), maxCount = 6, enabled = !busy) }
        item { BasicComponent(title = stringResource(R.string.cmall_change_quantity), summary = row.maximum?.let { stringResource(R.string.cmall_available, it) } ?: stringResource(R.string.cmall_stock_unknown),
            enabled = !busy && value.toIntOrNull()?.let { it > 0 && it != row.quantity && row.maximum?.let { max -> it <= max } == true } == true,
            onClick = { value.toIntOrNull()?.let(onQuantity) }) }
        item { BasicComponent(title = stringResource(R.string.cmall_remove_cart), enabled = !busy, onClick = onRemove) }
    }
}

@Composable
private fun MallAddressEditor(show: Boolean, address: CouiMallAddress?, busy: Boolean, onDismiss: () -> Unit, onSave: (CouiMallAddress) -> Unit) {
    var name by remember(show, address) { mutableStateOf(address?.name.orEmpty()) }
    var phone by remember(show, address) { mutableStateOf(address?.phone.orEmpty()) }
    var province by remember(show, address) { mutableStateOf(address?.province.orEmpty()) }
    var city by remember(show, address) { mutableStateOf(address?.city.orEmpty()) }
    var region by remember(show, address) { mutableStateOf(address?.region.orEmpty()) }
    var detail by remember(show, address) { mutableStateOf(address?.detail.orEmpty()) }
    var default by remember(show, address) { mutableStateOf(address?.default ?: false) }
    val draft = CouiMallAddress(address?.id.orEmpty(), name, phone, province, city, region, detail, default)
    CouiOverlayDialog(show = show, title = stringResource(if (address == null) R.string.cmall_add_address else R.string.cmall_edit_address), onDismissRequest = onDismiss,
        customContent = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { CardListGroup {
            item { InputPreference(value = name, onValueChange = { name = it.take(40) }, title = stringResource(R.string.cmall_receiver), maxCount = 40, enabled = !busy) }
            item { InputPreference(value = phone, onValueChange = { phone = it.take(20) }, title = stringResource(R.string.cmall_phone), maxCount = 20, enabled = !busy) }
            item { InputPreference(value = province, onValueChange = { province = it.take(200) }, title = stringResource(R.string.cmall_province), maxCount = 200, enabled = !busy) }
            item { InputPreference(value = city, onValueChange = { city = it.take(200) }, title = stringResource(R.string.cmall_city), maxCount = 200, enabled = !busy) }
            item { InputPreference(value = region, onValueChange = { region = it.take(200) }, title = stringResource(R.string.cmall_region), maxCount = 200, enabled = !busy) }
            item { InputPreference(value = detail, onValueChange = { detail = it.take(200) }, title = stringResource(R.string.cmall_street), maxCount = 200, enabled = !busy) }
            item { SwitchPreference(checked = default, onCheckedChange = { default = it }, title = stringResource(R.string.cmall_default), enabled = !busy) }
        } } }) {
        DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.cmall_cancel)) { onDismiss() },
            positive = DialogButtonBarAction(stringResource(R.string.cmall_save_address), recommended = true, enabled = !busy && draft.valid()) { onSave(draft) })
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
private val MallLedgerIcon by lazy { ImageVector.Builder("MallLedger", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) { moveTo(5f, 2f); lineTo(20f, 2f); lineTo(20f, 22f); lineTo(5f, 22f); close(); moveTo(7f, 4f); lineTo(7f, 20f); lineTo(18f, 20f); lineTo(18f, 4f); close() }
    path(fill = SolidColor(Color.Black)) { moveTo(9f, 7f); lineTo(16f, 7f); lineTo(16f, 9f); lineTo(9f, 9f); close(); moveTo(9f, 12f); lineTo(16f, 12f); lineTo(16f, 14f); lineTo(9f, 14f); close() }
}.build() }
