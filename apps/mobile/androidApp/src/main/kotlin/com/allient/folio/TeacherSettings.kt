package com.allient.folio

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun TeacherSettings(vault:InkVault,initial:JSONObject,close:()->Unit,saved:(JSONObject)->Unit){
    var source by remember { mutableStateOf(initial.optString("source","DeepSeek")) }
    val context=LocalContext.current
    Dialog(onDismissRequest=close,properties=DialogProperties(securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn)){
        Surface(Modifier.semantics { testTagsAsResourceId = true }, shape=MaterialTheme.shapes.extraLarge){
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("教学模型",fontSize=18.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    sources.forEach { name->FilterChip(source==name,{source=name},{Text(name,fontSize=12.sp)}) }
                }
                key(source){
                    val plan=source=="ChatGPT"
                    val scope=rememberCoroutineScope()
                    var cfg by remember { mutableStateOf(profileFor(source)) }
                    var status by remember { mutableStateOf("") }
                    var accounts by remember { mutableStateOf(JSONObject()) }
                    var options by remember { mutableStateOf(emptyList<JSONObject>()) }
                    var busy by remember { mutableStateOf(false) }
                    var loginJob by remember { mutableStateOf<Job?>(null) }
                    fun update(key:String,value:Any){cfg=JSONObject(cfg.toString()).put(key,value)}
                    fun task(block:suspend ()->Unit){
                        if(busy)return
                        busy=true;status="请稍候…"
                        scope.launch {
                            try{block();status=""}catch(e:CancellationException){throw e}
                            catch(e:Exception){status=(e as? ModelFailure)?.reason?:"操作失败，请检查网络、授权或服务配置"}
                            finally{busy=false;loginJob=null}
                        }
                    }
                    LaunchedEffect(source){
                        task {
                            val c=withContext(Dispatchers.IO){vault.read("profile-$source")}
                            if(c.has("source"))cfg=c
                            accounts=withContext(Dispatchers.IO){vault.read("accounts")}
                        }
                    }
                    suspend fun refresh(){
                        val copy=cfg
                        val list=withContext(Dispatchers.IO){RemoteTeacher(copy,vault).models()}
                        if(list.isEmpty())throw ModelFailure("当前账号没有可用模型")
                        options=list
                    }
                    if(plan){
                        Text("使用符合条件的 ChatGPT 方案。仅请求推理权限与登录身份，不读取聊天记录。",fontSize=12.sp)
                        if(status.isNotBlank())Text(status,fontSize=13.sp)
                        if(loginJob!=null)TextButton({
                            loginJob?.cancel()
                            status="已停止等待。请关闭旧授权页，再重新登录。"
                        }){Text("停止等待")}
                        accounts.keys().forEach { id->
                            TextButton(onClick={task {update("account",id);update("model","");options=emptyList();refresh()}},enabled=!busy){
                                Text(accounts.optString(id)+" · "+id.takeLast(6))
                            }
                        }
                        fun login(id:String)=task{
                            loginJob=currentCoroutineContext().job
                            val account=withContext(Dispatchers.IO){
                                ChatLogin(vault).login(id,{step->withContext(Dispatchers.Main){status=step}}){uri->
                                    withContext(Dispatchers.Main){
                                        context.startActivity(Intent(Intent.ACTION_VIEW,uri))
                                    }
                                }
                            }
                            loginJob=null
                            status="已登录，正在获取可用模型…"
                            update("account",account);update("model","");options=emptyList()
                            accounts=withContext(Dispatchers.IO){vault.read("accounts")}
                            try{refresh()}catch(e:CancellationException){throw e}
                            catch(e:Exception){throw ModelFailure("已登录，获取模型失败。请点「获取模型与能力」重试。")}
                        }
                        Button(onClick={login("")},enabled=!busy){Text("Continue with ChatGPT")}
                        val id=cfg.optString("account")
                        if(id.isNotEmpty()){
                            Text(accounts.optString(id)+" · "+id.takeLast(6))
                            Row{
                                TextButton({login(id)},enabled=!busy){Text("重新授权")}
                                TextButton({task{
                                    withContext(Dispatchers.IO){ChatLogin(vault).logout(id);vault.write("profile-$source",profileFor(source))}
                                    cfg=profileFor(source);options=emptyList()
                                    accounts=withContext(Dispatchers.IO){vault.read("accounts")}
                                }},enabled=!busy){Text("退出并撤销")}
                            }
                        }
                    }else{
                        OutlinedTextField(cfg.optString("base"),{v->
                            if(v!=cfg.optString("base")){update("key","");options=emptyList()}
                            update("base",v.trim())
                        },Modifier.fillMaxWidth(),enabled=!busy&&source=="兼容接口",label={Text("HTTPS Base URL")},singleLine=true)
                        OutlinedTextField(cfg.optString("key"),{update("key",it.trim())},Modifier.fillMaxWidth(),enabled=!busy,
                            label={Text("API Key · 仅存本机")},visualTransformation=PasswordVisualTransformation(),singleLine=true)
                    }
                    TextButton({task{refresh()}},enabled=!busy){Text("获取模型与能力")}
                    Column(Modifier.heightIn(max=168.dp).verticalScroll(rememberScrollState())){
                        options.forEach{ m->
                            TextButton({update("model",m.getString("model"));update("vision",m.optBoolean("vision"));update("levels",m.optString("levels"));update("context",m.optInt("context"))}){
                                Text(m.optString("label")+"  "+m.optString("model"),fontSize=12.sp)
                            }
                        }
                    }
                    OutlinedTextField(cfg.optString("model"),{update("model",it.trim());update("vision",source=="DeepSeek" && it.trim()=="deepseek-flash")},Modifier.fillMaxWidth(),enabled=!plan&&!busy,label={Text("默认模型")},singleLine=true)
                    Text("上下文窗口 "+cfg.optInt("context").takeIf{it>0}.let{it?:"未知"}+"   推理档位 "+cfg.optString("levels").ifBlank{"由服务决定"},fontSize=11.sp)
                    var limit by remember(cfg.optString("model")){mutableStateOf(cfg.optInt("limit",24000).toString())}
                    OutlinedTextField(limit,{limit=it.filter(Char::isDigit).take(6);update("limit",limit.toIntOrNull()?:24000)},Modifier.fillMaxWidth(),label={Text("对话上限 · 字符")},singleLine=true)
                    val selectedEffort = ThinkingEffort.readFromProfile(cfg)
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("思考强度", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThinkingEffort.entries.forEach { preset ->
                                FilterChip(
                                    selected = selectedEffort == preset,
                                    onClick = { update(ThinkingEffort.CONFIG_KEY, preset.key) },
                                    label = { Text(preset.label, fontSize = 12.sp) },
                                    modifier = Modifier.testTag("model-thinking-effort-${preset.key}"),
                                )
                            }
                        }
                        Text(
                            "自动模式会在「检查纠错 / 直接解答」时加强思考；高思考更准但耗时稍长",
                            fontSize = 11.sp,
                            color = FolioColors.Muted,
                        )
                    }
                    Row{Checkbox(cfg.optBoolean("vision"),{update("vision",it)});Text("模型支持图片",Modifier.padding(top=12.dp))}
                    Row{Checkbox(cfg.optBoolean("tools"),{update("tools",it)});Text("启用组件工具调用",Modifier.padding(top=12.dp))}
                    if(source=="OpenAI"){
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Checkbox(cfg.optBoolean("imageGeneration"),{update("imageGeneration",it)})
                            Text("允许 AI 插画 · 每张单独确认")
                        }
                        Text("使用 $lessonImageModel，可能单独计费。函数图和几何示意图无需开启。",fontSize=11.sp,color=FolioColors.Muted)
                    }
                    if(!plan && status.isNotEmpty())Text(status,fontSize=13.sp)
                    Row{
                        TextButton(close){Text("取消")}
                        Button(onClick={task{
                            val copy=cfg
                            if(!copy.publicProfile().getBoolean("ready")||!copy.optString("base").startsWith("https://"))throw ModelFailure("请填写 HTTPS 地址、凭据和模型")
                            withContext(Dispatchers.IO){vault.write("profile-$source",copy);vault.write("current",jo("source" to source))}
                            saved(copy)
                        }},enabled=!busy){Text("保存为默认")}
                    }
                }
            }
        }
    }
}
