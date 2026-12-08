package com.nhom8.cineplex.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.Role
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.TicketsState
import com.nhom8.cineplex.ui.components.CineplexLogo
import com.nhom8.cineplex.ui.theme.CineplexColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal class OpsAction(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf("")
    var notice by mutableStateOf("")

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                error = failure.message
            } catch (_: Exception) {
                error = "Chưa kết nối được. Kiểm tra mạng và thử lại."
            } finally {
                busy = false
            }
        }
    }
}

@Composable internal fun rememberOpsAction(): OpsAction {
    val scope = rememberCoroutineScope()
    return remember(scope) { OpsAction(scope) }
}

@Composable internal fun OpsFeedback(action: OpsAction) {
    if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (action.error.isNotEmpty()) Text(action.error, color = MaterialTheme.colorScheme.error)
    if (action.notice.isNotEmpty()) Text(action.notice, color = MaterialTheme.colorScheme.primary)
}

@Composable internal fun OpsCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

internal fun opsTime(iso: String): String = runCatching {
    val parsed = isoMillis(iso)
    SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.forLanguageTag("vi-VN")).apply {
        timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    }.format(Date(parsed))
}.getOrDefault(iso)

internal fun opsMoney(value: String) = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"))
    .format(value.toLongOrNull() ?: 0L) + " ₫"

private enum class OpsPage {
    ORDERS, SCAN, COMBOS, LOST, SUPPORT, ACCOUNTS, PAYMENTS, DASHBOARD,
}

@Composable
internal fun OperationsHome(
    vm: CineplexViewModel,
    repo: OperationsRepository,
    payments: TicketsState?,
    incomingSupport: String? = null,
    onSupportOpened: () -> Unit = {},
) {
    val isAdmin = vm.session?.role == Role.ADMIN
    var page by rememberSaveable { mutableStateOf<OpsPage?>(null) }
    var incomingThread by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(incomingSupport) {
        if (incomingSupport != null) {
            incomingThread = incomingSupport
            page = OpsPage.SUPPORT
            onSupportOpened()
        }
    }
    BackHandler(page != null) { page = null }
    val label = mapOf(
        OpsPage.ORDERS to "Tra cứu đơn và vé",
        OpsPage.SCAN to "Quét QR check-in",
        OpsPage.COMBOS to if (isAdmin) "Quản lý combo" else "Tình trạng combo",
        OpsPage.LOST to "Báo đồ thất lạc",
        OpsPage.SUPPORT to "Hộp hỗ trợ",
        OpsPage.ACCOUNTS to "Tài khoản Staff",
        OpsPage.PAYMENTS to "Vấn đề thanh toán / hoàn tiền",
        OpsPage.DASHBOARD to "Thống kê",
    )
    if (page == OpsPage.SUPPORT) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ page = null }) { Text("‹ Trở về") }
                Text(label.getValue(OpsPage.SUPPORT), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(48.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                SupportPanel(
                    repo = repo,
                    role = if (isAdmin) Role.ADMIN else Role.STAFF,
                    initialThread = incomingThread,
                    onInitialRead = { incomingThread = null },
                )
            }
        }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (page == null) {
            CineplexLogo()
            Text(if (isAdmin) "Quản trị rạp" else "Vận hành rạp", style = MaterialTheme.typography.headlineMedium)
            Text(vm.session?.name.orEmpty(), color = CineplexColors.Primary)
            val pages = if (isAdmin) listOf(OpsPage.DASHBOARD, OpsPage.ORDERS, OpsPage.PAYMENTS, OpsPage.SUPPORT, OpsPage.ACCOUNTS, OpsPage.COMBOS)
                else listOf(OpsPage.SCAN, OpsPage.ORDERS, OpsPage.SUPPORT, OpsPage.COMBOS, OpsPage.LOST)
            for (option in pages) {
                OutlinedButton({ page = option }, modifier = Modifier.fillMaxWidth()) { Text(label.getValue(option)) }
            }
            TextButton(vm::account) { Text("Tài khoản của tôi") }
            TextButton(vm::logout) { Text("Đăng xuất") }
        } else {
            val currentPage = checkNotNull(page)
            TextButton({ page = null }) { Text("Trở về") }
            Text(label.getValue(currentPage), style = MaterialTheme.typography.headlineSmall)
            key(currentPage) {
                when (currentPage) {
                    OpsPage.ORDERS -> OrderLookup(repo, isAdmin)
                    OpsPage.SCAN -> ScanPanel(repo)
                    OpsPage.COMBOS -> ComboOperations(repo, isAdmin)
                    OpsPage.LOST -> LostItemPanel(repo)
                    OpsPage.SUPPORT -> SupportPanel(repo, if (isAdmin) Role.ADMIN else Role.STAFF, initialThread = incomingThread, onInitialRead = { incomingThread = null })
                    OpsPage.ACCOUNTS -> StaffAccountsPanel(repo)
                    OpsPage.PAYMENTS -> if (payments != null) PaymentIssuesPanel(payments) else Text("Chưa có kết nối quản trị.")
                    OpsPage.DASHBOARD -> DashboardPanel(repo)
                }
            }
        }
    }
}

