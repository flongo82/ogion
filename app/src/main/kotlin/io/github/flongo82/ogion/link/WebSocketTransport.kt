package io.github.flongo82.ogion.link

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/** A WebSocket, reduced to what the adapters need: tests use a fake one. */
interface WebSocketTransport {
    /** Opens the connection: messages reach [listener], from another thread. */
    fun open(url: String, listener: Listener): Connection

    interface Connection {
        fun send(text: String): Boolean
        fun send(bytes: ByteArray): Boolean
        fun close()
    }

    interface Listener {
        fun onMessage(text: String)
        fun onClosed(reason: String)
        fun onFailure(error: Throwable)
    }
}

/**
 * The real WebSocket, with OkHttp. No read timeout: while one speaks HA can stay silent for a
 * long time (with the default 10 seconds the connection dropped mid-phrase); [AssistLink]
 * decides the maximum wait, and the pings tell whether HA is still there.
 */
class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build(),
) : WebSocketTransport {
    override fun open(url: String, listener: WebSocketTransport.Listener): WebSocketTransport.Connection {
        val socket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) = listener.onMessage(text)

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(NORMAL, null)
                    listener.onClosed("closed by Home Assistant ($code $reason)")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
                    listener.onClosed("closed ($code $reason)")

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = listener.onFailure(t)
            },
        )
        return object : WebSocketTransport.Connection {
            override fun send(text: String) = socket.send(text)
            override fun send(bytes: ByteArray) = socket.send(bytes.toByteString())
            override fun close() {
                socket.close(NORMAL, null)
            }
        }
    }

    private companion object {
        const val NORMAL = 1000
    }
}
