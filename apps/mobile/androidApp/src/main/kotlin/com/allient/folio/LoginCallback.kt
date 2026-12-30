package com.allient.folio

import android.net.Uri
import android.os.SystemClock
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only a matching OAuth return completes an attempt. Never log requests or echo query parameters. */
internal class LoginCallback(private val state: String, private val existing: String) {
    private var rejected = false
    class Result(val client: String, val code: String)

    suspend fun await(server: ServerSocket, timeoutMs: Long = 300_000): Result {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            currentCoroutineContext().ensureActive()
            val remaining = end - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw ModelFailure(
                if (rejected) "未收到本次登录的有效回调。请关闭旧授权页，从墨学重新登录。"
                else "未收到浏览器回调，等待已超时。请关闭旧授权页，用同一设备重新登录。"
            )
            server.soTimeout = minOf(remaining, 500L).toInt()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                // A browser can preconnect or close the connection without sending a request.
                val request = try { readRequest(it, end) } catch (_: IOException) { null }
                if (request != null) {
                    currentCoroutineContext().ensureActive()
                    handle(it, request)?.let { result -> return result }
                }
            }
        }
    }

    private fun readRequest(socket: Socket, deadline: Long): String? {
        val end = minOf(deadline, SystemClock.elapsedRealtime() + 1500L)
        val input = socket.getInputStream().buffered()
        val first = StringBuilder()
        var firstLine = true
        var empty = true
        socket.soTimeout = (end - SystemClock.elapsedRealtime()).coerceIn(1L, 900L).toInt()
        repeat(32768) {
            if (SystemClock.elapsedRealtime() >= end) return null
            when (val ch = input.read()) {
                -1 -> return null
                13 -> Unit
                10 -> {
                    if (empty) return first.toString()
                    firstLine = false
                    empty = true
                }
                else -> {
                    if (firstLine) first.append(ch.toChar())
                    empty = false
                }
            }
        }
        return null
    }

    private fun reply(socket: Socket, status: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        try {
            socket.getOutputStream().apply { write(headers.toByteArray()); write(bytes); flush() }
        } catch (_: IOException) { /* A closed browser tab does not invalidate a verified callback. */ }
    }

    private fun handle(socket: Socket, line: String): Result? {
        val path = line.split(' ', limit = 3)
        if (path.size != 3 || path[0] != "GET" || !path[1].startsWith("/auth/callback?")) {
            reply(socket, "404 Not Found", "此地址仅用于墨学登录。")
            return null
        }
        val uri = Uri.parse("http://127.0.0.1" + path[1])
        if (uri.getQueryParameters("state") != listOf(state)) {
            rejected = true
            reply(socket, "400 Bad Request", "此授权页与当前登录不匹配。请关闭此页，使用最新打开的授权页。")
            return null
        }
        val errors = uri.getQueryParameters("error")
        if (errors.isNotEmpty()) {
            val reason = if (errors.singleOrNull() == "access_denied") "未同意授权或账号未获准使用套餐。"
                else "OpenAI 未完成授权，请从墨学重新登录。"
            reply(socket, "200 OK", reason + "请切回墨学。")
            throw ModelFailure(reason)
        }
        val clients = uri.getQueryParameters("client_id")
        val client = if (clients.isEmpty()) existing else clients.singleOrNull().orEmpty()
        val code = uri.getQueryParameters("code").singleOrNull()
        if (client.isBlank() || client == "dynamic_agent_client" ||
            (existing.isNotEmpty() && existing != client) || code.isNullOrBlank()) {
            reply(socket, "400 Bad Request", "授权结果不完整或账号不匹配。请切回墨学重试。")
            throw ModelFailure("授权结果不完整或账号不匹配，请重新登录。")
        }
        reply(socket, "200 OK", "墨学已收到授权回调。请切回墨学查看验证结果，选择模型并保存。")
        return Result(client, code)
    }
}