@Composable
private fun ScanPanel(repo: OperationsRepository) {
    val action = rememberOpsAction()
    var camera by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<OpsScan?>(null) }
    if (!camera) Button({
        result = null
        action.error = ""
        camera = true
    }, enabled = !action.busy) { Text("Mở camera quét QR") }
    if (camera) {
        StaffQrCamera { payload ->
            camera = false
            action.run { result = repo.scan(payload) }
        }
        TextButton({ camera = false }) { Text("Tắt camera") }
    }
    OpsFeedback(action)
    result?.let { scan ->
        OpsCard {
            Text("Check-in thành công", style = MaterialTheme.typography.titleLarge, color = CineplexColors.Primary)
            Text(scan.movie)
            Text("Mã vé " + scan.bookingCode)
            Text("Ghế " + scan.seats.joinToString())
            Text(scan.checkedInBy + " · " + opsTime(scan.checkedInAt))
            if (scan.combos.isEmpty()) Text("Đơn không có combo.") else {
                Text("Combo cần giao", fontWeight = FontWeight.Bold)
                scan.combos.forEach { Text(it.name + " × " + it.quantity) }
            }
        }
    }
}

@Composable
private fun OrderLookup(repo: OperationsRepository, isAdmin: Boolean) {
    val action = rememberOpsAction()
    var query by rememberSaveable { mutableStateOf("") }
    var orders by remember { mutableStateOf<List<OpsOrder>?>(null) }
    var selected by remember { mutableStateOf<OpsOrder?>(null) }
    var confirmEmail by remember { mutableStateOf(false) }
    OutlinedTextField(query, { query = it.take(254) }, label = { Text("Mã đặt vé, mã đơn hoặc email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Button({
        selected = null
        orders = null
        action.run { orders = repo.orders(query.trim()) }
    }, enabled = query.isNotBlank() && !action.busy) { Text("Tìm đơn") }
    OpsFeedback(action)
    val current = selected
    if (current == null) {
        orders?.let { rows ->
            if (rows.isEmpty()) Text("Không tìm thấy đơn phù hợp.")
            rows.forEach { order ->
                OpsCard {
                    Text(order.movie, fontWeight = FontWeight.Bold)
                    Text(order.bookingCode + " · " + order.emailMasked.orEmpty())
                    Text(opsTime(order.startAt) + " · " + opsStatus(order.status))
                    TextButton({ selected = order }) { Text("Xem chi tiết") }
                }
            }
        }
        return
    }
    TextButton({ selected = null }) { Text("Về kết quả tìm kiếm") }
    OrderFacts(current, isAdmin)
    if (current.status in listOf("PENDING_PAYMENT", "EXPIRED") && current.payments.any { it.kind == "INTENT" })
        OutlinedButton({
            action.run {
                val updated = repo.check(current.id)
                selected = updated
                orders = orders?.map { if (it.id == updated.id) updated else it }
                action.notice = "Đã đọc trạng thái thanh toán mới nhất."
            }
        }, enabled = !action.busy) { Text("Kiểm tra lại thanh toán") }
    if (current.status == "PAID" && current.ticket?.status in listOf("VALID", "USED")) {
        OutlinedButton({ confirmEmail = true }, enabled = !action.busy) { Text("Gửi lại email vé") }
    }
    if (confirmEmail) OpsConfirm("Gửi lại email vé?", "Vé sẽ được gửi tới email đã xác minh của chủ đơn.", { confirmEmail = false }) {
        confirmEmail = false
        action.run {
            repo.resend(current.id)
            val refreshed = repo.orders(current.id).firstOrNull { it.id == current.id }
            if (refreshed != null) {
                selected = refreshed
                orders = orders?.map { if (it.id == refreshed.id) refreshed else it }
            }
            action.notice = "Đã gửi lại email vé."
        }
    }
}

@Composable
internal fun OrderFacts(order: OpsOrder, isAdmin: Boolean) {
    OpsCard {
        Text(order.movie, style = MaterialTheme.typography.titleMedium)
        Text(order.auditorium + " · " + opsTime(order.startAt))
        Text("Đơn " + order.bookingCode + " · " + opsStatus(order.status))
        order.emailMasked?.let { Text("Email " + it) }
        Text("Ghế " + order.seats.joinToString { it.code } + " · " + opsMoney(order.totalAmount))
        order.ticket?.let { ticket ->
            Text("Vé " + opsStatus(ticket.status) + " · " + ticket.emailSentCount + " email đã gửi")
            ticket.checkedInBy?.let { Text("Check-in bởi " + it + " · " + (ticket.checkedInAt?.let(::opsTime) ?: "")) }
        }
        order.combos.forEach { Text(it.name + " × " + it.quantity) }
    }
    if (order.timeline.isNotEmpty()) OpsCard {
        Text("Dòng thời gian", fontWeight = FontWeight.Bold)
        order.timeline.forEach { Text(opsStatus(it.kind) + " · " + opsStatus(it.status) + " · " + opsTime(it.at)) }
    }
    val rows = if (isAdmin) order.payments else order.payments.filter { it.kind == "REFUND" }
    rows.forEach { payment ->
        OpsCard {
            Text(opsStatus(payment.kind) + " · " + opsStatus(payment.operationState), fontWeight = FontWeight.Bold)
            Text(opsMoney(payment.expectedAmount))
            payment.receivedAmount?.let { Text("Thực nhận " + opsMoney(it)) }
            payment.issueReason?.let { Text(opsStatus(it)) }
            payment.attempts?.let { Text("Số lần chi đã ghi nhận " + it) }
            payment.refundAttempts.forEach { attempt ->
                Text("Lần " + attempt.attempt + " · " + opsTime(attempt.sentAt) + " · " + opsStatus(attempt.status))
            }
            payment.refundPhase?.let { Text(opsStatus(it)) }
            if (isAdmin) {
                payment.providerTransactionId?.let { Text("Tham chiếu giao dịch " + it) }
                payment.providerObjectId?.let { Text("Tham chiếu đối tác " + it) }
                payment.resolutionNote?.let { Text("Ghi chú " + it) }
            }
        }
    }
}

internal fun opsStatus(value: String): String = when (value) {
    "ORDER" -> "Đặt vé"
    "INTENT", "RECEIPT" -> "Thanh toán"
    "TICKET" -> "Phát vé"
    "EMAIL" -> "Email vé"
    "REFUND" -> "Hoàn tiền"
    "PENDING_PAYMENT" -> "Chờ thanh toán"
    "PAID" -> "Đã thanh toán"
    "EXPIRED" -> "Đã hết hạn"
    "CANCELED", "CANCELLED" -> "Đã hủy"
    "VALID" -> "Còn hiệu lực"
    "USED" -> "Đã check-in"
    "REFUND_PENDING" -> "Đang hoàn"
    "REFUNDED" -> "Đã hoàn"
    "REQUESTED", "NEW" -> "Mới"
    "ASSIGNED" -> "Đã nhận"
    "WAITING_CUSTOMER" -> "Chờ khách trả lời"
    "ESCALATED" -> "Đã chuyển Admin"
    "RESOLVED" -> "Đã giải quyết"
    "CLOSED" -> "Đã đóng"
    "SUCCEEDED" -> "Thành công"
    "NEEDS_REVIEW", "NEEDS_ADMIN" -> "Cần kiểm tra"
    "WRONG_AMOUNT" -> "Chuyển sai số tiền"
    "WRONG_REFERENCE" -> "Sai mã tham chiếu"
    "LATE_PAYMENT" -> "Thanh toán trễ"
    "WAITING_FUNDS" -> "Đang chờ nạp quỹ"
    "UNKNOWN" -> "Chưa xác minh"
    "PROCESSING", "AWAITING_RESULT" -> "Đang xử lý"
    "FAILED" -> "Thất bại"
    "SENT" -> "Đã gửi"
    else -> value
}

@Composable internal fun OpsConfirm(title: String, body: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) }, text = { Text(body) },
        confirmButton = { TextButton(confirm) { Text("Xác nhận") } },
        dismissButton = { TextButton(dismiss) { Text("Hủy") } },
    )
}

