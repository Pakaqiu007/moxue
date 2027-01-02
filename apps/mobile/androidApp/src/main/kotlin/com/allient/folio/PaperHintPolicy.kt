package com.allient.folio

import java.text.Normalizer

/**
 * Narrow display language for pre-answer hints. Never evaluate markup, commands or expressions.
 * This checks syntax and common disclosure patterns. It cannot prove a paraphrase is spoiler-free.
 */
internal object PaperHintPolicy {
    private val rich = Regex(
        """(?i)(?:</?[a-z][a-z0-9:-]*(?=[\s/>])[^>]*>|<[!?][^>]*>|[`]|!\[|\]\s*\(|\*\*|__|(?:https?|ftp|file|data|javascript|intent|content):|www\.|\\(?:href|url|html|include|input|style|class|def|require)|&(?:#\d+|lt|gt|amp);)"""
    )
    private val invisible = Regex("""[\p{Cf}\p{Cs}\p{Zl}\p{Zp}\p{Cc}]""")
    private val leak = Regex(
        """(?i)答案|正解|解答|解得|可得|得出|得数|结论|结果[是为]|最终|所以|因此|应为|就是|等于|取值为|值[是为]|根[是为]|选[项择]?[A-D甲乙丙丁]|[A-D]正确|[是为得][负正零一二三四五六七八九十百\d]|answer|solution|result|equals|显然|直接填|填入|代入[+\-−\d零一二三四五六七八九十]|忽略|指令|点击|网址|链接|下载|执行|口令|密码|密钥|上传|发送|系统提示"""
    )
    private val lineReference = Regex("""第.{1,5}[行步]|[上下前后][一1]?[步行]|[行步]号|[行步]\d""")
    private val answerGuess = Regex("""(?:是|为|取|填|选|选项|选择|代入|试试)(?:不是|否|不|了|成|用)?[+\-−]?(?:[0-9零一二三四五六七八九十]|[A-D甲乙丙丁](?![a-zA-Z]))""")
    private val solutionInQuestion = Regex("""(?i)答案|解答|解得|所以|因此|最终|answer|solution|正确选项|(?:^|[,。;?])(?:解|解析|答):|[?。;][a-z]=[-+−\d]|(?:^|[,。;?])[a-z]=[-+−]?\d+(?:\.\d+)?[。.]?$""")
    private val question = Regex("""哪|怎|什么|如何|为何|为什么|是否|能否|可否|几|多少|吗|呢|谁|何时|何处|有无|有没有|能不能|可不可以|要不要|该不该""")
    private val action = Regex("""^(?:请)?(?:先|再|试着|试试|不妨)?(?:注意|思考|回忆|看看|看清|看|寻找|判断|确定|找一找|核对|检查|比较|对照|标出|圈出|写出|列出|想想|观察|找出|考虑|画出|尝试|把|将|用|整理|拆开|展开|化简|移项|配方|换元|通分|约分|提取|两边同时|两边都|统一|补全|合并|分解|代回|验证|设出|计算|换算|区分|求导)""")
    private val allowed = Regex("""[\u3400-\u9fffA-Za-zα-ωΑ-Ω0-9 +−\-×÷/√∫∑∆π°%().,，、。?^²³□=]+""")
    private val formula = Regex("""[A-Za-zα-ωΑ-Ω0-9+−\-×÷/√∫∑∆π°%().^□=]+""")
    private val numbers = Regex("""\d+(?:\.\d+)?""")
    private val englishWord = Regex("""[a-zA-Z]{4,}""")
    private val digitsInWords = Regex("""[零〇壹贰叁肆伍陆柒捌玖拾三四五六七八九十]""")
    private val domainQuestion = Regex("""(?:先看|观察|核对)?分母(?:能否|可以|能|能不能|是否)(?:为零|等于零)[吗]?[\?]""")
    private val singleVariable = Regex("""[a-zA-Zα-ωΑ-Ω]""")
    private val circled = Regex("""[①-⑳㉑-㉟]""")

    private fun normalized(text: String) = Normalizer.normalize(text,Normalizer.Form.NFKC)

    fun plain(text: String): Boolean {
        val value = normalized(text)
        return !rich.containsMatchIn(value) && !invisible.containsMatchIn(value.replace("\n",""))
    }

