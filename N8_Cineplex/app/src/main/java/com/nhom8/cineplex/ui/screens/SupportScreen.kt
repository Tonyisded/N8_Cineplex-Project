package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.Role
import com.nhom8.cineplex.ui.components.CineplexIcon
import com.nhom8.cineplex.ui.theme.CineplexColors as C
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

data class SupportEntry(
    val orderId: String? = null,
    val type: String? = null,
    val threadId: String? = null,
)

@Composable
fun SupportHeaderButton(
    summary: SupportBannerState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val urgent = summary.hasWaitingReply
    val badgeCount = if (urgent) summary.waitingReplyCount else summary.openCount
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (urgent) Color(0xFFFFF0F4) else C.Surface,
        border = BorderStroke(1.dp, if (urgent) C.Primary else Color(0xFFE4D8DF)),
        modifier = modifier.heightIn(min = 38.dp).testTag("header-support-btn"),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CineplexIcon("support", Modifier.size(18.dp), color = C.Primary)
            Text(
                "Hỗ trợ",
                color = C.Primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (badgeCount > 0) {
                Surface(
                    color = if (urgent) C.Error else C.Primary,
                    shape = CircleShape,
                    modifier = Modifier.testTag("header-support-badge"),
                ) {
                    Text(
                        if (badgeCount > 9) "9+" else badgeCount.toString(),
                        Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
fun HomeSupportReminderBanner(
    summary: SupportBannerState,
    onOpen: (SupportEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!summary.hasOpen) return
    val urgent = summary.hasWaitingReply
    val targetEntry = summary.priorityTicketId?.let { SupportEntry(threadId = it) } ?: SupportEntry()
    val title = when {
        urgent && summary.waitingReplyCount == 1 && summary.priorityType == "LOST_ITEM" ->
            summary.prioritySeatCode?.let { "Rạp cập nhật đồ thất lạc tại ghế $it" }
                ?: "Rạp có phản hồi về đồ thất lạc"
        urgent && summary.waitingReplyCount == 1 ->
            "${summary.priorityType?.let(::supportLabel) ?: "Yêu cầu hỗ trợ"} · Chờ bạn trả lời"
        urgent ->
            "Bạn có ${summary.waitingReplyCount} yêu cầu hỗ trợ chờ trả lời"
        summary.openCount == 1 ->
            "Đang hỗ trợ: ${summary.priorityType?.let(::supportLabel) ?: "1 yêu cầu đang mở"}"
        else ->
            "Bạn có ${summary.openCount} yêu cầu hỗ trợ đang mở"
    }
    val subtitle = if (urgent) {
        "Nhân viên rạp vừa nhắn tin cho bạn. Nhấn để mở cuộc trò chuyện ngay."
    } else {
        "Nhấn để xem tiến độ hoặc nhắn tin trực tiếp với nhân viên rạp."
    }
    Surface(
        onClick = { onOpen(targetEntry) },
        shape = RoundedCornerShape(16.dp),
        color = if (urgent) Color(0xFFFFF4F7) else Color(0xFFFAF6F8),
        border = BorderStroke(if (urgent) 1.5.dp else 1.dp, if (urgent) C.Primary else Color(0xFFE4D8DF)),
        modifier = modifier.fillMaxWidth().testTag("home-support-banner"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = if (urgent) C.Primary else Color(0xFFF2E5EA),
                shape = CircleShape,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CineplexIcon("support", Modifier.size(18.dp), color = if (urgent) Color.White else C.Primary)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    color = if (urgent) C.Primary else C.Text,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, color = C.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Surface(
                color = if (urgent) C.Primary else Color(0xFFF3E8ED),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    if (urgent) "Trả lời ›" else "Mở ›",
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    color = if (urgent) Color.White else C.Primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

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
    "REFUND" -> "Cung cấp thêm thông tin nếu cần. Nhân viên và Quản trị viên sẽ kiểm tra lệnh hoàn và xử lý chi trả cho bạn."
    "PAYMENT_NO_TICKET" -> "Bấm Kiểm tra thanh toán trước. Nếu đã chuyển khoản nhưng vẫn chưa có vé, gửi yêu cầu kèm thời điểm chuyển để đối soát."
    "TICKET_EMAIL" -> "Nhân viên sẽ kiểm tra hộp thư và gửi lại email vé điện tử cho bạn."
    "VOUCHER" -> "Mô tả mã voucher bạn muốn dùng và thông báo lỗi (nếu có) để nhân viên giải đáp ngay."
    "ACCESSIBILITY" -> "Cho rạp biết bạn cần hỗ trợ xe lăn, người lớn tuổi hay trẻ nhỏ cùng thời gian dự kiến đến rạp."
    "LOST_ITEM" -> "Mô tả đặc điểm món đồ để nhân viên rạp kiểm tra và hẹn trao trả."
    "SERVICE_FEEDBACK" -> "Phản hồi của bạn được gửi thẳng tới Quản trị viên rạp. Không gửi mật khẩu hay thông tin ngân hàng."
    else -> ""
}

private fun supportStatusPalette(status: String): Pair<Color, Color> = when (status) {
    "NEW" -> Color(0xFFFFF3DB) to Color(0xFF8A4B00)
    "ASSIGNED" -> Color(0xFFE7F0FE) to Color(0xFF1A4F9E)
    "WAITING_CUSTOMER" -> Color(0xFFF3E8FD) to Color(0xFF6A1B9A)
    "ESCALATED" -> Color(0xFFFDECEA) to Color(0xFFB3261E)
    "RESOLVED" -> Color(0xFFE6F4EA) to Color(0xFF1E6E3E)
    "CLOSED" -> Color(0xFFECEAEF) to Color(0xFF5D6470)
    else -> Color(0xFFECEAEF) to Color(0xFF5D6470)
}

@Composable
internal fun CustomerSupportDialog(
    repo: OperationsRepository,
    orders: List<CustomerOrder>,
    entry: SupportEntry,
    dismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.92f),
            shape = RoundedCornerShape(24.dp),
            color = C.Background,
        ) {
            Column(
                Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Trung tâm hỗ trợ", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = C.Primary)
                    TextButton(dismiss) { Text("Đóng") }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SupportPanel(
                        repo = repo,
                        role = Role.CUSTOMER,
                        orders = orders,
                        initialOrder = entry.orderId,
                        initialType = entry.type,
                        initialThread = entry.threadId,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SupportPanel(
    repo: OperationsRepository,
    role: Role,
    orders: List<CustomerOrder> = emptyList(),
    initialOrder: String? = null,
    initialType: String? = null,
    initialThread: String? = null,
    onInitialRead: () -> Unit = {},
) {
    val action = rememberOpsAction()
    val scope = rememberCoroutineScope()
    var inbox by remember { mutableStateOf<List<OpsSupportSummary>?>(null) }
    var supportOrders by remember { mutableStateOf<List<OpsSupportOrder>?>(null) }
    var thread by remember { mutableStateOf<OpsSupportThread?>(null) }
    var create by remember { mutableStateOf<OpsEligibility?>(null) }
    var preselectedType by rememberSaveable { mutableStateOf(initialType) }
    var choosingOrder by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showOrderDetails by remember(thread?.id) { mutableStateOf(false) }
    var reply by rememberSaveable { mutableStateOf("") }
    var internalMode by remember(thread?.id) { mutableStateOf(false) }
    var socketConnected by remember { mutableStateOf(false) }
    var inboxTab by rememberSaveable { mutableIntStateOf(0) }
    var resumeTarget by remember { mutableStateOf<OpsPayment?>(null) }
    var resumeNote by rememberSaveable { mutableStateOf("") }
    var resolveTarget by remember { mutableStateOf<OpsPayment?>(null) }
    var resolveNote by rememberSaveable { mutableStateOf("") }
    var resolveBankRefunded by remember { mutableStateOf(true) }

    val replyId = rememberSaveable(thread?.id, thread?.messages?.size, reply, internalMode) { UUID.randomUUID().toString() }
    val resumeId = rememberSaveable(resumeTarget?.id, resumeNote) { UUID.randomUUID().toString() }

    LaunchedEffect(repo, initialOrder, initialType, initialThread) {
        action.run {
            when {
                initialThread != null -> {
                    onInitialRead()
                    thread = repo.thread(initialThread)
                }
                initialOrder != null -> {
                    val elig = repo.types(initialOrder)
                    val openMatch = initialType?.let { wanted ->
                        elig.openRequests.firstOrNull { it.type == wanted }
                    }
                    if (openMatch != null) {
                        thread = repo.thread(openMatch.id)
                    } else {
                        preselectedType = initialType
                        create = elig
                    }
                }
                else -> {
                    inbox = repo.support()
                    if (role == Role.CUSTOMER) {
                        runCatching { repo.supportOrders() }.onSuccess { supportOrders = it }
                    }
                }
            }
        }
    }

    // Realtime Socket.IO subscription for the active thread.
    val activeThreadId = thread?.id
    LaunchedEffect(repo, activeThreadId) {
        if (activeThreadId == null) return@LaunchedEffect
        var closeable: java.io.Closeable? = null
        try {
            closeable = runCatching {
                repo.watchSupportThread(
                    requestId = activeThreadId,
                    onMessage = { event ->
                        scope.launch {
                            val current = thread ?: return@launch
                            if (current.id != event.requestId) return@launch
                            if (role == Role.CUSTOMER && event.message.isInternal) return@launch
                            val exists = current.messages.any { it.id == event.message.id }
                            val merged = if (exists) current.messages else current.messages + event.message
                            thread = current.copy(
                                status = event.status,
                                adminQueue = event.adminQueue,
                                messages = merged,
                            )
                        }
                    },
                    onUpdated = {
                        scope.launch {
                            runCatching { repo.thread(activeThreadId) }.onSuccess { fresh ->
                                if (thread?.id == activeThreadId) thread = fresh
                            }
                        }
                    },
                    onConnection = { ok -> scope.launch { socketConnected = ok } },
                )
            }.getOrNull()
            awaitCancellation()
        } finally {
            socketConnected = false
            runCatching { closeable?.close() }
        }
    }

    // Realtime Socket.IO subscription for the inbox list.
    val watchingInbox = activeThreadId == null && create == null
    LaunchedEffect(repo, watchingInbox) {
        if (!watchingInbox) return@LaunchedEffect
        var closeable: java.io.Closeable? = null
        try {
            closeable = runCatching {
                repo.watchSupportInbox(
                    onUpdated = {
                        scope.launch {
                            runCatching { repo.support() }.onSuccess { inbox = it }
                        }
                    },
                    onConnection = { ok -> scope.launch { socketConnected = ok } },
                )
            }.getOrNull()
            awaitCancellation()
        } finally {
            socketConnected = false
            runCatching { closeable?.close() }
        }
    }

    // Gentle fallback sync only when Socket.IO is temporarily disconnected.
    LaunchedEffect(socketConnected, activeThreadId, watchingInbox) {
        if (socketConnected) return@LaunchedEffect
        while (true) {
            delay(15_000)
            if (activeThreadId != null) {
                runCatching { repo.thread(activeThreadId) }.onSuccess { fresh ->
                    if (thread?.id == activeThreadId) thread = fresh
                }
            } else if (watchingInbox) {
                runCatching { repo.support() }.onSuccess { inbox = it }
            }
        }
    }

    val current = thread
    val eligibility = create

    if (current != null) {
        val visibleMessages = remember(role, current.messages) {
            visibleMessagesForRole(role, current.messages)
        }
        val effectiveInternal = when {
            !current.canChatInternal -> false
            !current.canChatCustomer -> true
            else -> internalMode
        }
        val adminActionPayment = remember(role, current) {
            if (role != Role.ADMIN) null
            else current.order.payments.firstOrNull { p ->
                (current.paymentId != null && p.id == current.paymentId) ||
                    (current.type == "REFUND" && p.kind == "REFUND" && (p.resumable || p.status == "NEEDS_ADMIN")) ||
                    (current.type == "PAYMENT_NO_TICKET" && p.kind == "RECEIPT" && p.status == "NEEDS_ADMIN")
            }
        }
        val listState = rememberLazyListState()
        LaunchedEffect(visibleMessages.size, showOrderDetails, adminActionPayment?.id) {
            if (visibleMessages.isNotEmpty()) {
                val headerItems = (if (showOrderDetails) 1 else 0) + (if (adminActionPayment != null) 1 else 0) + 1
                listState.animateScrollToItem(headerItems + visibleMessages.size - 1)
            }
        }

        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Compact thread header
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        action.run {
                            thread = null
                            reply = ""
                            inbox = repo.support()
                        }
                    },
                    enabled = !action.busy,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) { Text("‹ Hộp hỗ trợ") }
                LiveConnectionChip(socketConnected)
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = C.Surface,
                border = BorderStroke(1.dp, Color(0xFFE7DCE2)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            supportLabel(current.type),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StatusPill(current.status)
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${current.order.movie} · ${current.order.bookingCode} · ${opsMoney(current.order.totalAmount)}",
                            color = C.Muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showOrderDetails = !showOrderDetails },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) { Text(if (showOrderDetails) "Ẩn đơn" else "Chi tiết đơn", fontSize = 12.sp) }
                    }
                    if (current.seatCode != null) {
                        Text("Ghế liên quan: ${current.seatCode}", fontSize = 12.sp, color = C.Primary, fontWeight = FontWeight.Medium)
                    }
                    if (role == Role.STAFF && current.adminQueue && current.status !in listOf("RESOLVED", "CLOSED")) {
                        Surface(color = Color(0xFFFFF6DC), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Đã chuyển Admin xử lý. Bạn vẫn có thể nhắn trao đổi nội bộ với Admin ở khung bên dưới.",
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                color = Color(0xFF7A4B00),
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }

            OpsFeedback(action)

            // Action strip & expandable details
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                if (showOrderDetails) {
                    item(key = "order-facts") {
                        OrderFacts(current.order, role == Role.ADMIN)
                    }
                }
                if (adminActionPayment != null) {
                    item(key = "admin-payment-box") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFFFFF8EC),
                            border = BorderStroke(1.dp, Color(0xFFE5BD71)),
                            modifier = Modifier.fillMaxWidth().testTag("admin-ticket-payment-box"),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Thao tác tài chính (Admin)", fontWeight = FontWeight.Bold, color = Color(0xFF7A4B00), fontSize = 14.sp)
                                Text("${opsStatus(adminActionPayment.kind)} · ${opsMoney(adminActionPayment.expectedAmount)} · ${opsStatus(adminActionPayment.operationState)}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                adminActionPayment.accountMasked?.let { Text("Tài khoản nhận: $it", fontSize = 12.sp, color = C.Muted) }
                                adminActionPayment.refundPhase?.let { Text("Giai đoạn: ${opsStatus(it)}", fontSize = 12.sp, color = C.Muted) }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (adminActionPayment.resumable) {
                                        Button(
                                            onClick = { resumeTarget = adminActionPayment; resumeNote = "" },
                                            enabled = !action.busy,
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Chi tiếp (PayOS)", fontSize = 12.sp) }
                                    }
                                    if (adminActionPayment.status == "NEEDS_ADMIN" && adminActionPayment.operationState != "UNKNOWN") {
                                        OutlinedButton(
                                            onClick = {
                                                resolveTarget = adminActionPayment
                                                resolveNote = ""
                                                resolveBankRefunded = adminActionPayment.kind == "REFUND"
                                            },
                                            enabled = !action.busy,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(
                                                if (adminActionPayment.kind == "REFUND") "Đã hoàn ngân hàng" else "Ghi nhận xử lý",
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "action-bar") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (current.canClaim) {
                            Button(
                                onClick = {
                                    action.run {
                                        repo.supportAction(current.id, "CLAIM")
                                        thread = repo.thread(current.id)
                                        action.notice = "Đã nhận yêu cầu."
                                    }
                                },
                                enabled = !action.busy,
                            ) { Text("Nhận yêu cầu") }
                        }
                        if (current.canCheckPayment) {
                            OutlinedButton(
                                onClick = {
                                    action.run {
                                        val res = repo.checkFromTicket(current.id)
                                        thread = res.item
                                        action.notice = res.summary
                                    }
                                },
                                enabled = !action.busy,
                            ) { Text("Kiểm tra đã thanh toán chưa") }
                        }
                        if (role == Role.CUSTOMER && current.type == "PAYMENT_NO_TICKET" && current.status !in listOf("RESOLVED", "CLOSED") &&
                            current.order.payments.any { it.kind == "INTENT" }
                        ) {
                            OutlinedButton(
                                onClick = {
                                    action.run {
                                        repo.checkCustomerPayment(current.order.id)
                                        thread = repo.thread(current.id)
                                        action.notice = "Đã kiểm tra trạng thái thanh toán."
                                    }
                                },
                                enabled = !action.busy,
                            ) { Text("Kiểm tra thanh toán") }
                        }
                        if (current.canResendTicket) {
                            Button(
                                onClick = { confirmAction = "RESEND" to "Gửi lại email vé cho khách?" },
                                enabled = !action.busy,
                            ) { Text("Gửi lại email vé") }
                        }
                        if (current.canEscalate) {
                            OutlinedButton(
                                onClick = { confirmAction = "ESCALATE" to "Chuyển yêu cầu lên Admin?" },
                                enabled = !action.busy,
                            ) { Text("Chuyển Admin") }
                        }
                        if (current.canReturnToStaff) {
                            OutlinedButton(
                                onClick = { confirmAction = "RETURN_TO_STAFF" to "Trả yêu cầu về cho Staff trao đổi với khách?" },
                                enabled = !action.busy,
                            ) { Text("Trả lại Staff") }
                        }
                        if (current.canResolve) {
                            OutlinedButton(
                                onClick = { confirmAction = "RESOLVE" to "Đánh dấu đã giải quyết?" },
                                enabled = !action.busy,
                            ) { Text("Đã giải quyết") }
                        }
                        if (canCustomerCloseTicket(role, current.status, current.canClose)) {
                            OutlinedButton(
                                onClick = { confirmAction = "CLOSE" to "Đóng yêu cầu hỗ trợ này?" },
                                enabled = !action.busy,
                                modifier = Modifier.testTag("support-close-btn"),
                            ) { Text("Đóng yêu cầu") }
                        }
                    }
                }
                if (visibleMessages.isEmpty()) {
                    item(key = "empty-msg") {
                        Text(
                            "Chưa có tin nhắn nào.",
                            color = C.Muted,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    items(visibleMessages, key = { it.id }) { msg ->
                        ChatBubble(message = msg, viewerRole = role)
                    }
                }
            }

            // Pinned bottom composer
            if (current.canChatCustomer || current.canChatInternal) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (effectiveInternal) Color(0xFFFFF8E1) else C.Surface,
                    border = BorderStroke(1.dp, if (effectiveInternal) Color(0xFFE0B341) else Color(0xFFE5DCE0)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (current.canChatInternal && role != Role.CUSTOMER) {
                            if (current.canChatCustomer) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = !internalMode,
                                        onClick = { internalMode = false },
                                        label = { Text("Chat với khách", fontSize = 12.sp) },
                                    )
                                    FilterChip(
                                        selected = internalMode,
                                        onClick = { internalMode = true },
                                        label = { Text("Nội bộ (Staff ↔ Admin)", fontSize = 12.sp) },
                                    )
                                }
                            } else {
                                Text(
                                    "Kênh nội bộ Staff ↔ Admin · Khách hàng không thấy tin nhắn này",
                                    color = Color(0xFF7A4B00),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            OutlinedTextField(
                                value = reply,
                                onValueChange = { reply = it.take(2000) },
                                placeholder = {
                                    Text(
                                        if (effectiveInternal) "Nhắn nội bộ cho ${if (role == Role.ADMIN) "Staff" else "Admin"}..."
                                        else "Nhập tin nhắn...",
                                        fontSize = 13.sp,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                maxLines = 4,
                            )
                            Button(
                                onClick = {
                                    val text = reply.trim()
                                    if (text.isBlank()) return@Button
                                    action.run {
                                        thread = repo.reply(current.id, text, replyId, isInternal = effectiveInternal)
                                        reply = ""
                                    }
                                },
                                enabled = reply.isNotBlank() && !action.busy,
                                colors = if (effectiveInternal) {
                                    ButtonDefaults.buttonColors(containerColor = Color(0xFF9A6500))
                                } else {
                                    ButtonDefaults.buttonColors(containerColor = C.Primary)
                                },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            ) { Text(if (effectiveInternal) "Nội bộ" else "Gửi") }
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFF3F0F2),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            current.status == "CLOSED" -> "Yêu cầu này đã đóng."
                            current.status == "RESOLVED" -> "Yêu cầu đã được giải quyết. Bạn có thể bấm Đóng yêu cầu ở trên."
                            role != Role.CUSTOMER && current.canClaim -> "Bấm Nhận yêu cầu ở trên để bắt đầu trò chuyện."
                            else -> "Hiện không thể gửi tin nhắn mới trong trạng thái này."
                        },
                        Modifier.padding(12.dp),
                        color = C.Muted,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        confirmAction?.let { (code, title) ->
            OpsConfirm(title, supportLabel(current.type), { confirmAction = null }) {
                confirmAction = null
                action.run {
                    when (code) {
                        "RESEND" -> {
                            val res = repo.resendFromTicket(current.id)
                            thread = res.item
                            action.notice = "Đã gửi lại email vé (lần ${res.emailSentCount}) — Yêu cầu tự chuyển Đã giải quyết."
                        }
                        else -> {
                            repo.supportAction(current.id, code)
                            thread = repo.thread(current.id)
                            action.notice = when (code) {
                                "ESCALATE" -> "Đã chuyển yêu cầu cho Admin. Bạn vẫn có thể trao đổi nội bộ tại đây."
                                "RETURN_TO_STAFF" -> "Đã trả yêu cầu về cho Staff."
                                "CLOSE" -> "Đã đóng yêu cầu hỗ trợ."
                                else -> "Đã cập nhật yêu cầu."
                            }
                        }
                    }
                }
            }
        }

        resumeTarget?.let { pay ->
            AlertDialog(
                onDismissRequest = { if (!action.busy) resumeTarget = null },
                title = { Text("Chi tiếp lệnh hoàn tiền (PayOS)?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Xác nhận sau khi đã nạp quỹ cho khoản hoàn ${opsMoney(pay.expectedAmount)}. Khi hoàn thành công, ticket sẽ tự chuyển Đã giải quyết và gửi email cho khách.")
                        OutlinedTextField(
                            resumeNote,
                            { resumeNote = it.take(1000) },
                            label = { Text("Ghi chú xác nhận nạp quỹ (>= 8 ký tự)") },
                            minLines = 2,
                            enabled = !action.busy,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            action.run {
                                repo.resumeRefundIssue(pay.id, resumeId, resumeNote.trim())
                                resumeTarget = null
                                thread = repo.thread(current.id)
                                action.notice = "Đã gửi lệnh chi tiếp PayOS. Hệ thống đang xử lý hoàn tiền."
                            }
                        },
                        enabled = !action.busy && resumeNote.trim().length >= 8,
                    ) { Text("Xác nhận chi tiếp") }
                },
                dismissButton = { TextButton({ resumeTarget = null }, enabled = !action.busy) { Text("Hủy") } },
            )
        }

        resolveTarget?.let { pay ->
            AlertDialog(
                onDismissRequest = { if (!action.busy) resolveTarget = null },
                title = { Text(if (pay.kind == "REFUND") "Xác nhận đã hoàn ngân hàng" else "Ghi nhận xử lý giao dịch") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Số tiền: ${opsMoney(pay.expectedAmount)}")
                        pay.accountMasked?.let { Text("Tài khoản: $it") }
                        if (pay.kind != "REFUND") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(resolveBankRefunded, { resolveBankRefunded = it })
                                Text("Đã hoàn bằng ngân hàng")
                            }
                        }
                        OutlinedTextField(
                            resolveNote,
                            { resolveNote = it.take(1000) },
                            label = { Text("Mã tham chiếu ngân hàng / ghi chú (>= 8 ký tự)") },
                            minLines = 2,
                            enabled = !action.busy,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            action.run {
                                repo.resolvePaymentIssue(pay.id, resolveBankRefunded, resolveNote.trim())
                                resolveTarget = null
                                thread = repo.thread(current.id)
                                action.notice = "Đã ghi nhận hoàn tất — Yêu cầu tự chuyển Đã giải quyết."
                            }
                        },
                        enabled = !action.busy && resolveNote.trim().length >= 8,
                    ) { Text("Xác nhận") }
                },
                dismissButton = { TextButton({ resolveTarget = null }, enabled = !action.busy) { Text("Hủy") } },
            )
        }
        return
    }

    if (eligibility != null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton({
                action.run {
                    create = null
                    preselectedType = null
                    inbox = repo.support()
                }
            }, enabled = !action.busy) { Text("‹ Về hộp hỗ trợ") }
            OpsFeedback(action)
            SupportCreatePanel(
                repo = repo,
                eligibility = eligibility,
                initialType = preselectedType,
                action = action,
                onRefresh = { create = it },
                onOpenExisting = { existingId ->
                    action.run {
                        create = null
                        preselectedType = null
                        thread = repo.thread(existingId)
                    }
                },
                onCreated = {
                    create = null
                    preselectedType = null
                    choosingOrder = false
                    thread = it
                    action.notice = "Đã gửi yêu cầu hỗ trợ."
                },
            )
        }
        return
    }

    // Inbox list screen
    val allItems = inbox.orEmpty()
    val shownInbox = remember(role, allItems, inboxTab) {
        when (role) {
            Role.ADMIN -> if (inboxTab == 0) allItems.filter { it.adminQueue } else allItems.filter { it.type in listOf("REFUND", "PAYMENT_NO_TICKET") }
            Role.STAFF -> if (inboxTab == 0) allItems.filter { !it.adminQueue } else allItems.filter { it.adminQueue }
            Role.CUSTOMER -> allItems
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    action.run {
                        inbox = repo.support()
                        if (role == Role.CUSTOMER) runCatching { repo.supportOrders() }.onSuccess { supportOrders = it }
                    }
                }, enabled = !action.busy) { Text("Tải lại") }
                if (role == Role.CUSTOMER) {
                    OutlinedButton({
                        choosingOrder = !choosingOrder
                        if (choosingOrder && supportOrders == null) {
                            action.run { supportOrders = repo.supportOrders() }
                        }
                    }, enabled = !action.busy) { Text(if (choosingOrder) "Đóng chọn đơn" else "+ Tạo yêu cầu") }
                }
            }
            LiveConnectionChip(socketConnected)
        }

        if (role == Role.ADMIN || role == Role.STAFF) {
            val firstCount = if (role == Role.ADMIN) allItems.count { it.adminQueue && it.status !in listOf("RESOLVED", "CLOSED") }
            else allItems.count { !it.adminQueue && it.status !in listOf("RESOLVED", "CLOSED") }
            val secondCount = if (role == Role.ADMIN) allItems.count { it.type in listOf("REFUND", "PAYMENT_NO_TICKET") && it.status !in listOf("RESOLVED", "CLOSED") }
            else allItems.count { it.adminQueue && it.status !in listOf("RESOLVED", "CLOSED") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = inboxTab == 0,
                    onClick = { inboxTab = 0 },
                    label = {
                        Text(
                            if (role == Role.ADMIN) "Cần Admin xử lý ($firstCount)"
                            else "Cần Staff xử lý ($firstCount)",
                            fontSize = 12.sp,
                        )
                    },
                )
                FilterChip(
                    selected = inboxTab == 1,
                    onClick = { inboxTab = 1 },
                    label = {
                        Text(
                            if (role == Role.ADMIN) "Thanh toán & Hoàn tiền ($secondCount)"
                            else "Đã chuyển Admin ($secondCount)",
                            fontSize = 12.sp,
                        )
                    },
                )
            }
        }

        OpsFeedback(action)

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (choosingOrder && role == Role.CUSTOMER) {
                val eligibleOrders = supportOrders.orEmpty()
                if (eligibleOrders.isEmpty() && orders.isEmpty()) {
                    item(key = "no-orders") {
                        Text(
                            "Chưa có đơn nào đủ điều kiện gửi hỗ trợ. Bạn cũng có thể bấm nút hỗ trợ ngay trong từng vé hoặc màn thanh toán.",
                            color = C.Muted,
                            fontSize = 13.sp,
                        )
                    }
                } else if (eligibleOrders.isNotEmpty()) {
                    items(eligibleOrders, key = { "ord-${it.id}" }) { ord ->
                        Surface(
                            onClick = {
                                action.run {
                                    preselectedType = null
                                    create = repo.types(ord.id)
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = C.Surface,
                            border = BorderStroke(1.dp, Color(0xFFE4D8DF)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(ord.movie, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(opsStatus(ord.status), fontSize = 11.sp, color = C.Primary, fontWeight = FontWeight.SemiBold)
                                }
                                Text("${ord.bookingCode} · Ghế ${ord.seats.joinToString()} · ${opsMoney(ord.totalAmount)}", fontSize = 12.sp, color = C.Muted)
                            }
                        }
                    }
                } else {
                    items(orders, key = { "legacy-${it.id}" }) { order ->
                        OutlinedButton({ action.run { create = repo.types(order.id) } }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Đơn ${order.id.take(8)} · ${order.seats.joinToString { it.seatCode }} · ${opsStatus(order.status)}")
                        }
                    }
                }
            }

            if (inbox != null && shownInbox.isEmpty()) {
                item(key = "empty-inbox") {
                    Text(
                        "Chưa có yêu cầu hỗ trợ nào trong mục này.",
                        color = C.Muted,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            items(shownInbox, key = { it.id }) { item ->
                Surface(
                    onClick = { action.run { thread = repo.thread(item.id) } },
                    shape = RoundedCornerShape(18.dp),
                    color = C.Surface,
                    border = BorderStroke(1.dp, Color(0xFFE7DCE2)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(supportLabel(item.type), fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            StatusPill(item.status)
                        }
                        Text(item.movie, fontSize = 13.sp, color = C.Text)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                buildList {
                                    item.bookingCode?.let { add(it) }
                                    item.seatCode?.let { add("Ghế $it") }
                                    if (role != Role.CUSTOMER && item.adminQueue) add("Hàng đợi Admin")
                                }.joinToString(" · "),
                                fontSize = 12.sp,
                                color = C.Muted,
                            )
                            item.updatedAt?.let { Text(opsTime(it), fontSize = 11.sp, color = C.Muted) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: OpsSupportMessage, viewerRole: Role) {
    val isSystem = message.authorRole == null ||
        message.body.startsWith("Yêu cầu đã được") ||
        message.body.startsWith("Khách hàng đã đóng") ||
        message.body.startsWith("Giao dịch liên quan") ||
        message.body.startsWith("Nhân viên đã gửi lại email vé")

    if (message.isInternal) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFFFFF6DC),
            border = BorderStroke(1.dp, Color(0xFFE0B341)),
            modifier = Modifier.fillMaxWidth().testTag("internal-message-${message.id}"),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = Color(0xFFE8BE53), shape = RoundedCornerShape(50)) {
                        Text(
                            "NỘI BỘ · Khách không thấy",
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            color = Color(0xFF4A2E00),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "${roleDisplayName(message.authorRole)} · ${opsTime(message.createdAt)}",
                        fontSize = 11.sp,
                        color = Color(0xFF7A4B00),
                    )
                }
                Text(message.body, fontSize = 14.sp, color = Color(0xFF3E2700))
            }
        }
        return
    }

    if (isSystem) {
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            Surface(color = Color(0xFFEEEAF0), shape = RoundedCornerShape(50)) {
                Text(
                    "${message.body} · ${opsTime(message.createdAt)}",
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = C.Muted,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    val isMine = when (viewerRole) {
        Role.CUSTOMER -> message.authorRole == "CUSTOMER"
        Role.STAFF -> message.authorRole == "STAFF"
        Role.ADMIN -> message.authorRole == "ADMIN"
    }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isMine) 18.dp else 4.dp,
                bottomEnd = if (isMine) 4.dp else 18.dp,
            ),
            color = if (isMine) C.Primary else Color(0xFFF3EFF2),
            modifier = Modifier.widthIn(max = 290.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (isMine) "Bạn · ${opsTime(message.createdAt)}"
                    else "${roleDisplayName(message.authorRole)} · ${opsTime(message.createdAt)}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isMine) Color.White.copy(alpha = 0.82f) else C.Muted,
                )
                Text(
                    message.body,
                    fontSize = 14.sp,
                    color = if (isMine) Color.White else C.Text,
                )
            }
        }
    }
}

private fun roleDisplayName(role: String?): String = when (role) {
    "CUSTOMER" -> "Khách hàng"
    "STAFF" -> "Nhân viên"
    "ADMIN" -> "Quản trị viên"
    else -> "N8 Cineplex"
}

@Composable
private fun StatusPill(status: String) {
    val (bg, fg) = supportStatusPalette(status)
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(
            opsStatus(status),
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun LiveConnectionChip(connected: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier.size(8.dp).clip(CircleShape).background(if (connected) Color(0xFF238636) else Color(0xFFD29922)),
        )
        Text(
            if (connected) "Trực tuyến" else "Đang đồng bộ",
            fontSize = 11.sp,
            color = C.Muted,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupportCreatePanel(
    repo: OperationsRepository,
    eligibility: OpsEligibility,
    initialType: String?,
    action: OpsAction,
    onRefresh: (OpsEligibility) -> Unit,
    onOpenExisting: (String) -> Unit,
    onCreated: (OpsSupportThread) -> Unit,
) {
    var type by rememberSaveable(eligibility.order.id, initialType) {
        mutableStateOf(initialType?.takeIf { it in eligibility.items } ?: eligibility.items.singleOrNull())
    }
    var text by rememberSaveable(eligibility.order.id, type) { mutableStateOf("") }
    val requestId = rememberSaveable(eligibility.order.id, type, text) { UUID.randomUUID().toString() }

    Text("Hỗ trợ đơn ${eligibility.order.bookingCode}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Text(
        "${eligibility.order.movie} · Ghế ${eligibility.order.seats.joinToString { it.code }} · ${opsMoney(eligibility.order.totalAmount)}",
        fontSize = 13.sp,
        color = C.Muted,
    )

    if (eligibility.items.isEmpty()) {
        Text("Hiện chưa có loại yêu cầu phù hợp với trạng thái đơn này.", color = C.Muted)
        return
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        eligibility.items.forEach { value ->
            FilterChip(
                selected = value == type,
                onClick = { type = value },
                label = { Text(supportLabel(value), fontSize = 12.sp) },
                enabled = !action.busy,
            )
        }
    }

    val selected = type?.takeIf { it in eligibility.items } ?: return
    val existingOpen = eligibility.openRequests.firstOrNull { it.type == selected }
    if (existingOpen != null) {
        OpsCard {
            Text("Đơn này đã có yêu cầu \"${supportLabel(selected)}\" đang mở.", fontWeight = FontWeight.SemiBold)
            Button({ onOpenExisting(existingOpen.id) }, Modifier.fillMaxWidth()) {
                Text("Mở cuộc trò chuyện đang xử lý")
            }
        }
        return
    }

    OpsCard {
        Text(selfHelp(selected), fontSize = 13.sp, color = C.Muted)
        if (selected == "PAYMENT_NO_TICKET" && eligibility.order.payments.any { it.kind == "INTENT" }) {
            OutlinedButton({
                action.run {
                    repo.checkCustomerPayment(eligibility.order.id)
                    onRefresh(repo.types(eligibility.order.id))
                    action.notice = "Đã cập nhật trạng thái thanh toán mới nhất."
                }
            }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Kiểm tra thanh toán ngay") }
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(2000) },
        label = { Text("Mô tả chi tiết để nhân viên hỗ trợ nhanh") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
    )
    Button(
        onClick = {
            action.run { onCreated(repo.create(eligibility.order.id, selected, text.trim(), requestId)) }
        },
        enabled = text.isNotBlank() && !action.busy,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
    ) { Text("Gửi yêu cầu hỗ trợ") }
}
