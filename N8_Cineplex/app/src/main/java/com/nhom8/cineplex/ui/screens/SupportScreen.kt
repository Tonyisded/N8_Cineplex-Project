package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.Role
import java.util.UUID

internal data class SupportEntry(val orderId: String? = null, val threadId: String? = null)

internal fun supportLabel(type: String): String = when (type) {
    "REFUND" -> "Hoàn tiền chưa về hoặc bị lỗi"
    "PAYMENT_NO_TICKET" -> "Đã chuyển tiền nhưng chưa có vé"
    "TICKET_EMAIL" -> "Chưa nhận email vé"
    "VOUCHER" -> "Không dùng được voucher"
    "ACCESSIBILITY" -> "Cần hỗ trợ đặc biệt"
    "LOST_ITEM" -> "Báo mất đồ"
    "SERVICE_FEEDBACK" -> "Góp ý dịch vụ"
    else -> type
}

private fun selfHelp(type: String): String = when (type) {
    "REFUND" -> "Xem trạng thái và thời điểm hoàn trong Vé của tôi. Đối chiếu với tài khoản đã dùng để thanh toán."
    "PAYMENT_NO_TICKET" -> "Kiểm tra lại thanh toán trước. Nếu đã chuyển khoản, giữ mã giao dịch và thời điểm chuyển để đối soát."
    "TICKET_EMAIL" -> "Kiểm tra hộp thư rác và mở Vé của tôi để lấy QR trực tiếp."
    "VOUCHER" -> "Đối chiếu điều kiện ưu đãi. FIRST50 dành cho tài khoản chưa từng mua vé. Mỗi đơn dùng một voucher."
    "ACCESSIBILITY" -> "Cho rạp biết bạn cần hỗ trợ xe lăn, người cao tuổi hay trẻ nhỏ, cùng giờ dự kiến đến."
    "LOST_ITEM" -> "Kiểm tra suất chiếu và ghế trên vé. Mô tả đặc điểm món đồ để rạp đối chiếu."
    "SERVICE_FEEDBACK" -> "Mô tả sự việc để quản trị viên kiểm tra. Tránh gửi thông tin ngân hàng hoặc mật khẩu."
    else -> ""
}

@Composable
internal fun CustomerSupportDialog(
    repo: OperationsRepository,
    orders: List<CustomerOrder>,
    entry: SupportEntry,
    dismiss: () -> Unit,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.92f),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Hỗ trợ", style = MaterialTheme.typography.headlineSmall)
                    TextButton(dismiss) { Text("Đóng") }
                }
                SupportPanel(repo, Role.CUSTOMER, orders, entry.orderId, entry.threadId)
            }
        }
    }
}

