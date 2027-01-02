package com.allient.folio

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A display-only path. Never promote text recovered here to a mark, a proof, or instructions. */
internal object StudyDrafts {
    // A private marker between the transport and parser, removed before any display or persistence.
    const val PARTIAL="\u001e"
    fun interrupted(value:String)=PARTIAL+value.take(31999)
    private val thought = Regex("""(?is)<(think|thinking|analysis|reasoning)(?:\s[^>]*)?>.*?(?:</\1\s*>|$)""")
    private val internal = Regex("""(?i)(?:^\s*(?:思考过程|内部推理|analysis|reasoning|system|debug|assistant|tool|trace|prompt|metadata|token[s]?|api[_ -]?key)\s*[:：]|<\/?(?:think|analysis|tool|script)|["'][a-zA-Z_][\w-]*["']\s*:|sk-[a-zA-Z0-9_-]{8,}|\bBearer\s+|\bhttps?://|data:image/)""")
    private val fields = mapOf(
        "summary" to "", "feedback" to "", "comment" to "", "text" to "", "content" to "",
        "message" to "", "hint" to "", "nextStep" to "", "guide" to "", "tip" to "", "shortTip" to "",
        "mistake" to "提示", "observed" to "识别", "expected" to "对照", "rule" to "依据",
        "correction" to "建议", "fix" to "建议", "suggestion" to "建议", "detail" to "",
        "explanation" to "", "answer" to "模型参考", "question" to "", "solution" to "",
        "finalAnswer" to "结论", "final" to "结论", "conclusion" to "结论", "body" to "", "description" to "",
        "caption" to "", "next_step" to "", "advice" to "", "analysisText" to "", "formula" to "",
        "equation" to "", "expression" to "", "suggested" to "", "brief" to "", "commentary" to "",
        "answerText" to "", "resultText" to "", "guideText" to "", "explain" to "", "next" to "",
        "提示" to "", "步骤" to "", "依据" to "", "答案" to "", "说明" to "", "解答" to "", "建议" to ""
    )
    private val groups = setOf("items","questions","steps","hints","errors","evidence","checks","solutions","result","diagram","keyPoints","corrections","lines")
    fun clean(text:String, limit:Int=2200):String {
        val s=thought.replace(text.take(64000),"").replace("\u0000","").trim()
        if (s.startsWith("{") || s.startsWith("[{") || s.startsWith("<") || s.startsWith("\u0060\u0060\u0060json")) return ""
        return s.lineSequence().map(String::trim).filter {
            !internal.containsMatchIn(it) && !it.startsWith("\u0060\u0060\u0060") && it.any(Char::isLetterOrDigit)
        }.joinToString("\n").take(limit)
    }
    private fun parse(s:String):JsonElement? =
        try { JsonParser.parseString(CoachProtocol.repairLatexEscapesInJson(s)) }
        catch(_:Exception){ try { JsonParser.parseString(s) } catch(_:Exception){ null } }
    private fun body(raw:String)=thought.replace(raw.take(64000),"").trim().removePrefix("\uFEFF")
        .removePrefix("\u0060\u0060\u0060json").removePrefix("\u0060\u0060\u0060").removeSuffix("\u0060\u0060\u0060").trim()
    private fun root(raw:String):JsonElement? {
        val s=body(raw)
        if (s.startsWith("[")) return parse(s)
        val start=s.indexOf('{')
        val end=s.lastIndexOf('}')
        if(start<0 || end<start)return null
        return parse(s.substring(start,end+1))?.takeIf { it.isJsonObject }
    }
    fun field(row:JsonObject,key:String,limit:Int):String =
        row.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.let{clean(it,limit)}.orEmpty()

