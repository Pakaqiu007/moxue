package com.allient.folio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun CauseDialog(id:String,close:()->Unit,saved:()->Unit) {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val values=remember(id){mutableStateMapOf<String,String>()}
    var feedback by remember { mutableStateOf("正在读取…") }
    var busy by remember { mutableStateOf(true) }
    var automatic by remember(id){mutableStateOf("")}
    var paused by remember(id){mutableStateOf(false)}
    var canUndo by remember(id){mutableStateOf(false)}
    fun save(undo:Boolean=false){
        val request=if(undo)jo("revision" to values["revision"],"undoCause" to true)
            else JSONObject(values.toMap()).put("pauseAuto",paused)
        request.put("type","deckEdit").put("id",id)
        busy=true
        scope.launch{
            val ok=withContext(coachLearningIO){
                runCatching { LearningStore(context).use{it.handle(request).optBoolean("ok")} }.getOrDefault(false)
            }
            if(ok){saved();close()}else{busy=false;feedback="保存失败，请重新打开核对"}
        }
    }
    val extraLabels=mapOf("tags" to "知识点","method" to "方法","subject" to "科目","section" to "章节")
    var showMore by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id){
        val data=withContext(coachLearningIO){
            runCatching{LearningStore(context).use{it.handle(jo("type" to "deckDetail","id" to id)).getJSONObject("card")}}.getOrNull()
        }
        if(data==null){feedback="未找到该卡，请刷新后再试";return@LaunchedEffect}
        for(k in extraLabels.keys+listOf("memo","cause","minor","aid","revision"))values[k]=data.optString(k)
        automatic=data.optString("autoCause")
        paused=data.optString("pauseAuto")=="1"
        canUndo=data.optString("hasPrevious")=="1"
        feedback=data.optJSONObject("correction")?.let {
            listOf(
                it.optString("reason").takeIf(String::isNotBlank)?.let { r -> "栽在哪里 · $r" }.orEmpty(),
                it.optString("fix").takeIf(String::isNotBlank)?.let { f -> "下次避坑 · $f" }.orEmpty(),
            ).filter(String::isNotBlank).joinToString("\n")
        } ?: listOf(data.optString("observation"), data.optString("suggestion").let {
            if(it.isNotBlank())"参考提示 · $it" else if("待核对" in data.optString("observation"))data.optString("answer").take(600) else ""
        })
            .filter{it.isNotBlank()}.joinToString("\n").ifBlank{"点选最贴近的错因，或写一句避坑提醒即可"}
        busy=false
    }
    AlertDialog(onDismissRequest=close,title={Text("记错因与避坑")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(feedback,style=MaterialTheme.typography.bodySmall)
            if(automatic.isNotBlank()){
                Text("自动识别 · $automatic（点下方标签可一键改判）",style=MaterialTheme.typography.bodySmall)
                if(values["cause"].isNullOrBlank()) TextButton(onClick={paused=!paused},enabled=!busy){
                    Text(if(paused)"已暂停自动归类 · 点此恢复" else "暂不采用自动归类")
                }
            }
            if(canUndo)TextButton(onClick={save(true)},enabled=!busy){Text("撤销上次改判")}
            Text("高频错因（一键点选）",style=MaterialTheme.typography.labelSmall)
            val quickCauses=FocusRules.quickCauses
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                for(q in quickCauses.take(3)){
                    val picked=values["cause"]==q
                    FilterChip(selected=picked,onClick={values["cause"]=if(picked)"" else q},
                        label={Text(q,maxLines=1)},modifier=Modifier.weight(1f))
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                for(q in quickCauses.drop(3)){
                    val picked=values["cause"]==q
                    FilterChip(selected=picked,onClick={values["cause"]=if(picked)"" else q},
                        label={Text(q,maxLines=1)},modifier=Modifier.weight(1f))
                }
            }
            OutlinedTextField(
                value=values["memo"].orEmpty(),
                onValueChange={values["memo"]=it.take(180)},
                label={Text("一句话自定义补记 / 下次避坑")},
                placeholder={Text("例如：移项记得变号，先看定义域")},
                modifier=Modifier.fillMaxWidth().testTag("cause-memo"),
            )
            TextButton(onClick={showMore=!showMore},enabled=!busy){
                Text(if(showMore)"收起更多归类 ▲" else "更多细分错因与知识点（选填）▾")
            }
            if(showMore){
                for((key,title) in listOf("cause" to "主要原因","minor" to "次要原因","aid" to "求助阶段")){
                    var open by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().testTag("cause-"+key)){
                            Text(title+" · "+values[key].orEmpty().ifEmpty{"未选择"})
                        }
                        DropdownMenu(expanded=open,onDismissRequest={open=false}){
                            val options=when(key){"aid"->FocusRules.stages;"minor"->FocusRules.weights.keys.toList();else->FocusRules.causes.toList()}
                            for(option in listOf("")+options)DropdownMenuItem(text={Text(option.ifEmpty{"清除选择"})},onClick={
                                values[key]=option;open=false
                            })
                        }
                    }
                }
                for((key,label) in extraLabels)OutlinedTextField(value=values[key].orEmpty(),onValueChange={
                    values[key]=it.take(when(key){"tags"->150;"section"->48;else->32})
                },label={Text(label)},modifier=Modifier.fillMaxWidth().testTag("cause-"+key))
            }
        }
    },confirmButton={TextButton(enabled=!busy,onClick={save()}){Text("确认并重算")}},
        dismissButton={TextButton(onClick=close){Text("关闭")}})
}
