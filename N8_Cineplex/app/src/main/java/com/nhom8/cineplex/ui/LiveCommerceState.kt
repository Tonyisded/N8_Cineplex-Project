package com.nhom8.cineplex.ui

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nhom8.cineplex.data.*
import kotlinx.coroutines.*

enum class LiveCommerceStep { COMBOS, CHECKOUT }

class LiveCommerceState(private val repo: CommerceBackend, val transactions: TicketsState? = null) : ViewModel() {
    var items by mutableStateOf<List<ServerCombo>>(emptyList()); private set
    var vouchers by mutableStateOf<List<ServerVoucher>>(emptyList()); private set
    val cart = mutableStateMapOf<String,Int>()
    var selected by mutableStateOf<String?>(null); private set
    var quantity by mutableStateOf(0); private set
    var promo by mutableStateOf(""); private set
    var quote by mutableStateOf<ServerQuote?>(null); private set
    var busy by mutableStateOf(false); private set
    var confirmed by mutableStateOf(false); private set
    var unknown by mutableStateOf(false); private set
    var message by mutableStateOf(""); private set
    var step by mutableStateOf(LiveCommerceStep.COMBOS); private set
    var seatSubtotal by mutableStateOf(0L); private set
    val chosen get() = items.firstOrNull { it.id == selected }
    val comboSubtotal get() = cart.entries.sumOf { (id,n) -> (items.firstOrNull { it.id==id }?.price?.toLong() ?: 0L)*n }
    val estimatedSubtotal get() = seatSubtotal + comboSubtotal
    private var orderId = ""
    private var expiresAt = ""
    private var generation = 0
    private var job: Job? = null

