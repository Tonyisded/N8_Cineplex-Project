package com.nhom8.cineplex.data

import com.nhom8.cineplex.model.*
import java.util.Locale

/** Mock credentials live only in this process; no disk, saved state or logging. */
class MockAccountRepository {
    private class Account(
        val name: String,
        val email: String,
        val password: String,
        val role: Role,
        val verified: Boolean = true,
        var birthDate: String? = null,
        var cccdVerifiedAt: String? = null,
        var cccdKey: String? = null,
    )
    private val accounts = mutableListOf(
        Account("Khách hàng", "user@cineplex.test", "123456", Role.CUSTOMER, true, "1996-01-01", "2026-01-01T00:00:00Z", "fixture-adult"),
        Account("Khách cũ", "legacy@cineplex.test", "123456", Role.CUSTOMER, true, null, null, null),
        Account("Khách 16 tuổi", "teen@cineplex.test", "123456", Role.CUSTOMER, true, "2010-01-01", "2026-01-01T00:00:00Z", "fixture-teen"),
        Account("Nhân viên", "staff@cineplex.test", "123456", Role.STAFF, true, null, null, null),
        Account("Quản trị viên", "admin@cineplex.test", "123456", Role.ADMIN, true, null, null, null),
    )
    fun normalizeEmail(value: String) = value.trim().lowercase(Locale.ROOT)
    fun validate(form: AuthForm, signup: Boolean): Map<String, String> = buildMap {
        if (signup && form.name.isBlank()) put("name", "Vui lòng nhập họ và tên.")
        if (form.email.isBlank()) put("email", "Vui lòng nhập email.")
        else if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(form.email.trim()))
            put("email", "Email chưa đúng định dạng. Hãy nhập dạng ten@mien.com.")
        else if (signup && accounts.any { it.email == normalizeEmail(form.email) })
            put("email", "Email đã được đăng ký. Hãy đăng nhập hoặc dùng email khác.")
        if (form.password.isEmpty()) put("password", "Vui lòng nhập mật khẩu.")
        else if (signup && form.password.codePointCount(0, form.password.length) < 8)
            put("password", "Mật khẩu phải có ít nhất 8 ký tự.")
        if (signup) {
            if (form.confirm.isEmpty()) put("confirm", "Vui lòng xác nhận mật khẩu.")
            else if (form.confirm != form.password) put("confirm", "Xác nhận mật khẩu không khớp. Vui lòng nhập lại.")
            if (!form.consent) put("consent", "Vui lòng đồng ý với điều khoản và chính sách bảo mật.")
        }
    }
    private fun toSession(account: Account): Session {
        val dob = if (account.role == Role.CUSTOMER) account.birthDate else null
        val cccdAt = if (account.role == Role.CUSTOMER) account.cccdVerifiedAt else null
        val age = if (dob != null && cccdAt != null) CitizenIdAge.ageOnDate(dob, vietnamDate()) else null
        return Session(
            name = account.name,
            role = account.role,
            email = account.email,
            emailVerifiedAt = if (account.verified) "2026-01-01T00:00:00Z" else null,
            birthDate = dob,
            cccdVerifiedAt = cccdAt,
            age = age,
        )
    }
    fun login(form: AuthForm, staff: Boolean): LoginResult {
        val account = accounts.find { it.email == normalizeEmail(form.email) && it.password == form.password }
            ?: return LoginResult.InvalidCredentials
        if (staff && account.role == Role.CUSTOMER) return LoginResult.Forbidden
        if (!staff && account.role != Role.CUSTOMER) return LoginResult.StaffRequired
        return LoginResult.Success(toSession(account))
    }
    fun register(form: AuthForm, cccd: CccdPayload? = null): Map<String, String> {
        val errors = validate(form, true)
        if (errors.isEmpty()) {
            if (cccd != null && accounts.any { it.cccdKey == cccd.verificationToken }) {
                throw ApiFailure("CCCD_ALREADY_USED", "Thẻ CCCD này đã được liên kết với một tài khoản khác.")
            }
            accounts.add(
                Account(
                    form.name.trim(),
                    normalizeEmail(form.email),
                    form.password,
                    Role.CUSTOMER,
                    false,
                    birthDate = cccd?.birthDateIso,
                    cccdVerifiedAt = if (cccd != null) "2026-01-01T00:00:00Z" else null,
                    cccdKey = cccd?.verificationToken,
                )
            )
        }
        return errors
    }
    fun verifyCccd(email: String, cccd: CccdPayload): Session {
        val account = accounts.find { it.email == normalizeEmail(email) }
            ?: throw ApiFailure("ACCOUNT_UNAVAILABLE", "Không tìm thấy tài khoản.")
        if (account.role != Role.CUSTOMER) throw ApiFailure("ROLE_FORBIDDEN", "Tài khoản nhân viên không cần xác thực CCCD.")
        if (account.cccdVerifiedAt != null) throw ApiFailure("CCCD_ALREADY_VERIFIED", "Tài khoản này đã xác thực độ tuổi bằng CCCD.")
        if (accounts.any { it !== account && it.cccdKey == cccd.verificationToken }) {
            throw ApiFailure("CCCD_ALREADY_USED", "Thẻ CCCD này đã được liên kết với một tài khoản khác.")
        }
        account.birthDate = cccd.birthDateIso
        account.cccdVerifiedAt = "2026-01-01T00:00:00Z"
        account.cccdKey = cccd.verificationToken
        return toSession(account)
    }
    companion object { val process = MockAccountRepository() }
}