@Composable
internal fun SupportPanel(
    repo: OperationsRepository,
    role: Role,
    orders: List<CustomerOrder> = emptyList(),
    initialOrder: String? = null,
    initialThread: String? = null,
    onInitialRead: () -> Unit = {},
) {
    val action = rememberOpsAction()
    var inbox by remember { mutableStateOf<List<OpsSupportSummary>?>(null) }
    var thread by remember { mutableStateOf<OpsSupportThread?>(null) }
    var create by remember { mutableStateOf<OpsEligibility?>(null) }
    var choosingOrder by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<Pair<String, String>?>(null) }
    var reply by rememberSaveable { mutableStateOf("") }
    val replyId = rememberSaveable(thread?.id, reply) { UUID.randomUUID().toString() }

    LaunchedEffect(repo) {
        action.run {
            when {
                initialThread != null -> { onInitialRead(); thread = repo.thread(initialThread) }
                initialOrder != null -> create = repo.types(initialOrder)
                else -> inbox = repo.support()
            }
        }
    }
    LaunchedEffect(initialThread) {
        if (initialThread != null && inbox != null && !action.busy) {
            onInitialRead()
            action.run { thread = repo.thread(initialThread) }
        }
    }
    OpsFeedback(action)
    val current = thread
    val eligibility = create
    if (current != null) {
        TextButton({
            action.run { thread = null; inbox = repo.support(); reply = "" }
        }, enabled = !action.busy) { Text("Về hộp hỗ trợ") }
        Text(supportLabel(current.type), style = MaterialTheme.typography.titleLarge)
        Text(opsStatus(current.status))
        current.seatCode?.let { Text("Ghế " + it) }
        current.paymentId?.let { Text("Giao dịch liên kết " + it) }
        OrderFacts(current.order, role == Role.ADMIN)
        Text("Tin nhắn", style = MaterialTheme.typography.titleMedium)
        current.messages.forEach { message ->
            OpsCard {
                val sender = when (message.authorRole) {
                    "CUSTOMER" -> "Khách hàng"
                    "STAFF" -> "Nhân viên"
                    "ADMIN" -> "Quản trị viên"
                    else -> "N8 Cineplex"
                }
                Text(sender + " · " + opsTime(message.createdAt), fontWeight = FontWeight.SemiBold)
                Text(message.body)
            }
        }
        TextButton({ action.run { thread = repo.thread(current.id) } }, enabled = !action.busy) { Text("Cập nhật trao đổi") }
        val open = current.status !in listOf("RESOLVED", "CLOSED")
        val money = current.type in listOf("REFUND", "PAYMENT_NO_TICKET")
        if (open && role != Role.CUSTOMER && current.unassigned)
            OutlinedButton({ action.run { repo.supportAction(current.id, "CLAIM"); thread = repo.thread(current.id) } },
                enabled = !action.busy) { Text("Nhận yêu cầu") }
        if (open && (role == Role.CUSTOMER || current.assignedToMe)) {
            OutlinedTextField(reply, { reply = it.take(2000) }, label = { Text("Nội dung trả lời") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            Button({
                action.run {
                    thread = repo.reply(current.id, reply.trim(), replyId)
                    reply = ""
                    action.notice = "Đã gửi phản hồi."
                }
            }, enabled = reply.isNotBlank() && !action.busy) { Text("Gửi phản hồi") }
        }
        if (open && current.assignedToMe && role != Role.CUSTOMER) {
            if (role == Role.STAFF && current.type == "PAYMENT_NO_TICKET" &&
                current.order.payments.any { it.kind == "INTENT" }) {
                OutlinedButton({
                    action.run {
                        repo.check(current.order.id)
                        thread = repo.thread(current.id)
                        action.notice = "Đã cập nhật trạng thái đối soát."
                    }
                }, enabled = !action.busy) { Text("Kiểm tra lại thanh toán") }
            }
            if (role == Role.STAFF && current.type == "TICKET_EMAIL" && current.order.ticket?.status in listOf("VALID", "USED"))
                OutlinedButton({ confirmAction = "RESEND" to "Gửi lại email vé?" }, enabled = !action.busy) { Text("Gửi lại email vé") }
            if (money && role == Role.STAFF)
                OutlinedButton({ confirmAction = "ESCALATE" to "Chuyển yêu cầu cho Admin?" }, enabled = !action.busy) { Text("Chuyển Admin") }
            if (current.canResolve)
                OutlinedButton({ confirmAction = "RESOLVE" to "Đánh dấu đã giải quyết?" }, enabled = !action.busy) { Text("Đã giải quyết") }
        }
        if (current.status == "RESOLVED" && (role != Role.STAFF || current.assignedToMe))
            OutlinedButton({ confirmAction = "CLOSE" to "Đóng yêu cầu?" }, enabled = !action.busy) { Text("Đóng yêu cầu") }
        confirmAction?.let { (code, title) ->
            OpsConfirm(title, supportLabel(current.type), { confirmAction = null }) {
                confirmAction = null
                action.run {
                    if (code == "RESEND") repo.resend(current.order.id)
                    else repo.supportAction(current.id, code)
                    if (code == "ESCALATE") { thread = null; inbox = repo.support() }
                    else thread = repo.thread(current.id)
                    action.notice = if (code == "RESEND") "Đã gửi lại email vé." else "Đã cập nhật yêu cầu."
                }
            }
        }
        return
    }
    if (eligibility != null) {
        TextButton({ action.run { create = null; inbox = repo.support() } }, enabled = !action.busy) { Text("Về hộp hỗ trợ") }
        SupportCreatePanel(repo, eligibility, action, { create = it }) {
            create = null
            choosingOrder = false
            thread = it
            action.notice = "Đã tạo yêu cầu."
        }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ action.run { inbox = repo.support() } }, enabled = !action.busy) { Text("Tải lại yêu cầu") }
        if (role == Role.CUSTOMER)
            OutlinedButton({ choosingOrder = !choosingOrder }, enabled = !action.busy) { Text("Tạo yêu cầu") }
    }
    if (choosingOrder) {
        if (orders.isEmpty()) Text("Chưa có đơn để gửi yêu cầu. Bạn cũng có thể mở mục Hỗ trợ trong vé hoặc lúc thanh toán.")
        orders.forEach { order ->
            OutlinedButton({ action.run { create = repo.types(order.id) } }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) {
                Text("Đơn " + order.id.take(8) + " · " + order.seats.joinToString { it.seatCode } + " · " + opsStatus(order.status))
            }
        }
    }
    inbox?.let { items ->
        if (items.isEmpty()) Text("Chưa có yêu cầu hỗ trợ.")
        items.forEach { item ->
            OpsCard {
                Text(supportLabel(item.type), fontWeight = FontWeight.Bold)
                Text(item.movie + " · " + opsStatus(item.status))
                item.bookingCode?.let { Text(it) }
                TextButton({ action.run { thread = repo.thread(item.id) } }, enabled = !action.busy) { Text("Mở yêu cầu") }
            }
        }
    }
}

