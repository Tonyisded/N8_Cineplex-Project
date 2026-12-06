package com.nhom8.cineplex.data

import android.content.Context
import com.nhom8.cineplex.BuildConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import java.util.concurrent.TimeUnit

@Serializable
data class CccdSessionResponse(
    val sessionId: String,
    val purpose: String,
    val expiresInSeconds: Int,
    val chipChallenge: String,
    val livenessChallenges: List<String>,
)

@Serializable
data class CccdPrecheckResponse(
    val ok: Boolean,
    val sessionId: String,
    val chipChallenge: String,
    val livenessChallenges: List<String>,
)

@Serializable
data class CccdChipResponse(
    val ok: Boolean,
    val sessionId: String,
    val livenessChallenges: List<String>,
    val activeAuthVerified: Boolean = false,
)

@Serializable
data class CccdFaceResponse(
    val ok: Boolean,
    val cccdVerificationToken: String,
    val birthDate: String,
    val age: Int,
    val expiresInSeconds: Int,
)

private interface CccdRetrofitApi {
    @POST("auth/refresh")
    suspend fun refresh(@Body body: JsonObject): TokenResponse

    @POST("cccd/sessions")
    suspend fun createSession(
        @Header("Authorization") auth: String?,
        @Body body: JsonObject,
    ): CccdSessionResponse

    @POST("cccd/sessions/{id}/precheck")
    suspend fun precheck(
        @Path("id") id: String,
        @Header("Authorization") auth: String?,
        @Body body: JsonObject,
    ): CccdPrecheckResponse

    @POST("cccd/sessions/{id}/chip")
    suspend fun verifyChip(
        @Path("id") id: String,
        @Header("Authorization") auth: String?,
        @Body body: JsonObject,
    ): CccdChipResponse

    @POST("cccd/sessions/{id}/face")
    suspend fun verifyFace(
        @Path("id") id: String,
        @Header("Authorization") auth: String?,
        @Body body: JsonObject,
    ): CccdFaceResponse
}

class CccdSessionClient(context: Context, private val purpose: String) {
    private val json = Json { ignoreUnknownKeys = true }
    private val vault = TokenVault(context.applicationContext)
    private val mutex = Mutex()
    private var accessToken: String? = null

    private val api: CccdRetrofitApi = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(
            cineplexHttpClient().newBuilder()
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(35, TimeUnit.SECONDS)
                .build()
        )
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(CccdRetrofitApi::class.java)

    private suspend fun authHeader(forceRefresh: Boolean = false): String? {
        if (purpose != "PROFILE_VERIFY") return null
        return mutex.withLock {
            if (forceRefresh || accessToken == null) {
                val refresh = vault.read()
                    ?: throw ApiFailure("SESSION_REVOKED", "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.")
                val res = api.refresh(buildJsonObject { put("refreshToken", refresh) })
                accessToken = res.accessToken
            }
            "Bearer ${accessToken!!}"
        }
    }

    private suspend fun <T> execute(block: suspend (String?) -> T): T {
        return try {
            val header = authHeader(false)
            try {
                block(header)
            } catch (e: HttpException) {
                if (e.code() == 401 && purpose == "PROFILE_VERIFY") {
                    block(authHeader(true))
                } else {
                    throw e
                }
            }
        } catch (e: ApiFailure) {
            throw e
        } catch (e: HttpException) {
            val raw = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            val obj = runCatching { json.parseToJsonElement(raw ?: "{}").jsonObject }.getOrNull()
            val code = obj?.get("code")?.jsonPrimitive?.contentOrNull ?: "HTTP_${e.code()}"
            val msg = obj?.get("message")?.let {
                if (it is JsonPrimitive) it.content else null
            } ?: "Không thể xác thực lúc này (${e.code()})."
            throw ApiFailure(code, msg)
        } catch (_: java.io.IOException) {
            throw ApiFailure("NETWORK_ERROR", "Không kết nối được máy chủ. Vui lòng kiểm tra mạng rồi thử lại.")
        }
    }

    suspend fun createSession(): CccdSessionResponse = execute { auth ->
        api.createSession(auth, buildJsonObject { put("purpose", purpose) })
    }

    suspend fun precheck(
        sessionId: String,
        id12: String,
        birthDate: String,
        expiryDate: String,
        sex: String,
    ): CccdPrecheckResponse = execute { auth ->
        api.precheck(
            sessionId,
            auth,
            buildJsonObject {
                put("id12", id12)
                put("birthDate", birthDate)
                put("expiryDate", expiryDate)
                put("sex", sex)
            },
        )
    }

    suspend fun verifyChip(
        sessionId: String,
        dg1Base64: String,
        dg2Base64: String,
        sodBase64: String,
        dg13Base64: String?,
        dg15Base64: String?,
        aaSignatureBase64: String?,
        frontFaceCropBase64: String,
    ): CccdChipResponse = execute { auth ->
        api.verifyChip(
            sessionId,
            auth,
            buildJsonObject {
                put("dg1", dg1Base64)
                put("dg2", dg2Base64)
                put("sod", sodBase64)
                if (!dg13Base64.isNullOrBlank()) put("dg13", dg13Base64)
                if (!dg15Base64.isNullOrBlank()) put("dg15", dg15Base64)
                if (!aaSignatureBase64.isNullOrBlank()) put("aaSignature", aaSignatureBase64)
                put("frontFaceCrop", frontFaceCropBase64)
            },
        )
    }

    suspend fun verifyFace(
        sessionId: String,
        selfieBase64: String,
        challengeFrameBase64: String,
    ): CccdFaceResponse = execute { auth ->
        api.verifyFace(
            sessionId,
            auth,
            buildJsonObject {
                put("selfie", selfieBase64)
                put("challengeFrame", challengeFrameBase64)
            },
        )
    }
}
