package com.nhom8.cineplex

import com.nhom8.cineplex.data.OpsSupportMessage
import com.nhom8.cineplex.data.OpsSupportSummary
import com.nhom8.cineplex.data.ServerRefund
import com.nhom8.cineplex.data.ServerTicket
import com.nhom8.cineplex.data.SupportSocketMessageEvent
import com.nhom8.cineplex.data.SupportSocketUpdateEvent
import com.nhom8.cineplex.data.TicketSnapshot
import com.nhom8.cineplex.data.isoMillis
import com.nhom8.cineplex.model.Role
import com.nhom8.cineplex.ui.screens.RefundSupportUiState
import com.nhom8.cineplex.ui.screens.assessRefundSupportUi
import com.nhom8.cineplex.ui.screens.canCustomerCloseTicket
import com.nhom8.cineplex.ui.screens.summarizeCustomerSupportInbox
import com.nhom8.cineplex.ui.screens.ticketContextualSupportTypes
import com.nhom8.cineplex.ui.screens.visibleMessagesForRole
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportFlowTest {

    @Test
    fun refundSupportUiRespects60SecondThresholdAndSucceededState() {
        val created = "2026-12-08T10:00:00.000Z"
        val createdMs = isoMillis(created)
        val pendingRefund = ServerRefund(
            id = "ref-1",
            status = "PENDING",
            operationState = "PROCESSING",
            amount = "120000",
            createdAt = created,
        )

        val at15s = assessRefundSupportUi(pendingRefund, createdMs + 15_000L)
        assertEquals(RefundSupportUiState.WAITING_AUTO, at15s.state)
        assertEquals(45, at15s.remainingSeconds)

        val at59s = assessRefundSupportUi(pendingRefund, createdMs + 59_500L)
        assertEquals(RefundSupportUiState.WAITING_AUTO, at59s.state)
        assertEquals(1, at59s.remainingSeconds)

        val at60s = assessRefundSupportUi(pendingRefund, createdMs + 60_000L)
        assertEquals(RefundSupportUiState.READY_TO_REPORT, at60s.state)
        assertEquals(0, at60s.remainingSeconds)

        val succeeded = pendingRefund.copy(status = "RESOLVED", operationState = "SUCCEEDED")
        assertEquals(RefundSupportUiState.NONE, assessRefundSupportUi(succeeded, createdMs + 120_000L).state)
        assertEquals(RefundSupportUiState.NONE, assessRefundSupportUi(null, createdMs + 120_000L).state)
    }

    @Test
    fun ticketContextualSupportSwitchesBeforeDuringAndAfterShowtime() {
        val startIso = "2026-12-08T12:00:00.000Z"
        val endIso = "2026-12-08T14:00:00.000Z"
        val startMs = isoMillis(startIso)
        val endMs = isoMillis(endIso)
        val ticket = ServerTicket(
            id = "t-1",
            orderId = "o-1",
            status = "VALID",
            bookingCode = "N8TEST",
            issuedAt = "2026-12-08T09:00:00.000Z",
            expiresAt = "2026-12-08T12:30:00.000Z",
            snapshot = TicketSnapshot(movieTitle = "Phim hay", startAt = startIso),
            showtimeStartAt = startIso,
            showtimeEndAt = endIso,
        )

        // Before showtime: special assistance + ticket email
        assertEquals(
            listOf("ACCESSIBILITY", "TICKET_EMAIL"),
            ticketContextualSupportTypes(ticket, startMs - 60_000L),
        )

        // During showtime: only ticket email
        assertEquals(
            listOf("TICKET_EMAIL"),
            ticketContextualSupportTypes(ticket, startMs + 30 * 60_000L),
        )

        // After showtime on USED ticket: lost item + service feedback + ticket email
        val usedTicket = ticket.copy(status = "USED")
        assertEquals(
            listOf("LOST_ITEM", "SERVICE_FEEDBACK", "TICKET_EMAIL"),
            ticketContextualSupportTypes(usedTicket, endMs + 1_000L),
        )

        // After showtime on EXPIRED paid ticket: lost item + service feedback (no resend email)
        val expiredTicket = ticket.copy(status = "EXPIRED")
        assertEquals(
            listOf("LOST_ITEM", "SERVICE_FEEDBACK"),
            ticketContextualSupportTypes(expiredTicket, endMs + 1_000L),
        )

        // Refunded ticket shows no post-showtime/accessibility actions
        assertTrue(
            ticketContextualSupportTypes(ticket.copy(status = "REFUNDED"), endMs + 1_000L).isEmpty(),
        )
    }

    @Test
    fun internalMessagesAreHiddenFromCustomerAndCustomerCanCloseAnyOpenTicket() {
        val messages = listOf(
            OpsSupportMessage("1", "CUSTOMER", body = "Tôi chưa nhận được vé", createdAt = "2026-12-08T10:00:00.000Z", isInternal = false),
            OpsSupportMessage("2", "ADMIN", body = "Đơn này chưa chuyển tiền trên PayOS", createdAt = "2026-12-08T10:01:00.000Z", isInternal = true),
            OpsSupportMessage("3", "STAFF", body = "Rạp kiểm tra thấy đơn chưa có giao dịch", createdAt = "2026-12-08T10:02:00.000Z", isInternal = false),
        )

        val customerVisible = visibleMessagesForRole(Role.CUSTOMER, messages)
        assertEquals(2, customerVisible.size)
        assertFalse(customerVisible.any { it.isInternal })

        assertEquals(3, visibleMessagesForRole(Role.STAFF, messages).size)
        assertEquals(3, visibleMessagesForRole(Role.ADMIN, messages).size)

        // Customer can close in any non-CLOSED status
        assertTrue(canCustomerCloseTicket(Role.CUSTOMER, "NEW", canClose = false))
        assertTrue(canCustomerCloseTicket(Role.CUSTOMER, "ASSIGNED", canClose = false))
        assertTrue(canCustomerCloseTicket(Role.CUSTOMER, "ESCALATED", canClose = false))
        assertTrue(canCustomerCloseTicket(Role.CUSTOMER, "RESOLVED", canClose = true))
        assertFalse(canCustomerCloseTicket(Role.CUSTOMER, "CLOSED", canClose = false))

        // Staff follows backend canClose flag
        assertFalse(canCustomerCloseTicket(Role.STAFF, "ASSIGNED", canClose = false))
        assertTrue(canCustomerCloseTicket(Role.STAFF, "RESOLVED", canClose = true))
    }

    @Test
    fun supportSocketPayloadsDeserializeCleanly() {
        val json = Json { ignoreUnknownKeys = true }
        val msgPayload = """
            {
              "requestId": "req-1",
              "status": "ESCALATED",
              "adminQueue": true,
              "assigneeId": null,
              "updatedAt": "2026-12-08T10:05:00.000Z",
              "message": {
                "id": "msg-1",
                "authorRole": "ADMIN",
                "isInternal": true,
                "body": "Nội bộ: chưa có giao dịch PayOS",
                "createdAt": "2026-12-08T10:05:00.000Z"
              }
            }
        """.trimIndent()
        val parsedMsg = json.decodeFromString<SupportSocketMessageEvent>(msgPayload)
        assertEquals("req-1", parsedMsg.requestId)
        assertTrue(parsedMsg.adminQueue)
        assertTrue(parsedMsg.message.isInternal)
        assertEquals("ADMIN", parsedMsg.message.authorRole)

        val updPayload = """
            {
              "requestId": "req-1",
              "type": "TICKET_EMAIL",
              "status": "RESOLVED",
              "adminQueue": false,
              "assigneeId": "staff-1",
              "updatedAt": "2026-12-08T10:06:00.000Z",
              "reason": "RESOLVED"
            }
        """.trimIndent()
        val parsedUpd = json.decodeFromString<SupportSocketUpdateEvent>(updPayload)
        assertEquals("RESOLVED", parsedUpd.status)
        assertEquals("RESOLVED", parsedUpd.reason)
    }

    @Test
    fun homeSupportBannerSummaryPrioritizesWaitingCustomerAndHidesWhenAllClosed() {
        val closedOnly = listOf(
            OpsSupportSummary("r1", "VOUCHER", "RESOLVED", "Phim A"),
            OpsSupportSummary("r2", "LOST_ITEM", "CLOSED", "Phim B"),
        )
        val emptyState = summarizeCustomerSupportInbox(closedOnly)
        assertFalse(emptyState.hasOpen)
        assertFalse(emptyState.hasWaitingReply)
        assertEquals(0, emptyState.openCount)

        val singleOpen = listOf(
            OpsSupportSummary("r3", "ACCESSIBILITY", "ASSIGNED", "Phim C"),
            OpsSupportSummary("r1", "VOUCHER", "RESOLVED", "Phim A"),
        )
        val openState = summarizeCustomerSupportInbox(singleOpen)
        assertTrue(openState.hasOpen)
        assertFalse(openState.hasWaitingReply)
        assertEquals(1, openState.openCount)
        assertEquals("r3", openState.priorityTicketId)
        assertEquals("ACCESSIBILITY", openState.priorityType)

        val waitingTakesPriority = listOf(
            OpsSupportSummary("r3", "ACCESSIBILITY", "ASSIGNED", "Phim C"),
            OpsSupportSummary("r4", "LOST_ITEM", "WAITING_CUSTOMER", "Phim D", seatCode = "B5"),
        )
        val waitingState = summarizeCustomerSupportInbox(waitingTakesPriority)
        assertTrue(waitingState.hasOpen)
        assertTrue(waitingState.hasWaitingReply)
        assertEquals(2, waitingState.openCount)
        assertEquals(1, waitingState.waitingReplyCount)
        assertEquals("r4", waitingState.priorityTicketId)
        assertEquals("LOST_ITEM", waitingState.priorityType)
        assertEquals("B5", waitingState.prioritySeatCode)

        val multiWaiting = listOf(
            OpsSupportSummary("r4", "LOST_ITEM", "WAITING_CUSTOMER", "Phim D"),
            OpsSupportSummary("r5", "VOUCHER", "WAITING_CUSTOMER", "Phim E"),
        )
        val multiState = summarizeCustomerSupportInbox(multiWaiting)
        assertEquals(2, multiState.waitingReplyCount)
        assertEquals(null, multiState.priorityTicketId)
    }
}
