package com.allient.folio

import android.net.LocalServerSocket
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assume.assumeTrue
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID
import java.io.File

/** Explicitly opted-in live test. The credential goes through an adb-forwarded test-only
 * socket, never a Gradle property, intent extra, file, shell argument or log. */
@RunWith(AndroidJUnit4::class)
class DeepSeekDeviceTest {
    @Test fun live(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveDeepSeek")=="true")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val vault=InkVault(ctx)
        val id="test-"+UUID.randomUUID()
        val temporary=profileFor("DeepSeek")
        try {
            val data=LocalServerSocket("moxue.test.deepseek").use { server->
                server.accept().use { client->
                    check(client.peerCredentials.uid in listOf(0,2000))
                    client.soTimeout=8000
                    JSONObject(client.inputStream.bufferedReader().readLine())
                }
            }
            temporary.put("key",data.getString("key"))
            vault.write(id,temporary)
            val api=RemoteTeacher(vault.read(id),vault)
            check(api.models().any { it.getString("model")=="deepseek-flash" })
            val answer=StringBuilder()
            var n=0
            val messages=JSONArray().put(jo("role" to "user","content" to "请简短解释极坐标曲线 r=1+cosθ 怎么画，配一个能调参数的动态图。"))
            val packet=jo("system" to data.getString("system"),"messages" to messages)
            api.stream(packet){answer.append(it);n++}
            check(n>1&&answer.contains("polar"))
            messages.put(jo("role" to "assistant","content" to answer.toString()))
            messages.put(jo("role" to "user","content" to "请把上图改为玫瑰线，调慢一半。用 patch，简短回答。"))
            val follow=StringBuilder()
            api.stream(packet){follow.append(it)}
            check(follow.contains("patch"))
            File(ctx.cacheDir,"deepseek-test.json").writeText(jo("first" to answer.toString(),"next" to follow.toString(),"chunks" to n).toString())
        }finally{
            vault.write(id,JSONObject())
        }
    }
}