    fun reference(raw:String):String {
        val s=body(raw)
        val lines=linkedSetOf<String>()
        fun read(value:JsonElement, depth:Int, key:String=""){
            if(depth>5 || lines.size>=30)return
            when{
                value.isJsonObject->for((k,v) in value.asJsonObject.entrySet())if(k in fields || k in groups)read(v,depth+1,k)
                value.isJsonArray->value.asJsonArray.take(32).forEach { read(it,depth+1,key) }
                value.isJsonPrimitive && (value.asJsonPrimitive.isString || value.asJsonPrimitive.isNumber)->{
                    val text=clean(value.asString)
                    if(text.isNotEmpty() && text !in listOf("null","true","false","ok","context","symbol","layout")){
                        val label=fields[key].orEmpty()
                        lines+=if(label.isBlank())text else "$label · $text"
                    }
                }
            }
        }
        val json=root(s)
        if(json!=null) read(json,0)
        else if(Regex("""\{\s*"|\[\s*[\{"]""").containsMatchIn(s)){
            // Retain only fully closed display fields in a truncated record.
            val pattern=Regex(""""([a-zA-Z]+)"\s*:\s*("(?:[^"\\]++|\\.)*+")""")
            for (match in pattern.findAll(s).take(60)){
                val key=match.groupValues[1]
                if(key in fields)parse(match.groupValues[2])?.let{read(it,1,key)}
            }
            // A broken last string is useful as text only. Mark an unfinished clause gently so it never looks abruptly cut off.
            fun finishTruncated(part: String): String {
                val t = part.trimEnd()
                if (t.isEmpty()) return ""
                return if (t.last() in "。！？.!?…") t else "$t…（回复中断，仅显示已收到的部分）"
            }
            val tail=Regex(""""([a-zA-Z]+)"\s*:\s*"((?:[^"\\]++|\\.)*+)$""").find(s)
            if(tail!=null && tail.groupValues[1] in fields)clean(tail.groupValues[2]).takeIf { it.isNotBlank() }?.let { lines+=finishTruncated(it) }
            if(lines.isEmpty()){
                val listTail=Regex(""""(?:hints|steps)"\s*:\s*\[\s*"([^"{}]{2,1600})$""").find(s)
                if(listTail!=null)clean(listTail.groupValues[1]).takeIf { it.isNotBlank() }?.let { lines+=finishTruncated(it) }
            }
        } else return clean(s,3400).takeIf { it.length>=2 && it !in listOf("null","true","false","ok","none","error","unknown","invalid") }.orEmpty()
        return lines.joinToString("\n").take(3400)
    }

