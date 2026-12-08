package com.nhom8.cineplex.ui.screens

import com.nhom8.cineplex.data.OpsSupportMessage
import com.nhom8.cineplex.data.ServerRefund
import com.nhom8.cineplex.data.ServerTicket
import com.nhom8.cineplex.data.isoMillis
import com.nhom8.cineplex.model.Role

const val REFUND_SUPPORT_DELAY_MS = 60_000L

enum class RefundSupportUiState {
    NONE,
    WAITING_AUTO,
    READY_TO_REPORT,
}

data class RefundSupportAssessment(
    val state: RefundSupportUiState,
    val remainingSeconds: Int = 0,
)

fun assessRefundSupportUi(
    refund: ServerRefund?,
    nowMillis: Long,
): RefundSupportAssessment {
    if (refund == null || refund.operationState == "SUCCEEDED") {
        return RefundSupportAssessment(RefundSupportUiState.NONE, 0)
    }
    val createdMillis = refund.createdAt?.let { runCatching { isoMillis(it) }.getOrNull() }
    if (createdMillis == null) {
        return RefundSupportAssessment(RefundSupportUiState.WAITING_AUTO, 60)
    }
    val elapsed = nowMillis - createdMillis
    if (elapsed >= REFUND_SUPPORT_DELAY_MS) {
        return RefundSupportAssessment(RefundSupportUiState.READY_TO_REPORT, 0)
    }
    val remaining = (((REFUND_SUPPORT_DELAY_MS - elapsed) + 999L) / 1000L)
        .toInt()
        .coerceIn(1, 60)
    return RefundSupportAssessment(RefundSupportUiState.WAITING_AUTO, remaining)
}

fun ticketContextualSupportTypes(
    ticket: ServerTicket,
    nowMillis: Long,
): List<String> {
    if (ticket.status !in listOf("VALID", "USED", "EXPIRED")) return emptyList()
    val startMillis = (ticket.showtimeStartAt ?: ticket.snapshot.startAt)
        .takeIf { it.isNotBlank() }
        ?.let { runCatching { isoMillis(it) }.getOrNull() }
    val endMillis = ticket.showtimeEndAt
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { isoMillis(it) }.getOrNull() }
    return buildList {
        if (startMillis != null && nowMillis < startMillis) {
            add("ACCESSIBILITY")
        }
        if (endMillis != null && nowMillis >= endMillis) {
            add("LOST_ITEM")
            add("SERVICE_FEEDBACK")
        }
        if (ticket.status in listOf("VALID", "USED")) {
            add("TICKET_EMAIL")
        }
    }
}

fun visibleMessagesForRole(
    role: Role,
    messages: List<OpsSupportMessage>,
): List<OpsSupportMessage> =
    if (role == Role.CUSTOMER) messages.filterNot { it.isInternal } else messages

fun canCustomerCloseTicket(role: Role, status: String, canClose: Boolean): Boolean =
    status != "CLOSED" && (role == Role.CUSTOMER || canClose)
