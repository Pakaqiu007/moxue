package com.allient.folio

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Isolated loopback fixtures only. No real identity, browser account, or token request. */
class LoginCallbackTest {
    private val ip = InetAddress.getByName("127.0.0.1")
    private fun server() = ServerSocket(0, 8, ip)
    private fun ServerSocket.get(path:String):String = Socket(ip, localPort).use {
        it.soTimeout = 3500
        it.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
        it.getInputStream().bufferedReader().readText()
    }

    @Test fun idlePreconnectAndStaleTabsDoNotEndLogin() = runBlocking {
        server().use { s ->
            val result = async(Dispatchers.IO) { LoginCallback("current","").await(s,7000) }
            Socket(ip,s.localPort).use {
                assertTrue(s.get("/favicon.ico").contains("404 Not Found"))
            }
            assertTrue(s.get("/auth/callback?state=old&error=access_denied").contains("400 Bad Request"))
            assertTrue(s.get("/auth/callback?state=current&state=current&code=fake").contains("400 Bad Request"))
            val page = s.get("/auth/callback?state=current&code=fixture&client_id=test-client")
            assertTrue(page.contains("收到授权回调"))
            assertTrue(page.contains("no-store"))
            assertFalse(page.contains("fixture"))
            assertEquals("test-client",result.await().client)
            assertEquals("fixture",result.await().code)
        }
    }

    @Test fun reauthorizationRetainsClient() = runBlocking {
        server().use { s ->
            val result = async(Dispatchers.IO) { LoginCallback("current","test-client").await(s,4000) }
            assertTrue(s.get("/auth/callback?state=current&code=fixture").contains("200 OK"))
            assertEquals("test-client",result.await().client)
        }
    }

    @Test fun refusalOrIncompleteOrWrongAccountNeverCompletes() = runBlocking {
        for ((account, query) in listOf("" to "error=access_denied","" to "code=fixture",
            "saved" to "code=fixture&client_id=different", "saved" to "code=a&code=b")) {
            server().use { s ->
                val result = async(Dispatchers.IO) { runCatching { LoginCallback("current",account).await(s,4000) } }
                val page = s.get("/auth/callback?state=current&"+query)
                assertFalse(page.contains("收到授权回调"))
                val reason = (result.await().exceptionOrNull() as ModelFailure).reason
                assertTrue(reason.contains(if (query.startsWith("error")) "未同意" else "不完整"))
            }
        }
    }

    @Test fun timeoutIsActionable() = runBlocking {
        server().use { s ->
            val error = runCatching { LoginCallback("current","").await(s,80) }.exceptionOrNull()
            assertTrue((error as ModelFailure).reason.contains("超时"))
        }
    }

    @Test fun cancelClosesListener() = runBlocking {
        val s = server()
        val job = launch(Dispatchers.IO, start=CoroutineStart.ATOMIC) {
            s.use { LoginCallback("current","").await(it, 5000) }
        }
        delay(50)
        withTimeout(2500) { job.cancelAndJoin() }
        assertTrue(s.isClosed)
    }
}