@Composable
private fun ComboOperations(repo: OperationsRepository, isAdmin: Boolean) {
    val context = LocalContext.current
    val action = rememberOpsAction()
    var items by remember { mutableStateOf<List<ServerCombo>?>(null) }
    var change by remember { mutableStateOf<ServerCombo?>(null) }
    var priceItem by remember { mutableStateOf<ServerCombo?>(null) }
    var price by remember { mutableStateOf("") }
    var imageTarget by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val id = imageTarget
        imageTarget = null
        if (uri != null && id != null) action.run {
            val data = withContext(Dispatchers.IO) {
                val mime = context.contentResolver.getType(uri)
                if (mime !in listOf("image/jpeg", "image/png", "image/webp")) return@withContext null
                val limit = 5 * 1024 * 1024
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= limit) {
                        val size = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                        if (size <= 0) break
                        output.write(buffer, 0, size)
                    }
                    output.toByteArray()
                }
                if (bytes == null || bytes.isEmpty() || bytes.size > 5 * 1024 * 1024) null else mime!! to bytes
            }
            if (data == null) action.error = "Hãy chọn ảnh JPEG, PNG hoặc WebP tối đa 5 MB."
            else {
                repo.comboImage(id, data.second, data.first)
                items = repo.combos()
                action.notice = "Đã đổi ảnh combo."
            }
        }
    }
    LaunchedEffect(repo) { action.run { items = repo.combos() } }
    TextButton({ action.run { items = repo.combos() } }, enabled = !action.busy) { Text("Tải lại combo") }
    OpsFeedback(action)
    if (items?.isEmpty() == true) Text("Chưa có combo.")
    items.orEmpty().forEach { item ->
        OpsCard {
            item.imageUrl?.let { AsyncImage(it, item.name, Modifier.fillMaxWidth().heightIn(max = 120.dp)) }
            Text(item.name, fontWeight = FontWeight.Bold)
            Text(opsMoney(item.price) + " · " + if (item.status == "AVAILABLE") "Đang bán" else "Đã hết")
            OutlinedButton({ change = item }, enabled = !action.busy) {
                Text(if (item.status == "AVAILABLE") "Báo đã hết" else "Mở bán lại")
            }
            if (isAdmin) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ priceItem = item; price = item.price }, enabled = !action.busy) { Text("Sửa giá") }
                TextButton({ imageTarget = item.id; picker.launch("image/*") }, enabled = !action.busy) { Text("Đổi ảnh") }
            }
        }
    }
    change?.let { item ->
        val available = item.status == "AVAILABLE"
        OpsConfirm(if (available) "Báo combo đã hết?" else "Mở bán lại combo?", item.name, { change = null }) {
            change = null
            action.run {
                repo.comboStatus(item.id, if (available) "UNAVAILABLE" else "AVAILABLE")
                items = repo.combos()
                action.notice = "Đã cập nhật tình trạng combo."
            }
        }
    }
    priceItem?.let { item ->
        AlertDialog(onDismissRequest = { priceItem = null }, title = { Text("Sửa giá " + item.name) }, text = {
            Column {
                Text("Đơn đã có giao dịch giữ nguyên giá đã chốt.")
                OutlinedTextField(price, { price = it.filter(Char::isDigit).take(14) }, label = { Text("Giá (VND)") }, singleLine = true)
            }
        }, dismissButton = { TextButton({ priceItem = null }) { Text("Hủy") } },
            confirmButton = {
                TextButton({
                    priceItem = null
                    action.run {
                        repo.comboPrice(item.id, price)
                        items = repo.combos()
                        action.notice = "Đã lưu giá mới."
                    }
                }, enabled = price.isNotEmpty()) { Text("Lưu giá") }
            },
        )
    }
}