    /** Parse for interaction, then independently retain the readable portion even if no mark can be placed. */
    fun presentation(raw:String,sheet:InkSheet,action:InkAction,stem:String?,read:(String)->CoachReading<InkReport>):CoachReading<InkReport> {
        val interrupted=raw.startsWith(PARTIAL)
        val content=thought.replace(raw.removePrefix(PARTIAL),"")
        var problem:Exception?=null
        val parsed=try { read(content) }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){ problem=e; null }
        val report=(parsed as? CoachReading.Clear)?.value
        val hints=action==InkAction.HINT || action==InkAction.NEXT_STEP
        if(report!=null && !interrupted){
            if(action==InkAction.CHECK && report.checkState==InkCheckState.INSUFFICIENT){
                val text=reference(content)
                if(text.isBlank())return parsed
                val evidence=listOf(report.check?.evidence.orEmpty(),text).filter{it.isNotBlank()}.distinct().joinToString("\n")
                return CoachReading.Clear(report.copy(reference=text,check=InkCheck(InkCheckState.INSUFFICIENT,evidence),
                    archive=report.archive?.copy(summary=report.archive.summary.replace("请重试检查。","").replace("请重试。",""))))
            }
            if(!hints || report.overlays.firstOrNull()?.usesTemplate==false)return parsed
        }
        val text=reference(content)
        if(text.isEmpty())return parsed ?: throw problem ?: CoachFailure(InkError.NO_REPLY)
        val title=when{
            interrupted -> "已收到的部分 · 仅供参考"
            action==InkAction.VISUAL -> "图示说明"
            action==InkAction.CHECK -> "请对照原题 · 本次不判对错"
            else -> "参考回答"
        }
        val question=stem?.takeIf(String::isNotBlank) ?: root(content)?.takeIf{it.isJsonObject}?.asJsonObject?.let {field(it,"stem",2000)}.orEmpty()
        val mark=if(hints)listOf(CanvasHintOverlay(InkStepBox(sheet.version,1,sheet.area,emptyList(),1,regionOnly=true),
            InkTip.HINT,text.take(110),text,"",hints=listOf(text))) else emptyList()
        val check=if(action==InkAction.CHECK) InkCheck(InkCheckState.INSUFFICIENT,text) else null
        val solution=if(action==InkAction.SOLVE)InkSolution(title,listOf(InkSolutionStep("",text)),"") else null
        return CoachReading.Clear(InkReport(sheet.version,action,question,mark,if(check!=null)InkArchive(title,"",emptyList())else null,
            solution=solution,check=check,incomplete=true,reference=text))
    }

    /** Preserve array positions, including empty rows. A later item cannot silently become slot 1. */
    fun rows(raw:String,limit:Int):List<JsonObject?> {
        val r=root(raw)
        val array=when{
            r==null -> null
            r.isJsonArray -> r
            else -> r.asJsonObject.get("items") ?: r.asJsonObject.get("questions")
        }
        if(array?.isJsonArray==true)return array.asJsonArray.take(limit).map { v->
            when {
                v.isJsonObject->v.asJsonObject
                v.isJsonPrimitive && v.asJsonPrimitive.isString -> JsonObject().apply {addProperty("text",v.asString)}
                else->null
            }
        }
        if (r?.isJsonObject==true)return listOf(r.asJsonObject)
        val s=body(raw)
        val head=Regex(""""(?:items|questions)"\s*:\s*\[""").find(s) ?:return emptyList()
        val list=mutableListOf<JsonObject?>()
        var start=head.range.last+1
        var quote=false
        var escape=false
        var depth=0
        for(i in start until s.length){
            val ch=s[i]
            if(escape){escape=false;continue}
            if(quote && ch=='\\'){escape=true;continue}
            if(ch=='"')quote=!quote
            if(quote)continue
            when(ch){
                '[','{' -> depth++
                ']', '}' -> if(depth>0)depth--
            }
            if(depth==0 && ch==','){
                val entry=parse(s.substring(start,i))
                list.add(entry?.takeIf { it.isJsonObject }?.asJsonObject)
                if(list.size==limit)return list
                start=i+1
            }
        }
        val last=s.substring(start).trim().removeSuffix("]")
        val obj=parse(last)?.takeIf { it.isJsonObject }?.asJsonObject
        if(obj!=null) list.add(obj) else reference(last).takeIf(String::isNotBlank)?.let { text->
            list.add(JsonObject().apply{ addProperty("text",text) })
        }
        return list
    }

    private fun firstField(row:JsonObject, limit:Int, vararg keys:String):String =
        keys.firstNotNullOfOrNull { k -> field(row, k, limit).takeIf(String::isNotBlank) }.orEmpty()

    fun open(row:JsonObject):PracticeItem? {
        val question=firstField(row, 1200, "question", "stem", "problem")
        val baseExplain=firstField(row, 2400, "explanation", "solution", "analysis")
        val extraAnswer=firstField(row, 400, "answer", "finalAnswer")
        val explain=when {
            baseExplain.isBlank() -> extraAnswer
            extraAnswer.isNotBlank() && extraAnswer !in baseExplain -> "$baseExplain\n\n参考答案：$extraAnswer".take(2400)
            else -> baseExplain
        }
        val rawHint=firstField(row, 400, "hint", "tip", "guide")
        if(question.isNotBlank() && explain.isNotBlank() && PaperHintPolicy.questionOnly(question) &&
            CoachProtocol.safePracticeText(question) && CoachProtocol.safePracticeText(explain)){
            val hint=if(rawHint.isBlank())"题目给了哪些已知条件？" else CoachProtocol.safePracticeHint(rawHint, question)
            return PracticeItem(question, hint, explain)
        }
        val text=reference(row.toString())
        if(text.isBlank())return null
        val title=question.ifBlank { text.take(1200) }
        val rest=explain.ifBlank { text.removePrefix(title).trim().take(2400) }
        return PracticeItem(title,rawHint,rest,
            when {
                question.isBlank() -> "仅收到部分文字"
                explain.isBlank() -> "解析待补充"
                !PaperHintPolicy.questionOnly(question) -> "题面含解答痕迹，仅供参考"
                else -> "题面或解析需核对"
            })
    }
    fun practice(raw:String,count:Int):List<PracticeItem>{
        val used=mutableSetOf<String>()
        val parts=rows(raw,count).mapNotNull { it?.let(::open) }
            .filter { used.add(FocusRules.fingerprint(it.question)) }
        if(parts.isNotEmpty())return parts
        val text=reference(raw)
        if(text.isBlank())return emptyList()
        return listOf(PracticeItem(text.take(1200),"",text.drop(1200).take(2400),"仅收到文字参考稿"))
    }
}