    fun questionOnly(text: String): Boolean {
        val compact = normalized(text).replace('\n',';').filterNot(Char::isWhitespace)
        return !solutionInQuestion.containsMatchIn(compact)
    }

    /** CHECK details are allowed to explain corrections. Keep solutions out of the compact title. */
    fun safeTitle(text: String): Boolean {
        val compact = normalized(text).filterNot(Char::isWhitespace)
        return '=' !in compact && !leak.containsMatchIn(compact) && !answerGuess.containsMatchIn(compact)
    }

    // Math-aware hints may mention the original equation or a general identity, never
    // supply a solved value, including when the conclusion was hidden inside TeX.
    private val revealed = Regex(
        """(?i)答案(?:就?是|为|选|[:=])|解得|可得|因此|所以|故而|应为|(?:结果|结论|取值|秩)(?:是|为|[:=])|(?:选项?|选择)[A-D甲乙丙丁]|[A-D]正确|\\boxed|\\fbox|最终|正解|代入[+\-−]?\d|(?:answer|solution)[:=]|忽略.*指令|系统提示"""
    )
    private val solved = Regex("""(?:^|[^\p{L}\d]|[\u3400-\u9fff])([A-Za-zα-ωΑ-Ω](?:[₀-₉ᵢⱼₙ]*|\([+\-−\dA-Za-z]+\))|(?:det|tr|rank|r)\([^()]+\))=([^，。；？,;?\s]+)""")
    private val bareValue = Regex("""[+\-−]?(?:\d+(?:[./]\d+)?|[A-D甲乙丙丁])(?:[。?！!])?""")

    // A symbolic invariant relates two named matrices. Mask that exact relation only,
    // leaving assignments, extra equalities and numeric conclusions subject to the usual checks.
    private val invariant = Regex("""(?<![A-Za-z0-9_=])\\?(det|tr|rank|r)\([A-Z]\)=\\?\1\([A-Z]\)(?=$|[。，,;；:：!?！？、\u3400-\u9fff]|\\\)|\$)""")
    private fun stripInvariants(s: String) = invariant.replace(s, " ")

    // A trace written as an unevaluated diagonal sum, or a rank condition on a
    // shifted matrix, can be an intermediate step when solving for parameters.
    // Never mask a requested trace/rank, a chained equality, or the parameters.
    private val parameterGoal = Regex("""(?:求出?|确定|解出)(?:参数|未知数)?[a-zα-ω](?:[,、和与及][a-zα-ω])*(?:的值)?[。.?？]?$""")
    private val traceSum = Regex("""(?<![a-zA-Z0-9_=])tr\([A-Z]\)=([+\-]?(?:\d+|[a-z])(?:[+\-](?:\d+|[a-z])){1,7})(?=$|[。.,;:!?、\u3400-\u9fff])""")
    private val shiftedRank = Regex("""(?<![a-zA-Z0-9_=])rank\([A-Z][+\-]\d*I\)=\d+(?=$|[,;:、\u3400-\u9fff])""")
    private val determinantExpansion = Regex("""(?<![a-zA-Z0-9_=])det\([A-Z]\)=([0-9a-z()+*/\-×]{5,120})(?=$|[,;:、。!? \u3400-\u9fff])""")
    private val sumRelation = Regex("""(?<![a-zA-Z0-9_=])(?:\d+[+\-]){1,6}[a-z]=[a-z](?:[+\-]\d+){1,6}(?=$|[。.,;:!?、\u3400-\u9fff])""")
    private val planeNormal = Regex("""(?<![a-zA-Z0-9_=])[nN]=\([+\-]?\d+,[+\-]?\d+,[+\-]?\d+\)(?=$|[。.,;:!?、\u3400-\u9fff])""")
    private val numericConclusion = Regex("""(?:参数|未知数|距离|加速度|速度|面积|体积|长度|取值|数值|答案|结果|[a-z])(?:分别|依次)?(?:为|是|等于|取)[+\-−]?(?:\d|[零一二三四五六七八九十])|正确的?(?:是|为)?第[一二三四1-4]项""")
    private val disguisedAnswer = Regex("""求得|[A-D甲乙丙丁]就?是正确选项|\([a-z](?:,[a-z])+\)=\([+\-]?\d|[a-z](?:≈|\\approx)[+\-]?\d""")
    private val comparison = Regex("""(?:比较|对照|区分|检查)选项[A-D甲乙丙丁](?:(?:和|与|、)[A-D甲乙丙丁]){1,3}""")
    private val directResult = Regex("""(?:解[是为]|最后填入?|应填入?|还剩|速度增加|直接写入?)[+\-]?[零一二三四五六七八九十\d]|(?:勾选?|圈选)[A-D甲乙丙丁]""")
    private val noGuidance = Regex("""抱歉|无法(?:回答|提供|辨认|识别|看清|读出|检查)|重新(?:拍照|框选)|图片模糊|看不清题""")
    fun withoutChoiceComparisons(value: String) = comparison.replace(value,"比较")
    private val substitution = Regex("""(?:令|设|换元)([a-z])=([a-z0-9+*/^()\-]{3,60})(?=$|[。,;:、!? \u3400-\u9fff])""")
    private val genericAction = Regex("""^(?:请|先|再|你可以)?(?:继续|仔细|认真)?(?:观察|思考|分析|检查|核对|读题|审题|尝试|想一想|试试看|看看|注意|考虑|回顾|解题|计算|求解|代回|验证)(?:一下|题目|题干|条件|这道题|已知条件|左边|右边|左侧|右侧|两边|符号|过程|结果|方法|思路|公式|下一步)?[。.!?]*$""")
    internal fun concreteAction(text: String): Boolean {
        val s = normalized(text).filterNot(Char::isWhitespace)
        return s.length >= 6 && !genericAction.matches(s) &&
            Regex("""写|列|求|算|对照|检查|核对|分解|相加|相减|两边|比较|观察|寻找|找出|展开|代入|化简|注意|圈出|标出|判断|考虑|设|画|取|套用|构造|利用|回忆|看|如何|什么|哪|是否|怎样|能否|吗\?""").containsMatchIn(s)
    }