@Composable
private fun StaffAccountsPanel(repo: OperationsRepository) {
    val action = rememberOpsAction()
    var items by remember { mutableStateOf<List<OpsStaff>?>(null) }
    var create by remember { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var selection by remember { mutableStateOf<OpsStaff?>(null) }
    LaunchedEffect(repo) { action.run { items = repo.staff() } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ create = true }, enabled = !action.busy) { Text("Tạo Staff") }
        TextButton({ action.run { items = repo.staff() } }, enabled = !action.busy) { Text("Tải lại") }
    }
    OpsFeedback(action)
    if (items?.isEmpty() == true) Text("Chưa có tài khoản Staff.")
    items.orEmpty().forEach { staff ->
        OpsCard {
            Text(staff.fullName, fontWeight = FontWeight.Bold)
            Text(staff.email)
            Text(if (!staff.isActive) "Đã khóa" else if (staff.invited) "Chờ đặt mật khẩu" else "Đang hoạt động")
            OutlinedButton({ selection = staff }, enabled = !action.busy) { Text(if (staff.isActive) "Khóa tài khoản" else "Mở khóa") }
            if (staff.isActive && staff.invited) TextButton({
                action.run {
                    if (repo.invite(staff.id).sent) action.notice = "Đã gửi lại thư mời."
                    else action.error = "Chưa gửi được thư mời. Hãy thử lại."
                }
            }, enabled = !action.busy) { Text("Gửi lại thư mời") }
        }
    }
    if (create) AlertDialog(
        onDismissRequest = { create = false },
        title = { Text("Tạo tài khoản Staff") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Họ tên") }, singleLine = true)
                OutlinedTextField(email, { email = it.take(254) }, label = { Text("Email") }, singleLine = true)
            }
        },
        dismissButton = { TextButton({ create = false }) { Text("Hủy") } },
        confirmButton = {
            TextButton({
                action.run {
                    val invite = repo.createStaff(email.trim(), name.trim())
                    create = false
                    items = repo.staff()
                    email = ""
                    name = ""
                    if (invite.sent) action.notice = "Đã tạo Staff và gửi thư đặt mật khẩu."
                    else action.notice = "Đã tạo Staff. Hãy gửi lại thư mời khi dịch vụ email sẵn sàng."
                }
                create = false
            }, enabled = email.contains('@') && name.isNotBlank() && !action.busy) { Text("Tạo và gửi thư") }
        },
    )
    selection?.let { staff ->
        OpsConfirm(if (staff.isActive) "Khóa tài khoản Staff?" else "Mở khóa tài khoản Staff?", staff.fullName, { selection = null }) {
            selection = null
            action.run {
                repo.staffStatus(staff.id, !staff.isActive)
                items = repo.staff()
                action.notice = "Đã cập nhật quyền đăng nhập."
            }
        }
    }
}