    fun clear() {
        generation++; job?.cancel(); orderId = ""; expiresAt = ""; quote = null
        cart.clear(); items = emptyList(); vouchers = emptyList(); selected = null; quantity = 0
        promo = ""; confirmed = false; unknown = false; busy = false; message = ""
        step = LiveCommerceStep.COMBOS; seatSubtotal = 0
    }
    fun bind(order: HoldOrder?) {
        if (order == null || order.id == orderId) return
        clear(); orderId = order.id; expiresAt = order.expiresAt
        selected = order.comboId; quantity = order.comboQuantity
        if(order.comboItems.isNotEmpty())order.comboItems.forEach {cart[it.id]=it.quantity} else order.comboId?.let {cart[it]=order.comboQuantity}
        selected=cart.keys.firstOrNull();quantity=cart[selected]?:0
        // totalAmount may already contain a combo; seat snapshots do not.
        seatSubtotal = order.seats.sumOf { it.price.toLong() }
        load()
    }
    fun load() {
        if (busy) return
        val version = generation
        busy = true; message = ""
        job = viewModelScope.launch {
            try {
                val rows = repo.combos(); val b = repo.vouchers()
                if (version == generation) { items = rows; vouchers = b }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (version == generation) message = e.message ?: "Không tải được danh mục. Vui lòng thử lại."
            } finally { if (version == generation) busy = false }
        }
    }
    suspend fun refreshCombos() {
        if (orderId.isEmpty() || busy || unknown || confirmed || step != LiveCommerceStep.COMBOS) return
        val version = generation
        try {
            val rows = repo.combos()
            if (version == generation && !busy && !confirmed && step == LiveCommerceStep.COMBOS)
                items = rows
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last catalog. Checkout still verifies prices and availability on the server.
        }
    }
    private fun changed() { quote = null; confirmed = false; message = "" }
    fun select(id: String?) {
        if (busy || unknown) return
        if (id != null && items.none { it.id == id && it.status == "AVAILABLE" }) return
        cart.clear();if(id!=null)cart[id]=1; selected = id; quantity = if (id == null) 0 else 1; changed()
    }
    fun quantity(n: Int) { selected?.let { setQuantity(it,n) } }
    fun adjust(id:String,delta:Int) {val current=cart[id]?:0;if(delta>0 && current==Int.MAX_VALUE)return;setQuantity(id,current+delta)}
    private fun setQuantity(id:String,n:Int) {
        if(busy||unknown)return
        val item=items.firstOrNull {it.id==id}?:return
        if(n>(cart[id]?:0) && item.status!="AVAILABLE")return
        val next=cart.toMutableMap();if(n<=0)next.remove(id) else next[id]=n
        val total=next.entries.fold(java.math.BigInteger.valueOf(seatSubtotal)){sum,(key,count)->sum+java.math.BigInteger(items.first {it.id==key}.price)*java.math.BigInteger.valueOf(count.toLong())}
        if(total>java.math.BigInteger("99999999999999")){message="Giỏ bắp nước vượt giới hạn số tiền giao dịch.";return}
        cart.clear();cart.putAll(next);selected=cart.keys.firstOrNull();quantity=cart[selected]?:0;changed()
    }
    fun promotion(value: String) {
        if (busy || unknown) return
        if (value.isNotEmpty() && vouchers.none { it.code == value }) return
        promo = value; changed()
    }
    fun continueToCheckout() {
        if (busy || unknown || cart.keys.any { id->items.none {it.id==id && it.status=="AVAILABLE"} }) return
        step = LiveCommerceStep.CHECKOUT
        confirmed = false
        price()
    }
    fun backToCombos(): Boolean {
        if (step != LiveCommerceStep.CHECKOUT || busy || unknown || (confirmed && transactions != null)) return false
        step = LiveCommerceStep.COMBOS
        return true
    }
    fun price() {
        if (busy || unknown) return
        val version = generation
        val input = if(cart.size<=1) QuoteBody(selected,quantity,promo) else QuoteBody(voucher_code=promo,combo_items=cart.entries.sortedBy{it.key}.map{ComboItemBody(it.key,it.value)})
        busy = true; message = ""; quote = null
        job = viewModelScope.launch {
            try {
                val q = repo.quote(orderId, input)
                if (version == generation) {
                    check(q.expiresAt == expiresAt) { "Báo giá không khớp thời hạn giữ ghế. Vui lòng kiểm tra lại đơn." }
                    quote = q
                    if (promo.isNotBlank() && q.promotionCode.isBlank()) {
                        promo = ""; message = "Voucher chưa đủ điều kiện; đơn chưa được giảm giá."
                    }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (version == generation) message = e.message ?: "Không cập nhật được giá. Vui lòng thử lại."
            } finally { if (version == generation) busy = false }
        }
    }
    fun confirm(seats: SeatSelectionViewModel) {
        val q = quote ?: return
        if (busy || confirmed) return
        val version = generation
        busy = true; message = ""
        job = viewModelScope.launch {
            try {
                val result = repo.checkout(orderId, q.quoteToken)
                check(result.item.id == orderId && result.item.status == "PENDING_PAYMENT")
                if (version == generation) {
                    val order = result.item
                    check(order.expiresAt == expiresAt && order.subtotal == q.subtotal &&
                        order.discount == q.discount && order.totalAmount == q.totalAmount &&
                        order.bankAmount == q.bankAmount)
                    confirmed = true; unknown = false; seats.refresh(); wallet()
                    transactions?.openPayment(orderId, expiresAt, q.bankAmount)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (version == generation) {
                    if (e is ApiFailure && e.code !in setOf("NETWORK_ERROR", "HTTP_502", "HTTP_503", "HTTP_504")) {
                        unknown = false; quote = null; message = e.message ?: "Hãy cập nhật lại giá."
                    } else {
                        unknown = true; message = "Chưa xác định kết quả. Kiểm tra lại cùng đơn, không tạo đơn mới."
                    }
                    seats.refresh()
                }
            } finally { if (version == generation) busy = false }
        }
    }
    fun wallet() {
        val version = generation
        viewModelScope.launch {
            try {
                val b = repo.vouchers()
                if (version == generation) vouchers = b
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (version == generation) message = "Chưa tải được voucher. Vui lòng thử lại."
            }
        }
    }
}
