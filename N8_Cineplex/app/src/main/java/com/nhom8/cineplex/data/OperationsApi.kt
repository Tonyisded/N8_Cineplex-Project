package com.nhom8.cineplex.data

import com.nhom8.cineplex.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.*
import java.io.Closeable

private val operationsJson = Json { ignoreUnknownKeys = true }

@Serializable data class OpsItems<T>(val items: List<T>)
@Serializable data class OpsItem<T>(val item: T)
@Serializable data class OpsSeat(val code: String, val status: String)
@Serializable data class OpsCombo(val name: String, val quantity: Int)
@Serializable data class OpsTicket(val id: String, val status: String, val checkedInAt: String? = null, val checkedInBy: String? = null, val emailSentCount: Int)
@Serializable data class OpsEvent(val kind: String, val at: String, val status: String)
@Serializable data class OpsRefundAttempt(val attempt: Int, val sentAt: String, val status: String)
@Serializable data class OpsPayment(
    val id: String, val kind: String, val status: String, val operationState: String,
    val issueReason: String? = null, val expectedAmount: String, val receivedAmount: String? = null,
    val attempts: Int? = null, val refundPhase: String? = null, val providerTransactionId: String? = null,
    val providerObjectId: String? = null, val resolutionNote: String? = null,
    val refundAttempts: List<OpsRefundAttempt> = emptyList(),
    val createdAt: String? = null, val paidAt: String? = null,
    val accountMasked: String? = null, val resumable: Boolean = false,
)
@Serializable data class OpsOrder(
    val id: String, val bookingCode: String, val emailMasked: String? = null, val status: String,
    val totalAmount: String, val movie: String, val auditorium: String, val startAt: String, val endAt: String,
    val seats: List<OpsSeat>, val combos: List<OpsCombo>, val ticket: OpsTicket? = null,
    val payments: List<OpsPayment>, val timeline: List<OpsEvent>,
)
@Serializable data class OpsScan(
    val bookingCode: String, val movie: String, val seats: List<String>,
    val combos: List<OpsCombo>, val checkedInBy: String, val checkedInAt: String,
)
@Serializable data class OpsStaff(val id: String, val fullName: String, val email: String, val isActive: Boolean, val invited: Boolean)
@Serializable data class OpsInvitation(val id: String, val sent: Boolean)
@Serializable data class OpsShowtime(val id: String, val movie: String, val auditorium: String, val startAt: String)
@Serializable data class OpsOpenSupportRef(
    val id: String, val type: String, val status: String, val seatCode: String? = null,
)
@Serializable data class OpsSupportOrder(
    val id: String,
    val bookingCode: String,
    val status: String,
    val movie: String,
    val auditorium: String = "",
    val startAt: String,
    val endAt: String,
    val expiresAt: String,
    val totalAmount: String,
    val seats: List<String> = emptyList(),
    val hasPaymentIntent: Boolean = false,
    val refundCreatedAt: String? = null,
    val refundState: String? = null,
    val eligibleTypes: List<String> = emptyList(),
    val openRequests: List<OpsOpenSupportRef> = emptyList(),
)
@Serializable data class OpsSupportSummary(
    val id: String,
    val type: String,
    val status: String,
    val movie: String,
    val bookingCode: String? = null,
    val orderId: String? = null,
    val adminQueue: Boolean = false,
    val assignedToMe: Boolean = false,
    val unassigned: Boolean = false,
    val updatedAt: String? = null,
    val seatCode: String? = null,
)
@Serializable data class OpsSupportMessage(
    val id: String,
    val authorRole: String? = null,
    val body: String,
    val createdAt: String,
    val isInternal: Boolean = false,
)
@Serializable data class OpsSupportThread(
    val id: String,
    val type: String,
    val status: String,
    val seatCode: String? = null,
    val paymentId: String? = null,
    val assignedToMe: Boolean,
    val unassigned: Boolean,
    val canResolve: Boolean = false,
    val order: OpsOrder,
    val messages: List<OpsSupportMessage>,
    val adminQueue: Boolean = false,
    val canClaim: Boolean = false,
    val canChatCustomer: Boolean = false,
    val canChatInternal: Boolean = false,
    val canEscalate: Boolean = false,
    val canReturnToStaff: Boolean = false,
    val canResendTicket: Boolean = false,
    val canCheckPayment: Boolean = false,
    val canClose: Boolean = false,
)
@Serializable data class OpsEligibility(
    val items: List<String>,
    val order: OpsOrder,
    val openRequests: List<OpsOpenSupportRef> = emptyList(),
)
@Serializable data class OpsResendResult(
    val sent: Boolean,
    val emailSentCount: Int = 0,
    val item: OpsSupportThread,
)
@Serializable data class OpsCheckPaymentResult(
    val paid: Boolean,
    val ticketIssued: Boolean,
    val summary: String,
    val item: OpsSupportThread,
)
@Serializable data class OpsDashboard(
    val from: String, val to: String, val received: String, val refunded: String, val revenue: String,
    val soldSeats: Int, val capacity: Int, val occupiedSeats: Int, val refundedSeats: Int, val noShowSeats: Int,
    val comboOrders: Int, val paidOrders: Int, val vouchers: Int, val supportByType: Map<String, Int>,
    val occupancyRate: Double, val refundRate: Double, val noShowRate: Double, val comboRate: Double,
)
@Serializable private data class ScanBody(val payload: String)
@Serializable private data class OrderSearchBody(val q: String)
@Serializable private data class ComboStatusBody(val status: String)
@Serializable private data class PriceBody(val price: String)
@Serializable private data class StaffBody(val email: String, val fullName: String)
@Serializable private data class StaffStatusBody(val isActive: Boolean)
@Serializable private data class OpenSupportBody(val orderId: String, val type: String, val message: String, val requestId: String)
@Serializable private data class SupportMessageBody(val message: String, val requestId: String, val isInternal: Boolean? = null)
@Serializable private data class FoundItemBody(val showtimeId: String, val seatCode: String, val message: String, val requestId: String)
@Serializable private data class SupportActionBody(val action: String)

