package com.nhom8.cineplex.data

import com.nhom8.cineplex.BuildConfig
import io.socket.client.IO
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.net.URI

private val supportSocketJson = Json { ignoreUnknownKeys = true }

@Serializable
data class SupportSocketMessageEvent(
    val requestId: String,
    val status: String,
    val adminQueue: Boolean = false,
    val assigneeId: String? = null,
    val updatedAt: String = "",
    val message: OpsSupportMessage,
)

@Serializable
data class SupportSocketUpdateEvent(
    val requestId: String,
    val type: String = "",
    val status: String = "",
    val adminQueue: Boolean = false,
    val assigneeId: String? = null,
    val updatedAt: String = "",
    val reason: String = "",
)

class SupportSocketClient(private val account: ApiAccountRepository) {
    suspend fun watchInbox(
        onUpdated: () -> Unit,
        onConnection: (Boolean) -> Unit,
    ): Closeable {
        val token = account.socketToken()
        val options = IO.Options().apply {
            auth = mapOf("token" to token)
            path = "/socket.io/"
            reconnection = true
            reconnectionDelay = 2000
            reconnectionDelayMax = 10000
        }
        val socket = IO.socket(URI(BuildConfig.API_BASE_URL).resolve("/support"), options)
        socket.on("connect") {
            onConnection(true)
            onUpdated()
        }
        socket.on("disconnect") { onConnection(false) }
        socket.on("connect_error") { onConnection(false) }
        socket.on("SUPPORT_MESSAGE") { onUpdated() }
        socket.on("SUPPORT_UPDATED") { onUpdated() }
        socket.connect()
        return Closeable {
            socket.off()
            socket.disconnect()
            socket.close()
        }
    }

    suspend fun watchThread(
        requestId: String,
        onMessage: (SupportSocketMessageEvent) -> Unit,
        onUpdated: (SupportSocketUpdateEvent?) -> Unit,
        onConnection: (Boolean) -> Unit,
    ): Closeable {
        val token = account.socketToken()
        val options = IO.Options().apply {
            auth = mapOf("token" to token)
            path = "/socket.io/"
            reconnection = true
            reconnectionDelay = 2000
            reconnectionDelayMax = 10000
        }
        val socket = IO.socket(URI(BuildConfig.API_BASE_URL).resolve("/support"), options)
        socket.on("connect") {
            socket.emit("JOIN_SUPPORT", requestId)
            onConnection(true)
            onUpdated(null)
        }
        socket.on("disconnect") { onConnection(false) }
        socket.on("connect_error") { onConnection(false) }
        socket.on("SUPPORT_MESSAGE") { args ->
            val raw = args.firstOrNull()?.toString() ?: return@on
            val parsed = runCatching {
                supportSocketJson.decodeFromString<SupportSocketMessageEvent>(raw)
            }.getOrNull() ?: return@on
            if (parsed.requestId == requestId) onMessage(parsed)
        }
        socket.on("SUPPORT_UPDATED") { args ->
            val raw = args.firstOrNull()?.toString()
            val parsed = raw?.let {
                runCatching { supportSocketJson.decodeFromString<SupportSocketUpdateEvent>(it) }.getOrNull()
            }
            if (parsed == null || parsed.requestId == requestId) onUpdated(parsed)
        }
        socket.connect()
        return Closeable {
            runCatching { socket.emit("LEAVE_SUPPORT", requestId) }
            socket.off()
            socket.disconnect()
            socket.close()
        }
    }
}
