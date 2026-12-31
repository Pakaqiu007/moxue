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
    /** A single synthetic request. No model discovery, retries, user material or fallback. */
    @Test fun scanOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveScan")=="true")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName=="org.moxue.notes.dev")
        val cfg=profileFor("DeepSeek")
        val bitmap=android.graphics.Bitmap.createBitmap(960,480,android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        val canvas=android.graphics.Canvas(bitmap)
        val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=48f }
        canvas.drawText("电功率等于电压乘电流",60f,100f,pen)
        canvas.drawText("欧姆定律：电流等于电压除以电阻",60f,220f,pen)
        canvas.drawText("电阻单位是欧姆",60f,340f,pen)
        val jpeg=bitmap.forChat()
        val targets=locateTargets(jpeg)
        check(targets.isNotEmpty())
        LocalServerSocket("moxue.test.deepseek").use { server ->
            server.accept().use { client ->
                check(client.peerCredentials.uid in listOf(0,2000))
                client.soTimeout=8000
                cfg.put("key",JSONObject(client.inputStream.bufferedReader().readLine()).getString("key"))
            }
        }
        val started=android.os.SystemClock.elapsedRealtime()
        val boxes=try {
            kotlinx.coroutines.runBlocking {
                scanCovers(RemoteTeacher(cfg,InkVault(ctx)),jpeg,java.util.concurrent.atomic.AtomicBoolean(),15000L,targets)
            }
        } catch(e:ModelFailure) { error(e.reason) }
        finally { cfg.remove("key") }
        val frame=android.graphics.RectF(0f,0f,1f,1f)
        val covers=StudyCrop(NotebookPage(),false,frame,frame).boxes(boxes,"ink")
        check(covers.any { b -> targets.any { it.rect.contains(b.x+b.width/2,b.y+b.height/2) } })
        InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply {
            putString("stream","scan count="+covers.size+" ms="+(android.os.SystemClock.elapsedRealtime()-started))
        })
    }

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