@Composable
private fun LostItemPanel(repo: OperationsRepository) {
    val action = rememberOpsAction()
    var shows by remember { mutableStateOf<List<OpsShowtime>?>(null) }
    var show by remember { mutableStateOf<OpsShowtime?>(null) }
    var seats by remember { mutableStateOf<List<String>>(emptyList()) }
    var seat by rememberSaveable { mutableStateOf<String?>(null) }
    var description by rememberSaveable { mutableStateOf("") }
    var confirmation by remember { mutableStateOf(false) }
    val requestId = rememberSaveable(show?.id, seat, description) { UUID.randomUUID().toString() }
    LaunchedEffect(repo) { action.run { shows = repo.lostShows() } }
    OpsFeedback(action)
    if (shows?.isEmpty() == true) Text("Chưa có suất đã kết thúc với ghế có khách đặt.")
    val showtime = show
    if (showtime == null) {
        TextButton({ action.run { shows = repo.lostShows() } }, enabled = !action.busy) { Text("Tải lại suất chiếu") }
        shows.orEmpty().forEach { item ->
            OutlinedButton({
                seat = null
                action.run { seats = repo.lostSeats(item.id); show = item }
            }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) {
                Text(item.movie + " · " + opsTime(item.startAt) + " · " + item.auditorium)
            }
        }
        return
    }
    TextButton({ show = null }, enabled = !action.busy) { Text("Chọn suất khác") }
    Text(showtime.movie + " · " + opsTime(showtime.startAt))
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }, enabled = seats.isNotEmpty() && !action.busy) { Text(seat ?: "Chọn ghế") }
        DropdownMenu(expanded, { expanded = false }) {
            seats.forEach { code -> DropdownMenuItem(text = { Text(code) }, onClick = { seat = code; expanded = false }) }
        }
    }
    if (seats.isEmpty()) Text("Suất này không còn ghế phù hợp.")
    OutlinedTextField(description, { description = it.take(2000) }, label = { Text("Mô tả món đồ") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
    Button({ confirmation = true }, enabled = seat != null && description.isNotBlank() && !action.busy) { Text("Báo nhặt được đồ") }
    if (confirmation) OpsConfirm("Gửi thông báo đồ thất lạc?", "Hệ thống sẽ liên hệ chủ đơn của ghế " + seat + ".", { confirmation = false }) {
        confirmation = false
        val code = seat ?: return@OpsConfirm
        action.run {
            repo.found(showtime.id, code, description.trim(), requestId)
            description = ""
            seat = null
            action.notice = "Đã ghi nhận và đưa thông báo vào hàng đợi."
        }
    }
}

@Composable
private fun DashboardPanel(repo: OperationsRepository) {
    val action = rememberOpsAction()
    var days by rememberSaveable { mutableIntStateOf(1) }
    var summary by remember { mutableStateOf<OpsDashboard?>(null) }
    fun load(value: Int) {
        action.run { summary = null; days = value; summary = repo.dashboard(value) }
    }
    LaunchedEffect(repo) { load(days) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in listOf(1 to "Hôm nay", 7 to "7 ngày", 30 to "30 ngày"))
            FilterChip(selected = days == value, onClick = { load(value) }, label = { Text(label) }, enabled = !action.busy)
    }
    TextButton({ load(days) }, enabled = !action.busy) { Text("Tải lại thống kê") }
    OpsFeedback(action)
    summary?.let { d ->
        val percent = NumberFormat.getPercentInstance(Locale.forLanguageTag("vi-VN")).apply { maximumFractionDigits = 1 }
        OpsCard {
            Text("Doanh thu thực", style = MaterialTheme.typography.titleMedium)
            Text(opsMoney(d.revenue), style = MaterialTheme.typography.headlineMedium, color = CineplexColors.Primary)
            Text("Đã thu " + opsMoney(d.received) + " · Đã hoàn " + opsMoney(d.refunded))
            Text(opsTime(d.from) + " đến " + opsTime(d.to))
        }
        OpsCard {
            Text("Bán " + d.soldSeats + " vé · Lấp đầy " + percent.format(d.occupancyRate))
            Text("Hoàn vé " + percent.format(d.refundRate) + " · Không đến " + percent.format(d.noShowRate))
            Text("Đơn có combo " + percent.format(d.comboRate))
            Text("Lượt dùng voucher " + d.vouchers)
        }
        OpsCard {
            Text("Yêu cầu hỗ trợ", fontWeight = FontWeight.Bold)
            if (d.supportByType.isEmpty()) Text("Chưa có yêu cầu trong kỳ.")
            d.supportByType.forEach { (type, count) -> Text(supportLabel(type) + " · " + count) }
        }
    }
}
