package com.nhom8.cineplex.data

import com.nhom8.cineplex.model.*
import kotlinx.coroutines.delay
import java.util.Locale

class ApiFailure(val code: String, override val message: String, val fields: Map<String, String> = emptyMap(), val email: String? = null) : Exception(message)
data class RegistrationResult(val email: String, val emailSent: Boolean, val message: String)
interface AccountRepository {
    fun normalizeEmail(value: String) = value.trim().lowercase(Locale.ROOT)
    fun validate(form: AuthForm, signup: Boolean): Map<String, String>
    suspend fun register(form: AuthForm, cccd: CccdPayload? = null): RegistrationResult
    suspend fun login(form: AuthForm, staff: Boolean): LoginResult
    suspend fun restore(): Session? = null
    suspend fun me(): Session = throw ApiFailure("UNAVAILABLE", "Không đọc được profile.")
    suspend fun logout() {}
    suspend fun google(idToken: String): Session = throw ApiFailure("UNAVAILABLE", "Google Login chưa khả dụng.")
    suspend fun forgot(email: String): String = throw ApiFailure("UNAVAILABLE", "Chưa gửi được email.")
    suspend fun resend(email: String): String = throw ApiFailure("UNAVAILABLE", "Chưa gửi được email.")
    suspend fun edit(name: String): Session = throw ApiFailure("UNAVAILABLE", "Chưa cập nhật được profile.")
    suspend fun changePassword(current: String, replacement: String): String = throw ApiFailure("UNAVAILABLE", "Chưa đổi được mật khẩu.")
    suspend fun changeEmail(email: String, password: String?, idToken: String?): String = throw ApiFailure("UNAVAILABLE", "Chưa đổi được email.")
    suspend fun avatar(bytes: ByteArray, mime: String): Session = throw ApiFailure("UNAVAILABLE", "Chưa cập nhật được ảnh.")
    suspend fun deleteAvatar(): Session = throw ApiFailure("UNAVAILABLE", "Chưa xóa được ảnh.")
    suspend fun verifyCccd(cccd: CccdPayload): Session = throw ApiFailure("UNAVAILABLE", "Chưa xác thực được CCCD.")
}

/** Explicit test adapter. The application never selects it on network failure. */
class MockAccountAdapter(private val mock: MockAccountRepository) : AccountRepository {
    private var activeEmail: String? = null
    override fun validate(form: AuthForm, signup: Boolean) = mock.validate(form, signup)
    override suspend fun register(form: AuthForm, cccd: CccdPayload?): RegistrationResult {
        delay(900); val errors = mock.register(form, cccd)
        if (errors.isNotEmpty()) throw ApiFailure("VALIDATION_ERROR", "Dữ liệu không hợp lệ.", errors)
        return RegistrationResult(normalizeEmail(form.email), true, "Hãy kiểm tra email để xác thực.")
    }
    override suspend fun login(form: AuthForm, staff: Boolean): LoginResult {
        delay(900)
        val result = mock.login(form, staff)
        if (result is LoginResult.Success) activeEmail = result.session.email
        return result
    }
    override suspend fun verifyCccd(cccd: CccdPayload): Session {
        delay(300)
        val email = activeEmail ?: throw ApiFailure("AUTH_REQUIRED", "Vui lòng đăng nhập.")
        return mock.verifyCccd(email, cccd)
    }
}

fun validateAuth(form: AuthForm, signup: Boolean): Map<String, String> = buildMap {
    if (signup && (form.name.isBlank() || form.name.trim().length > 100)) put("name", "Họ tên phải có 1–100 ký tự.")
    if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(form.email.trim()) || form.email.trim().length > 254) put("email", "Email chưa đúng định dạng.")
    if (form.password.isEmpty() || form.password.length > 128 || (signup && form.password.length < 8)) put("password", if (signup) "Mật khẩu phải có 8–128 ký tự." else "Vui lòng nhập mật khẩu, tối đa 128 ký tự.")
    if (signup && form.confirm != form.password) put("confirm", "Xác nhận mật khẩu không khớp.")
    if (signup && !form.consent) put("consent", "Vui lòng đồng ý điều khoản và chính sách.")
}
