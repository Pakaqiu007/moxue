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
    val labels=mapOf("tags" to "知识点","method" to "方法","subject" to "科目","section" to "章节","memo" to "给下次的自己留一句")
    LaunchedEffect(id){
        val data=withContext(coachLearningIO){
            runCatching{LearningStore(context).use{it.handle(jo("type" to "deckDetail","id" to id)).getJSONObject("card")}}.getOrNull()
        }
        if(data==null){feedback="未找到该卡，请刷新后再试";return@LaunchedEffect}
        for(k in labels.keys+listOf("cause","minor","aid","revision"))values[k]=data.optString(k)
        feedback=listOf(data.optString("observation"),data.optString("suggestion").let { if(it.isNotBlank())"模型建议（未确认） · $it" else "" })
            .filter{it.isNotBlank()}.joinToString("\n").ifBlank{"没有足够证据时可稍后补记"}
        busy=false
    }
    AlertDialog(onDismissRequest=close,title={Text("我卡在哪里？")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(feedback,style=MaterialTheme.typography.bodySmall)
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
            for((key,label) in labels)OutlinedTextField(value=values[key].orEmpty(),onValueChange={
                values[key]=it.take(when(key){"tags"->150;"section"->48;"memo"->180;else->32})
            },label={Text(label)},modifier=Modifier.fillMaxWidth().testTag("cause-"+key))
        }
    },confirmButton={TextButton(enabled=!busy,onClick={
        val request=JSONObject(values.toMap()).put("type","deckEdit").put("id",id)
        busy=true
        scope.launch{
            val ok=withContext(coachLearningIO){
                runCatching { LearningStore(context).use{it.handle(request).optBoolean("ok")} }.getOrDefault(false)
            }
            if(ok){saved();close()}else{busy=false;feedback="保存失败，请重新打开核对"}
        }
    }){Text("确认并重算")}},dismissButton={TextButton(onClick=close){Text("稍后再记")}})
}