@Composable
private fun SupportCreatePanel(
    repo: OperationsRepository,
    eligibility: OpsEligibility,
    action: OpsAction,
    onRefresh: (OpsEligibility) -> Unit,
    onCreated: (OpsSupportThread) -> Unit,
) {
    var type by rememberSaveable(eligibility.order.id) { mutableStateOf<String?>(null) }
    var text by rememberSaveable(eligibility.order.id) { mutableStateOf("") }
    var acknowledged by rememberSaveable(type) { mutableStateOf(false) }
    val requestId = rememberSaveable(eligibility.order.id, type, text) { UUID.randomUUID().toString() }
    Text("Hỗ trợ đơn " + eligibility.order.bookingCode, style = MaterialTheme.typography.titleMedium)
    if (eligibility.items.isEmpty()) {
        Text("Hiện chưa có loại yêu cầu phù hợp với đơn này.")
        return
    }
    eligibility.items.forEach { value ->
        FilterChip(selected = value == type, onClick = { type = value }, label = { Text(supportLabel(value)) }, enabled = !action.busy)
    }
    val selected = type?.takeIf { it in eligibility.items } ?: return
    OpsCard {
        Text(selfHelp(selected))
        if (selected == "PAYMENT_NO_TICKET" && eligibility.order.payments.any { it.kind == "INTENT" }) {
            OutlinedButton({
                action.run {
                    repo.checkCustomerPayment(eligibility.order.id)
                    onRefresh(repo.types(eligibility.order.id))
                    action.notice = "Đã cập nhật trạng thái thanh toán."
                }
            }, enabled = !action.busy) { Text("Kiểm tra thanh toán") }
        }
        Row {
            Checkbox(acknowledged, { acknowledged = it })
            Text("Tôi vẫn cần hỗ trợ", Modifier.padding(top = 12.dp))
        }
    }
    if (acknowledged) {
        OutlinedTextField(text, { text = it.take(2000) }, label = { Text("Mô tả yêu cầu") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
        Button({
            action.run { onCreated(repo.create(eligibility.order.id, selected, text.trim(), requestId)) }
        }, enabled = text.isNotBlank() && !action.busy) { Text("Gửi yêu cầu") }
    }
}
