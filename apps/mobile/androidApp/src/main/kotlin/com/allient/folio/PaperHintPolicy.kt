package com.allient.folio

import java.text.Normalizer

/**
 * Narrow display language for pre-answer hints. Never evaluate markup, commands or expressions.
 * This checks syntax and common disclosure patterns. It cannot prove a paraphrase is spoiler-free.
 */
internal object PaperHintPolicy {
    private val rich = Regex(
        """(?i)(?:<[/!?a-z][^>]*>|[`]|!\[|\]\s*\(|\*\*|__|(?:https?|ftp|file|data|javascript|intent|content):|www\.|\\(?:href|url|html|include|input|style|class|def|require)|&(?:#\d+|lt|gt|amp);)"""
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
