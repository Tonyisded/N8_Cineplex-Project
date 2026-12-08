package com.nhom8.cineplex.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.nhom8.cineplex.R
import com.nhom8.cineplex.data.ServerCombo
import com.nhom8.cineplex.ui.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale

private val commerceAccent = Color(0xFF8C2945)
private val commerceMuted = Color(0xFF5D6470)
private fun vnd(value: Long) = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(value) + "đ"

// Presentation only: prices and sale availability always come from the server.
private fun comboPicture(item: ServerCombo) = when {
    item.name.startsWith("Bắp", ignoreCase = true) -> R.drawable.combo_popcorn
    item.name.startsWith("Nước", ignoreCase = true) -> R.drawable.combo_drink
    else -> R.drawable.combo_two
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveCommerceScreen(vm: CineplexViewModel, seats: SeatSelectionViewModel, state: LiveCommerceState, onSupport: ((SupportEntry) -> Unit)? = null) {
    LaunchedEffect(seats.order?.id) { state.bind(seats.order) }
    LaunchedEffect(seats.order?.status) { state.wallet() }
    state.transactions?.takeIf { it.paymentOrderId != null }?.let { PaymentScreen(vm, it, if (seats.held) seats.secondsLeft else null, onSupport); return }
    val active = seats.held && seats.secondsLeft > 0 && seats.online
    val choosing = state.step == LiveCommerceStep.COMBOS
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle, choosing, active) {
        if (choosing && active) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(15_000)
                state.refreshCombos()
            }
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(!choosing) { state.backToCombos() }
    Scaffold(
        containerColor = Color(0xFFF6F7F9),
        topBar = {
            TopAppBar(
                title = { Text(if (choosing) "Bắp nước & Combo" else "Thanh toán", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                navigationIcon = {
                    TextButton({ if (choosing) vm.back() else state.backToCombos() }, enabled = !state.busy && !state.unknown, modifier = Modifier.semantics { contentDescription = if (choosing) "Quay lại chọn ghế" else "Quay lại bắp nước" }) { Text("‹", fontSize = 30.sp) }
                },
                actions = {
                    Surface(color = Color(0xFFF5E8EC), shape = RoundedCornerShape(24.dp), modifier = Modifier.padding(end = 12.dp)) {
                        Text("Giữ ghế %02d:%02d".format(seats.secondsLeft / 60, seats.secondsLeft % 60), Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = commerceAccent, fontSize = 12.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        bottomBar = {
            Surface(color = Color.White, shadowElevation = 12.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(if (choosing) "Tạm tính" else "Còn thanh toán", color = commerceMuted)
                            if (choosing) Text("Vé + bắp nước · chưa giảm giá", fontSize = 11.sp, color = commerceMuted)
                        }
                        Text(
                            if (choosing) vnd(state.estimatedSubtotal) else state.quote?.bankAmount?.toLong()?.let(::vnd) ?: "—",
                            Modifier.testTag("commerce-total"), fontSize = 25.sp, fontWeight = FontWeight.Bold, color = commerceAccent
                        )
                    }
                    Button(
                        onClick = {
                            when {
                                choosing -> state.continueToCheckout()
                                state.quote == null -> state.price()
                                state.confirmed && state.transactions != null -> state.transactions.openPayment(checkNotNull(seats.order).id, checkNotNull(seats.order).expiresAt, state.quote?.bankAmount)
                                else -> state.confirm(seats)
                            }
                        },
                        enabled = active && !state.busy && (choosing || !state.confirmed || state.transactions != null) && (!state.unknown || !choosing),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("commerce-next"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = commerceAccent)
                    ) {
                        if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                        else Text(when { choosing -> "Tiếp tục"; state.unknown -> "Kiểm tra lại đơn"; state.quote == null -> "Thử lại"; else -> "Thanh toán" }, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                }
            }
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(if (choosing) "BƯỚC 2 / 3 · BẮP NƯỚC" else "BƯỚC 3 / 3 · CHECKOUT", color = commerceAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (!active) Text("Phiên giữ ghế đã hết hạn hoặc đang mất kết nối. Vui lòng kiểm tra lại.", color = MaterialTheme.colorScheme.error)
            if (state.message.isNotBlank()) Text(state.message, color = MaterialTheme.colorScheme.error)
            if (choosing) {
                Text("Thêm chút ngon, trọn buổi phim", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text("Chọn nhiều món bạn thích. Tăng giảm số lượng riêng, không giới hạn theo số ghế.", color = commerceMuted, fontSize = 14.sp)
                if (state.items.isEmpty()) {
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else TextButton(state::load) { Text("Tải lại danh sách bắp nước") }
                }
                state.items.sortedWith(compareBy<ServerCombo> { if (it.name.startsWith("Combo", true)) 0 else 1 }.thenBy { it.name }).forEach { item ->
                    ComboProductCard(
                        item = item,
                        count = state.cart[item.id] ?: 0,
                        enabled = active && !state.busy && !state.unknown,
                        decrease = { state.adjust(item.id,-1) },
                        increase = { state.adjust(item.id,1) }
                    )
                }
                Text("Ảnh minh hoạ · Giá mỗi phần đã gồm lựa chọn vị/cỡ.", color = commerceMuted, fontSize = 12.sp)
                TextButton({ state.select(null) }, enabled = state.selected != null && !state.busy && !state.unknown) { Text("Bỏ bắp nước đã chọn") }
            } else {
                Text("Kiểm tra trước khi xác nhận", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                CheckoutCard {
                    Text("Đơn vé của bạn", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Ghế ${seats.order?.seats?.joinToString { it.seatCode }.orEmpty()}", color = commerceMuted)
                    CommerceAmount("Tiền vé", vnd(state.seatSubtotal))
                    val quotedItems=state.quote?.comboItems.orEmpty()
                    if(quotedItems.isNotEmpty()) quotedItems.forEach {item->CommerceAmount("${item.name} × ${item.quantity}",vnd(item.totalPrice.toLong()))}
                    else if(state.cart.isNotEmpty()) {
                        state.items.filter{state.cart.containsKey(it.id)}.forEach {item->Text("${item.name} × ${state.cart[item.id]}",color=commerceMuted)}
                        CommerceAmount("Bắp nước",state.quote?.subtotal?.toLong()?.minus(state.seatSubtotal)?.let(::vnd)?:"—")
                    }
                    TextButton({ state.backToCombos() }, enabled = !state.busy && !state.unknown) { Text("Đổi bắp nước") }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    VoucherPicker(state.vouchers, state.promo, state.quote?.subtotal?.toLong() ?: state.estimatedSubtotal,
                        active && !state.busy && !state.unknown && !state.confirmed) { code ->
                        state.promotion(code); state.price()
                    }
                    if (onSupport != null) seats.order?.id?.let { orderId ->
                        Surface(
                            color = Color(0xFFFFF7FA),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, Color(0xFFEBD4DC)),
                            modifier = Modifier.fillMaxWidth().testTag("voucher-support-card"),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Không dùng được voucher?", fontWeight = FontWeight.SemiBold, color = commerceAccent, fontSize = 14.sp)
                                    Text("Thắc mắc điều kiện ưu đãi? Chat trực tiếp nhân viên.", color = commerceMuted, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { onSupport(SupportEntry(orderId = orderId, type = "VOUCHER")) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) { Text("Hỏi nhân viên", fontSize = 12.sp) }
                            }
                        }
                    }
                }
                CheckoutCard {
                    Text("Chi tiết thanh toán", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    if (state.busy && state.quote == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.quote?.let { q ->
                        CommerceAmount("Tạm tính", vnd(q.subtotal.toLong()))
                        CommerceAmount("Ưu đãi${if (q.promotionCode.isBlank()) "" else " · ${q.promotionCode}"}", vnd(-q.discount.toLong()))
                        CommerceAmount("Tổng sau giảm", vnd(q.totalAmount.toLong()))
                        HorizontalDivider(color = Color(0xFFE9E4E6))
                        CommerceAmount("Còn thanh toán", vnd(q.bankAmount.toLong()), emphasized = true)
                    } ?: Text("Đang chờ giá được kiểm tra. Chưa thể thanh toán.", color = commerceMuted)
                }
                Text("Thanh toán để mở QR đúng số tiền. Vé chỉ được phát sau khi máy chủ xác nhận thanh toán thành công.", color = commerceMuted, fontSize = 12.sp)
                if (state.unknown) TextButton({ seats.refresh(); state.wallet() }) { Text("Đọc lại trạng thái đơn") }
            }
            TextButton({ seats.cancelHold { state.wallet(); vm.back() } }, enabled = active && !state.busy) { Text("Hủy giữ ghế", color = commerceMuted) }
        }
    }

}

@Composable
private fun ComboProductCard(item: ServerCombo, count: Int, enabled: Boolean, decrease: () -> Unit, increase: () -> Unit) {
    val available = item.status == "AVAILABLE"
    val picture = painterResource(comboPicture(item))
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("combo-card-${item.id}"),
        color = if (available) Color.White else Color(0xFFF0EFF0), shape = RoundedCornerShape(20.dp),
        border = BorderStroke(if (count > 0) 1.5.dp else 1.dp, if (count > 0) commerceAccent else Color(0xFFE9E4E6))
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = item.imageUrl, placeholder = picture, error = picture, fallback = picture,
                contentDescription = "Ảnh minh hoạ ${item.name}", contentScale = ContentScale.Crop,
                colorFilter = if (available) null else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }),
                modifier = Modifier.size(104.dp).clip(RoundedCornerShape(14.dp)).testTag("combo-image-${item.id}")
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(item.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(vnd(item.price.toLong()), fontWeight = FontWeight.Bold, color = commerceAccent, fontSize = 19.sp)
                if (!available) Text("Đã hết", color = commerceMuted, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedIconButton(
                        onClick = decrease, enabled = enabled && count > 0,
                        modifier = Modifier.size(48.dp).testTag("combo-minus-${item.id}").semantics { contentDescription = "Giảm số lượng ${item.name}" }, shape = CircleShape
                    ) { Text("−", fontSize = 24.sp) }
                    Text(count.toString(), Modifier.widthIn(min = 32.dp).testTag("combo-count-${item.id}"), fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    FilledTonalIconButton(
                        onClick = increase, enabled = enabled && available && count < Int.MAX_VALUE,
                        modifier = Modifier.size(48.dp).testTag("combo-plus-${item.id}").semantics { contentDescription = "Tăng số lượng ${item.name}" }, shape = CircleShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFFF5E8EC), contentColor = commerceAccent)
                    ) { Text("+", fontSize = 24.sp) }
                }
            }
        }
    }
}

@Composable
private fun CheckoutCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = Color.White, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun CommerceAmount(label: String, value: String, emphasized: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = if (emphasized) commerceAccent else commerceMuted, fontSize = if (emphasized) 16.sp else 14.sp)
        Text(value, fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium, color = if (emphasized) commerceAccent else Color(0xFF20222A), fontSize = if (emphasized) 20.sp else 15.sp)
    }
}
