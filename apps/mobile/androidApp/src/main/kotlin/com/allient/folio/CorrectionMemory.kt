package com.allient.folio

import org.json.JSONObject

/** Classify a discrepancy, never the student's intent. The independent observation remains on the card. */
internal object CorrectionMemory {
    val weights = mapOf("漏项或漏因子" to 2.7, "符号或运算错误" to 1.8, "规则应用错误" to 3.1,
        "条件使用错误" to 2.8, "推理衔接错误" to 3.1, "步骤不符" to 2.0)
    private val guesses = Regex("可能|好像|疑似|无法|未见|不确定|未作答|空白|未发现错误|无误|没方向|没思路|粗心|马虎|笔误|抄错|没学过|没掌握|不会做|看不清|未掌握|似乎|或许|没有错误|未给出|猜测")
    private val condition = Regex("条件|约束|定义域|取值范围|增根|舍根|限制|漏解|题设")
    private val missing = Regex("漏[掉写算乘加减用求了项]|遗漏|少算|未[减加乘求计]|忘[记了]|忽略|没有[减乘计加求]|缺[项少]|丢失|丢掉|漏掉|没有补")
    private val sign = Regex("符号|负号|正号|移项|正负|常数项|变号|运算|系数|代入|化简|计算|算错|相加|相减")
    private val rule = Regex("法则|公式|定义|定理|混淆|导数|求导|误用|阶数|不等式|配方|展开")
    private val inference = Regex("推出|推理|因果|充分|必要|逻辑|等价|结论不成立|不能直接|前提")
    private val methods = listOf("配方法" to Regex("配方|配完全平方"), "行列式展开" to Regex("行列式展开|展开行列式|对角线法则"),
        "链式法则" to Regex("链式法则|复合函数求导"),"逐项求导" to Regex("逐项求导|分项求导|每一项求导"),
        "消元法" to Regex("消元法|代入消元|加减消元"), "换元法" to Regex("换元"), "因式分解" to Regex("因式分解"))
    fun method(text:String) = methods.firstOrNull { it.second.containsMatchIn(text) }?.first.orEmpty()

    fun inspect(why:String, observed:String, fix:String):String? {
        if (listOf(why,observed,fix).any { !CoachChecks.meaningful(it) } ||
            CoachChecks.doubtful(why) || CoachChecks.doubtful(observed) ||
            guesses.containsMatchIn("$why $observed") ||
            Regex("无法|未见|不确定|未作答|空白|看不清|猜测|疑似").containsMatchIn(fix) ||
            CoachChecks.claimsSuccess(why) ||
            why.trim() in setOf("错","无错","对的","没有","无需纠正","不适用") ||
            fix.trim() in setOf("有误","改正","再检查","略","重算","请重做","应订正")) return null
        if (FocusRules.fingerprint(observed)==FocusRules.fingerprint(fix) ||
            CoachExactMath.equivalent(observed,fix)==true) return null
        val facts = "$why $fix"
        return when {
            condition.containsMatchIn(why) -> "条件使用错误"
            missing.containsMatchIn(why) -> "漏项或漏因子"
            inference.containsMatchIn(why) -> "推理衔接错误"
            rule.containsMatchIn(why) && !sign.containsMatchIn(why) -> "规则应用错误"
            "配方" in why && ("等式" in why || "等价" in why) -> "规则应用错误"
            sign.containsMatchIn(facts) -> "符号或运算错误"
            rule.containsMatchIn(facts) -> "规则应用错误"
            else -> "步骤不符"
        }
    }

    /** Paper checks have passed canArchive and the dependency graph check at the call site. */
    fun paper(report:InkReport):JSONObject {
        val first=requireNotNull(report.firstError)
        val check=requireNotNull(report.check)
        val reason=first.shortTip
        val fix=first.detail
        val diagnosis=jo("source" to if(check.recomputed)"本机复算 · 识别内容请核对" else "纸面批改 · 模型判断",
            "location" to "首错 · 批注 "+first.box.step,"reason" to reason,"fix" to fix,
            "proof" to check.evidence.take(1600),"topic" to first.knowledgeTag.take(60))
        val label=inspect(reason, "批注 "+first.box.step, fix)
        return diagnosis.put("category",label.orEmpty()).put("method",method("$reason $fix "+first.knowledgeTag))
    }

    /** Read exactly the grading turn's trailer. A hint, old tag or missing correction is not a diagnosis. */
    fun photo(input:JSONObject):JSONObject? {
        val review=input.optJSONObject("photoReview") ?: return null
        val imageCount=input.optJSONArray("images")?.length() ?: 0
        if (review.optString("verdict")!="error" || imageCount>3 ||
            input.optString("question").startsWith("待核对题图") || input.optString("answer").isBlank()) return null
        val why=input.optString("mistake").ifBlank { review.optString("mistake").ifBlank { review.optString("reason") } }.trim().take(600)
        val observed=review.optString("observed").trim().take(220)
        val fix=review.optString("fix").trim().take(450)
        val category=inspect(why,observed,fix) ?: return null
        val method=practiceLabel(review.optString("method")).orEmpty().ifBlank { method("$why $fix") }
        return jo("source" to if(imageCount>0)"拍题批改 · 模型判断" else "问答批改 · 模型判断",
            "location" to "首错 · 模型读到 $observed",
            "reason" to why,"fix" to fix,"method" to method,"category" to category)
    }
}

internal fun JSONObject.activeCause():String = optString("cause").ifEmpty {
    if (optString("pauseAuto")=="1") "" else optString("autoCause")
}