private interface OperationsApi {
    @POST("staff/orders/search") suspend fun orders(@Header("Authorization") auth: String, @Body body: OrderSearchBody): OpsItems<OpsOrder>
    @POST("staff/orders/{id}/payment/check") suspend fun check(@Header("Authorization") auth: String, @Path("id") id: String): OpsItem<OpsOrder>
    @POST("staff/orders/{id}/resend-ticket") suspend fun resend(@Header("Authorization") auth: String, @Path("id") id: String)
    @POST("staff/tickets/scan") suspend fun scan(@Header("Authorization") auth: String, @Body body: ScanBody): OpsItem<OpsScan>
    @GET("combos") suspend fun combos(@Header("Authorization") auth: String): OpsItems<ServerCombo>
    @PATCH("staff/combos/{id}/status") suspend fun comboStatus(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: ComboStatusBody)
    @PATCH("admin/combos/{id}/price") suspend fun comboPrice(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: PriceBody)
    @Multipart @POST("admin/combos/{id}/image") suspend fun comboImage(@Header("Authorization") auth: String, @Path("id") id: String, @Part file: MultipartBody.Part)
    @GET("admin/staff") suspend fun staff(@Header("Authorization") auth: String): OpsItems<OpsStaff>
    @POST("admin/staff") suspend fun createStaff(@Header("Authorization") auth: String, @Body body: StaffBody): OpsInvitation
    @POST("admin/staff/{id}/invite") suspend fun invite(@Header("Authorization") auth: String, @Path("id") id: String): OpsInvitation
    @PATCH("admin/staff/{id}") suspend fun staffStatus(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: StaffStatusBody)
    @GET("staff/lost-items/showtimes") suspend fun lostShows(@Header("Authorization") auth: String): OpsItems<OpsShowtime>
    @GET("staff/lost-items/showtimes/{id}/seats") suspend fun lostSeats(@Header("Authorization") auth: String, @Path("id") id: String): OpsItems<String>
    @POST("staff/lost-items") suspend fun found(@Header("Authorization") auth: String, @Body body: FoundItemBody)
    @GET("support") suspend fun support(@Header("Authorization") auth: String): OpsItems<OpsSupportSummary>
    @GET("support/orders") suspend fun supportOrders(@Header("Authorization") auth: String): OpsItems<OpsSupportOrder>
    @GET("support/{id}") suspend fun supportThread(@Header("Authorization") auth: String, @Path("id") id: String): OpsItem<OpsSupportThread>
    @GET("support/orders/{id}/types") suspend fun types(@Header("Authorization") auth: String, @Path("id") id: String): OpsEligibility
    @POST("support") suspend fun createSupport(@Header("Authorization") auth: String, @Body body: OpenSupportBody): OpsItem<OpsSupportThread>
    @POST("support/{id}/messages") suspend fun reply(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: SupportMessageBody): OpsItem<OpsSupportThread>
    @POST("support/{id}/action") suspend fun supportAction(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: SupportActionBody)
    @POST("support/{id}/resend-ticket") suspend fun resendTicketFromSupport(@Header("Authorization") auth: String, @Path("id") id: String): OpsResendResult
    @POST("support/{id}/check-payment") suspend fun checkPaymentFromSupport(@Header("Authorization") auth: String, @Path("id") id: String): OpsCheckPaymentResult
    @GET("admin/dashboard") suspend fun dashboard(@Header("Authorization") auth: String, @Query("days") days: Int): OpsItem<OpsDashboard>
}