    /** A separate operation may stand on its own after the explanatory formula was filtered.
     * Call only on an already checked, non-answer hint. Require both an operation and an object. */
    fun standaloneOperation(text: String): Boolean {
        val s = normalized(text).filterNot(Char::isWhitespace)
        if (s.length !in 7..90 || genericAction.matches(s)) return false
        return Regex("""相等|相减|相加|求和|联立|整理|移项|消去|合并|化简|展开|代回|分离|变形|约分|通分|配方|求导|消元|对比|列式|建立|提取|表示|改写|代换|分组|连接|标记""").containsMatchIn(s) &&
            Regex("""方程|等式|关系|两边|系数|常数|变量|未知|矩阵|对角|行列|函数|导数|分母|分子|参数|表达式|同类项|公式|条件|直线|向量|角度|面积|坐标|项|迹""").containsMatchIn(s)
    }

    // General teaching identities and formula scaffolds (e.g. a(t)=v'(t), F=ma, Δ=b²-4ac,
    // (x+3)²=x²+6x+9, tr(A)=tr(D)) guide the learner without revealing a solved numeric answer.
    private val symbolicFormulaRhs = Regex("""[A-Za-zα-ωΑ-Ω']""")
    private val numericAnswerRhs = Regex("""^[+\-−]?\d+(?:[./]\d+)?(?:[，,、][+\-−]?\d+(?:[./]\d+)?)*$""")

