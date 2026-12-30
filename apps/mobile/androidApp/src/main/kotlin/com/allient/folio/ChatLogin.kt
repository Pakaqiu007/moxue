package com.allient.folio

import android.net.Uri
import android.util.Base64
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Public client. The classroom receives neither codes nor credentials. */
internal class ChatLogin(private val vault:InkVault){
    private val issuer="https://auth.openai.com"
    private val entry="dynamic_agent_client"
    private val endpoint="$issuer/api/accounts/oauth"
    private val flags=Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE
    private fun b64(bytes:ByteArray)=Base64.encodeToString(bytes,flags)
    private fun random()=b64(ByteArray(36).also { SecureRandom().nextBytes(it) })
    private fun form(args:Map<String,String>)=args.entries.joinToString("&"){it.key+"="+URLEncoder.encode(it.value,"UTF-8")}
    private fun exchange(args:Map<String,String>)=connect("$endpoint/token",body=form(args+("resource" to publicBase)),form=true).result()
    private fun verify(jwt:String,client:String,nonce:String?):JSONObject {
        val parts=jwt.split('.')
        require(parts.size==3)
        fun decode(s:String)=Base64.decode(s,flags)
        val header=JSONObject(String(decode(parts[0]),Charsets.UTF_8))
        require(header.getString("alg")=="RS256")
        val kid=header.getString("kid")
        val jwk=connect("$issuer/.well-known/jwks.json").result().getJSONArray("keys").items().first{
            it.optString("kid")==kid&&it.optString("kty")=="RSA"&&it.optString("use","sig")=="sig"
        }
        val spec=RSAPublicKeySpec(BigInteger(1,decode(jwk.getString("n"))),BigInteger(1,decode(jwk.getString("e"))))
        val sig=Signature.getInstance("SHA256withRSA")
        sig.initVerify(KeyFactory.getInstance("RSA").generatePublic(spec))
        sig.update((parts[0]+"."+parts[1]).toByteArray())
        require(sig.verify(decode(parts[2])))
        val claims=JSONObject(String(decode(parts[1]),Charsets.UTF_8))
        val aud=claims.optJSONArray("aud")
        require(claims.getString("iss")==issuer&&claims.getLong("exp")>System.currentTimeMillis()/1000)
        require(if(aud==null) claims.getString("aud")==client else (0 until aud.length()).any{aud.getString(it)==client} && (aud.length()==1||claims.optString("azp")==client))
        require(claims.optString("azp",client)==client)
        if(nonce!=null)require(claims.getString("nonce")==nonce)
        require(claims.getString("sub").isNotEmpty())
        return claims
    }
    private fun store(id:String,record:JSONObject){
        val permissions=record.getString("scope").split(" ")
        if(!permissions.containsAll(listOf("chatgpt.tokens.use.direct","resource.invoke")))throw ModelFailure("本次授权未开放订阅推理")
        require(record.getString("access_token").isNotBlank()&&record.getString("token_type").equals("bearer",true))
        record.put("expires_at",System.currentTimeMillis()/1000+record.getLong("expires_in"))
        vault.write("session-$id",record)
    }
    suspend fun login(existing:String,progress:suspend (String)->Unit,open:suspend (Uri)->Unit):String{
        progress("正在准备本机授权回调…")
        val host=vault.read("host").optString("id").ifEmpty { "urn:uuid:"+UUID.randomUUID().toString() }
        vault.write("host",jo("id" to host))
        val state=random();val nonce=random();val verifier=random()
        val attempt=ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).use { server->
            val redirect="http://127.0.0.1:"+server.localPort+"/auth/callback"
            val params=mutableMapOf("client_id" to existing.ifBlank{entry},"ext_agent_host_id" to host,"response_type" to "code",
                "redirect_uri" to redirect,"scope" to "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
                "resource" to publicBase,"state" to state,"nonce" to nonce,"code_challenge_method" to "S256",
                "code_challenge" to b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
            if(existing.isEmpty())params["agent_name_hint"]="墨学"
            progress("正在等待浏览器返回授权结果，最多等 5 分钟。请在本机最新打开的授权页确认，完成后切回墨学。")
            open(Uri.parse("$issuer/api/accounts/authorize?"+form(params)))
            val result=LoginCallback(state,existing).await(server)
            Triple(result.client,result.code,redirect)
        }
        val (id,code,uri)=attempt
        progress("已收到浏览器回调，正在向 OpenAI 换取登录凭据…")
        val data=try {
            exchange(mapOf("client_id" to id,"code" to code,"grant_type" to "authorization_code","code_verifier" to verifier,"redirect_uri" to uri))
        } catch(e:java.io.IOException){
            throw ModelFailure("已收到回调，但凭据交换失败。请检查网络并重新登录。")
        }
        progress("正在验证 ChatGPT 身份与套餐权限…")
        val claims=try { verify(data.getString("id_token"),id,nonce) }
        catch(e:Exception){throw ModelFailure("身份验证失败，请检查设备时间及网络后重新登录。")}
        currentCoroutineContext().ensureActive()
        val old=vault.read("session-$id")
        if(old.has("sub"))require(old.getString("sub")==claims.getString("sub"))
        data.put("sub",claims.getString("sub")).put("email",claims.optString("email")).put("client_id",id)
        store(id,data)
        vault.write("accounts",vault.read("accounts").put(id,data.optString("email")))
        return id
    }
    fun token(id:String):String=synchronized(ChatLogin::class.java){
        val old=vault.read("session-$id")
        if(old.getLong("expires_at")<System.currentTimeMillis()/1000+90){
            val next=exchange(mapOf("grant_type" to "refresh_token","client_id" to id,"refresh_token" to old.getString("refresh_token")))
            if(next.has("id_token"))require(verify(next.getString("id_token"),id,null).getString("sub")==old.getString("sub"))
            for(field in listOf("access_token","expires_in"))require(next.has(field))
            for(field in listOf("access_token","refresh_token","expires_in","scope","id_token","token_type"))if(next.has(field))old.put(field,next.get(field))
            store(id,old)
        }
        old.getString("access_token")
    }
    fun logout(id:String){
        val record=vault.read("session-$id")
        if(record.has("refresh_token")){
            val http=connect("$endpoint/revoke",body=form(mapOf("client_id" to id,"token_type_hint" to "refresh_token","token" to record.getString("refresh_token"))),form=true)
            try{http.ok()}finally{http.disconnect()}
        }
        vault.write("session-$id",JSONObject())
        val accounts=vault.read("accounts");accounts.remove(id);vault.write("accounts",accounts)
    }
}