class OperationsRepository(private val account: ApiAccountRepository) {
    private val customerTickets = ApiTicketsRepository(account)
    private val socketClient = SupportSocketClient(account)
    private val api = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
        .client(cineplexHttpClient())
        .addConverterFactory(operationsJson.asConverterFactory("application/json".toMediaType()))
        .build().create(OperationsApi::class.java)

    suspend fun orders(query: String) = account.withAuthorization { api.orders(it, OrderSearchBody(query)).items }
    suspend fun check(id: String) = account.withAuthorization { api.check(it, id).item }
    suspend fun resend(id: String) = account.withAuthorization { api.resend(it, id) }
    suspend fun scan(payload: String) = account.withAuthorization { api.scan(it, ScanBody(payload)).item }
    suspend fun combos() = account.withAuthorization { api.combos(it).items }
    suspend fun comboStatus(id: String, status: String) = account.withAuthorization { api.comboStatus(it, id, ComboStatusBody(status)) }
    suspend fun comboPrice(id: String, price: String) = account.withAuthorization { api.comboPrice(it, id, PriceBody(price)) }
    suspend fun comboImage(id: String, bytes: ByteArray, mime: String) = account.withAuthorization {
        api.comboImage(it, id, MultipartBody.Part.createFormData("file", "combo", bytes.toRequestBody(mime.toMediaType())))
    }
    suspend fun staff() = account.withAuthorization { api.staff(it).items }
    suspend fun createStaff(email: String, name: String) = account.withAuthorization { api.createStaff(it, StaffBody(email, name)) }
    suspend fun invite(id: String) = account.withAuthorization { api.invite(it, id) }
    suspend fun staffStatus(id: String, active: Boolean) = account.withAuthorization { api.staffStatus(it, id, StaffStatusBody(active)) }
    suspend fun lostShows() = account.withAuthorization { api.lostShows(it).items }
    suspend fun lostSeats(id: String) = account.withAuthorization { api.lostSeats(it, id).items }
    suspend fun found(id: String, seat: String, text: String, requestId: String) =
        account.withAuthorization { api.found(it, FoundItemBody(id, seat, text, requestId)) }
    suspend fun support() = account.withAuthorization { api.support(it).items }
    suspend fun supportOrders() = account.withAuthorization { api.supportOrders(it).items }
    suspend fun thread(id: String) = account.withAuthorization { api.supportThread(it, id).item }
    suspend fun types(orderId: String) = account.withAuthorization { api.types(it, orderId) }
    suspend fun create(orderId: String, type: String, text: String, requestId: String) =
        account.withAuthorization { api.createSupport(it, OpenSupportBody(orderId, type, text, requestId)).item }
    suspend fun reply(id: String, text: String, requestId: String, isInternal: Boolean = false) =
        account.withAuthorization {
            api.reply(it, id, SupportMessageBody(text, requestId, if (isInternal) true else null)).item
        }
    suspend fun supportAction(id: String, action: String) = account.withAuthorization { api.supportAction(it, id, SupportActionBody(action)) }
    suspend fun resendFromTicket(id: String) = account.withAuthorization { api.resendTicketFromSupport(it, id) }
    suspend fun checkFromTicket(id: String) = account.withAuthorization { api.checkPaymentFromSupport(it, id) }
    suspend fun dashboard(days: Int) = account.withAuthorization { api.dashboard(it, days).item }
    suspend fun checkCustomerPayment(id: String) = customerTickets.checkPayment(id)
    suspend fun resumeRefundIssue(paymentId: String, requestId: String, note: String) =
        customerTickets.resumeIssue(paymentId, requestId, note)
    suspend fun resolvePaymentIssue(paymentId: String, bankRefunded: Boolean, note: String) =
        customerTickets.resolveIssue(
            paymentId,
            if (bankRefunded) "MARK_BANK_REFUNDED" else "MARK_RESOLVED",
            note,
        )
    suspend fun watchSupportInbox(
        onUpdated: () -> Unit,
        onConnection: (Boolean) -> Unit,
    ): Closeable = socketClient.watchInbox(onUpdated, onConnection)
    suspend fun watchSupportThread(
        requestId: String,
        onMessage: (SupportSocketMessageEvent) -> Unit,
        onUpdated: (SupportSocketUpdateEvent?) -> Unit,
        onConnection: (Boolean) -> Unit,
    ): Closeable = socketClient.watchThread(requestId, onMessage, onUpdated, onConnection)
}