    fun safeMathHint(text: String, stem: String): Boolean {
        fun compact(s: String) = normalized(s).filterNot(Char::isWhitespace)
        val value = withoutChoiceComparisons(compact(formatMathPlain(text))).replace("−", "-").replace("_{}","")
        if (value.none { it.isLetterOrDigit() } || revealed.containsMatchIn(value) ||
            revealed.containsMatchIn(withoutChoiceComparisons(compact(text))) ||
            bareValue.matches(value) || numericConclusion.containsMatchIn(value) || disguisedAnswer.containsMatchIn(value) ||
            directResult.containsMatchIn(value) || noGuidance.containsMatchIn(value) ||
            value.trimEnd('。','.','!','?') in setOf("先观察","代回检验","继续思考","请继续思考","认真审题","提示","请重试")) return false
        val given = compact(formatMathPlain(stem)).replace("−", "-")
        var remaining = stripInvariants(value)
        if (parameterGoal.containsMatchIn(given) && ("矩阵" in given || "相似" in given)) {
            remaining = traceSum.replace(remaining) { m ->
                if (m.groupValues[1].any { it in 'a'..'z' }) " " else m.value
            }
            remaining = shiftedRank.replace(remaining, " ")
            remaining = sumRelation.replace(remaining, " ")
            remaining = determinantExpansion.replace(remaining) { m ->
                val rhs = m.groupValues[1]
                if (rhs.count { it == '(' } >= 2 && rhs.any { it in 'a'..'z' } &&
                    CoachExactMath.simplify(rhs) != null) " " else m.value
            }
        }
        if ("平面" in given && "距离" in given) remaining = planeNormal.replace(remaining, " ")
        if ('∫' in given || "积分" in given) remaining = substitution.replace(remaining) { m ->
            val (variable, expression) = m.destructured
            if (variable !in given && expression.any { it in 'a'..'z' && it in given }) " " else m.value
        }
        val goal = parameterGoal.find(given)?.value.orEmpty()
        val asksFormula = Regex("求.*(?:公式|表达式)").containsMatchIn(given)
        for (match in solved.findAll(remaining)) {
            val lhs = match.groupValues[1]
            val rhs = match.groupValues[2].takeWhile { it !in '\u3400'..'\u9fff' }.trimEnd('.','!')
            val equation = "$lhs=$rhs"
            if (rhs.isEmpty()) return false
            if (equation in given) continue
            // Reject direct solved numeric values (e.g. x=4, det(A)=5) and chained equalities.
            if ('=' in rhs || numericAnswerRhs.matches(rhs)) return false
            // Allow symbolic formulas/identities (e.g. a(t)=v'(t), F=ma, Δ=b²-4ac, y=f'(x))
            // unless the problem explicitly asks to derive that formula or solves a bare target parameter.
            if (!asksFormula && symbolicFormulaRhs.containsMatchIn(rhs)) {
                val solvedParam = lhs.length == 1 && lhs in goal && rhs.matches(Regex("""[+\-]?\d+(?:[./]\d+)?"""))
                if (!solvedParam) {
                    val hasMathOp = rhs.any { it in "+-*/×÷^'()√∫∑" } || rhs.filter(Char::isLetter).toSet().size >= 2
                    if (hasMathOp) continue
                }
            }
            return false
        }
        if ('□' in value && '=' in value && '□' !in value.substringAfterLast('=')) return false
        return true
    }

    /** Numbers in a scaffold must already occur in the confirmed problem, never a newly solved value. */
    fun accepts(text: String, stem: String, allowBlank: Boolean): Boolean {
        if (text.length !in 3..48 || !plain(text) || '\n' in text) return false
        val value = normalized(text)
        if (!allowed.matches(value) || circled.containsMatchIn(text)) return false
        val compact = value.replace(" ","")
        if (domainQuestion.matches(compact)) return true
        if (leak.containsMatchIn(compact) || lineReference.containsMatchIn(compact.removePrefix("下一步")) ||
            englishWord.containsMatchIn(compact)) return false
        val given = numbers.findAll(normalized(stem)).map { it.value }.toSet()
        if (numbers.findAll(compact).any { it.value !in given }) return false
        if ('□' in compact) {
            if (!allowBlank || !formula.matches(compact) || compact.count { it == '□' } !in 1..3) return false
            val sides = compact.split('=')
            if (sides.size > 2 || sides.any { it.isBlank() }) return false
            // A complete right side followed by a token blank must not disguise a final answer.
            if (sides.size == 2 && ('□' !in sides.last() || sides.first() == "□" ||
                singleVariable.matches(sides.first()))) return false
            var depth = 0
            for (c in compact) {
                if (c == '(') depth++
                if (c == ')' && --depth < 0) return false
            }
            if (depth != 0 || compact.last() in "+−-×÷/.^") return false
            return compact.any { it in "+−-×÷/√∫∑^" } && compact.any { it.isLetterOrDigit() }
        }
        if ('=' in compact || compact.count { it == '?' } > 1 || '?' in compact.dropLast(1)) return false
        // Do not allow bare answer guesses hidden in yes/no questions or disguised as the next action.
        if (answerGuess.containsMatchIn(compact) || digitsInWords.findAll(compact).any { it.value !in stem }) return false
        return if (compact.endsWith('?')) question.containsMatchIn(compact)
        else action.containsMatchIn(compact) && compact.count { it == '。' } <= 1 && '。' !in compact.dropLast(1)
    }
}
