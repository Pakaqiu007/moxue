package com.allient.folio

import com.google.gson.JsonObject
import java.math.BigDecimal

/** The only model-supplied facts eligible for display. No scratchpad or implicit pass. */
internal data class CoachFact(
    val id: Int, val kind: String, val target: String, val box: NormalizedBox,
    val observed: String, val expected: String, val rule: String, val matches: Boolean,
    val column: Int? = null, val columns: Int? = null,
) {
    fun display() = "$target · 读到 $observed，应为 $expected（$rule）"
}

internal object CoachChecks {
    val reportKeys = setOf("checkVersion", "status", "coverage", "stem", "errors", "evidence", "summary",
        "problemType", "mistakeTags", "boxScale")
    private val factKeys = setOf("id", "kind", "target", "box", "observed", "expected", "rule", "result")
    private val rowKeys = factKeys + setOf("inputs", "column", "columns")
    private val consequenceKeys = setOf("id", "type", "box", "mark", "span", "dependsOnStep")
    private val errorKeys = setOf("id", "type", "evidenceId", "box", "mark", "span", "shortTip", "detail", "knowledgeTag", "guide")
    fun knownErrorFields(row: JsonObject, type: String): Boolean =
        (if (type == "consequence") consequenceKeys else errorKeys).containsAll(row.keySet())

    private val blankFact = Regex("""(?i)^(?:无|略|同上|同左|对|没错|未答|未作答|空白|不明|✓|✔|√|无误|不详|未知|答案|正确|错误|相同|一致|符合|全部正确|核对|验算|通过|已核对|已验算|已完成检查|请核对这一处|题干|示例|占位|无内容|待定|待核对|ok|true|false|null|none|n/a|unknown|[?.…？□]+)[。!！]*$""")
    private val noAnswer = Regex("""(?:未|没|没有|尚未)(?:能|见|看到|发现|见到|给出|写出|写|作|做|完成|提供|提交|进行)*(?:学生|手写|任何|有效|完整|解题)*(?:步骤|作答|答题|解答|笔迹|答案|过程)|只有题干|仅有题干|只有题目|尚未作答|还没作答|未答题""")
    private val doubt = Regex("""未答|未完成|未核|未验证|无法|难以|不足|不全|不清|未见|部分正确|待核|待确认|疑似|草稿|看不|模糊|不确定|截断|不完整|尚需|未写完|没写完|未给出|还需""")
    private val missingMath = Regex("""缺少了?(?:一个|一处)?(?:常数项|负号|正号|系数|括号|平方项|一次项|二次项|[+\-]?\d+(?:\.\d+)?这?一?项)""")
    private val uncertainOmission = Regex("""(?:可能|似乎|也许|或许|好像|是否|怀疑).{0,16}缺少|缺少.{0,10}(?:依据|证据|信息|上下文|笔迹|题干|[?？])""")
    private val conflict = Regex("""算错|有误|错误|有错|不正确|不符|不一致|不对|缺少|漏[写掉项了]|错在|错了|应改|需要修正|需修改|wrong|incorrect|mismatch""", RegexOption.IGNORE_CASE)
    private val matrix = Regex("""矩阵|行列式|初等行|\\begin\{(?:[pbBvV]?matrix|array)\}|增广|行变换|向量组.*秩|(?:diag|det|tr)\(|=\[\[|A[与和]D相似|相似求参数""")
    private val splitNumber = Regex("""\d\s+\d""")
    private val assignment = Regex("""[A-Za-z]|(?:tr|det)\([A-Z]\)""")
    private val prose = Regex("""[\u3400-\u9fff]""")
    private val decimal = Regex("""[+\-]?\d{1,32}(?:\.\d{1,16})?""")
    private val fraction = Regex("""([+\-]?\d{1,32})/([+\-]?\d{1,32})""")
    private val choice = Regex("""[A-D甲乙丙丁]""")
    private val rowSubtraction = Regex("""(?i)(?:R_?([1-9]\d*)[←=])?R_?([1-9]\d*)-(?:([+\-]?\d+(?:\.\d+)?)\*?)?R_?([1-9]\d*)""")
    private val binary = Regex("""([+\-]?\d{1,32}(?:\.\d{1,16})?)([+\-*/])([+\-]?\d{1,32}(?:\.\d{1,16})?)(?:=([+\-]?\d{1,32}(?:\.\d{1,16})?))?""")

    fun meaningful(text: String?) = !text.isNullOrBlank() && text.any(Char::isLetterOrDigit) && !blankFact.matches(key(text))
    fun unanswered(summary: String) = noAnswer.containsMatchIn(key(summary))
    fun doubtful(summary: String): Boolean {
        val text = key(summary)
        val scoped = if (conflict.containsMatchIn(text))
            text.replace(Regex("""尚?未完成(?:联立|求解|整题|后续)[^，。；,;]{0,10}[，；,;]|(?:余下|后续|剩余)尚?未完成"""), "") else text
        return noAnswer.containsMatchIn(scoped) || doubt.containsMatchIn(scoped) ||
            Regex("""可能(?:写|算|有|漏|出|是)|也许|建议重拍|不可靠|难辨|被裁掉|此处空白""").containsMatchIn(text) ||
            "缺少" in text && (uncertainOmission.containsMatchIn(text) || "缺少" in missingMath.replace(text, ""))
    }
    fun claimsSuccess(summary: String): Boolean {
        val text = key(summary)
        val scoped = if (conflict.containsMatchIn(text)) text.replace(Regex("""(?:迹|行列式|第一步|乘积|展开)(?:的?计算)?无误"""), "") else text
        return Regex("""^(?:正确|通过)[。!！]*$|全部正确|完全正确|全对|均正确|无误|没有错误|未发现错误|未见错误""").containsMatchIn(scoped)
    }

    private fun key(s: String) = s.filterNot(Char::isWhitespace).replace('−','-').replace('×','*').replace('÷','/')
    private fun number(s: String) = key(s).takeIf { decimal.matches(it) }?.toBigDecimalOrNull()

    private data class Ratio(val num: BigDecimal, val den: BigDecimal)

    private fun ratio(s: String): Ratio? {
        number(s)?.let { return Ratio(it, BigDecimal.ONE) }
        val (n,d) = fraction.matchEntire(s)?.destructured ?: return null
        val denominator = d.toBigDecimal()
        return if (denominator.signum() == 0) null else Ratio(n.toBigDecimal(),denominator)
    }

    /** A spelling difference is not an error. Compare the two sides as exact values,
     * or as polynomial identities in the same variables. A missing comparison is never a grade. */
    private fun equivalent(observed: String, expected: String): Boolean? {
        if (splitNumber.containsMatchIn(observed) || splitNumber.containsMatchIn(expected)) return null
        val left = key(formatMathPlain(observed))
        val right = key(formatMathPlain(expected))
        if (left.isBlank() || right.isBlank()) return null
        if (choice.matches(left) && choice.matches(right)) return left == right
        if (left.substringBeforeLast('=',"") != right.substringBeforeLast('=',"")) return null
        val a = left.substringAfterLast('=')
        val b = right.substringAfterLast('=')
        if (a.isEmpty() || b.isEmpty()) return null
        val x = ratio(a)
        val y = ratio(b)
        if (x != null && y != null) return (x.num * y.den).compareTo(y.num * x.den) == 0
        if (x == null && fraction.matches(a) || y == null && fraction.matches(b)) return null
        // Use the original exponents, never flatten a power to its superscript digit.
        val rawA = observed.substringAfterLast('=')
        val rawB = expected.substringAfterLast('=')
        CoachExactMath.equivalent(rawA, rawB)?.let { return it }
        // Row tuples have a separate, column-by-column check. Opaque formula text,
        // including two identical undefined expressions, is never mathematical evidence.
        return true.takeIf { left == right && left.startsWith('(') && left.endsWith(')') &&
            ',' in left && left.drop(1).dropLast(1).split(',').all { number(it) != null } }
    }

    /** Explicit ruler scale for new reports. Never turn out-of-range pixels into a valid corner. */
    fun box(row: JsonObject, scale: Int?): NormalizedBox? {
        val a = row.get("box")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (a.size() != 4) return null
        val values = a.map { el ->
            if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
            el.asFloat.takeIf { it.isFinite() && it >= 0f } ?: return null
        }
        val unit = (scale ?: if (values.any { it > 1.05f }) 10 else 1).toFloat()
        if (unit != 1f && unit != 10f || values.any { it > unit }) return null
        val (x1,y1,x2,y2) = values.map { it / unit }
        if (x2 <= x1 || y2 <= y1) return null
        return NormalizedBox(x1,y1,x2,y2)
    }

    /** Independent coordinates can differ in their last decimal. Never reconcile different lines. */
    fun sameTarget(a: NormalizedBox, b: NormalizedBox): Boolean {
        if (a == b) return true
        val dx = minOf(0.005f, minOf(a.x2 - a.x1,b.x2 - b.x1) * 0.12f)
        val dy = minOf(0.005f, minOf(a.y2 - a.y1,b.y2 - b.y1) * 0.12f)
        return kotlin.math.abs(a.x1-b.x1) <= dx && kotlin.math.abs(a.x2-b.x2) <= dx &&
            kotlin.math.abs(a.y1-b.y1) <= dy && kotlin.math.abs(a.y2-b.y2) <= dy
    }

    private fun JsonObject.positive(name: String) = get(name)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asInt in 1..256
    }?.asInt

    private fun JsonObject.factText(name: String, max: Int) = get(name)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString?.trim()?.takeIf {
        it.length <= max && meaningful(it) && !doubtful(it) && CoachProtocol.safeMathProse(it)
    }

    /** Verify the limited arithmetic we can check exactly; no JS, expression evaluation or floating equality. */
    private fun agrees(rule: String, expected: BigDecimal): Boolean {
        val m = binary.matchEntire(key(rule)) ?: return false
        val (a, op, b, reported) = m.destructured
        if (reported.isNotEmpty() && reported.toBigDecimal().compareTo(expected) != 0) return false
        val x = a.toBigDecimal()
        val y = b.toBigDecimal()
        return when (op) {
            "+" -> (x + y).compareTo(expected) == 0
            "-" -> (x - y).compareTo(expected) == 0
            "*" -> (x * y).compareTo(expected) == 0
            "/" -> y.signum() != 0 && (expected * y).compareTo(x) == 0
            else -> false
        }
    }

    /** A named result is a binding. Every actual expression in a chain must agree. */
    private fun stepRule(target: String, expected: String, rule: String, requireFormula: Boolean = false): Boolean {
        val parts = rule.split('=')
        if (parts.size == 1 && prose.containsMatchIn(rule)) return !requireFormula
        val rhs = expected.substringAfterLast('=')
        val first = key(parts.first())
        val label = key(expected.substringBefore('=', "")).ifEmpty { key(target) }
        val named = parts.size > 1 && assignment.matches(first)
        if (named && (assignment.matches(label) && first != label ||
                first.length == 1 && first in rhs)) return false
        return parts.drop(if (named) 1 else 0).all { CoachExactMath.equivalent(it, rhs) == true }
    }

    private fun fact(row: JsonObject, scale: Int, motion: CoachMotion?): CoachFact? {
        val id = row.positive("id") ?: return null
        val box = box(row, scale) ?: return null
        val kind = row.factText("kind", 16) ?: return null
        if (kind !in setOf("final","step","row_op")) return null
        if (!(if (kind == "row_op") rowKeys else factKeys).containsAll(row.keySet())) return null
        val target = row.factText("target", 64) ?: return null
        val observed = row.factText("observed", 240) ?: return null
        val expected = row.factText("expected", 240) ?: return null
        val rule = row.factText("rule", 200) ?: return null
        val matches = when (row.factText("result", 16)) {
            "match" -> true
            "mismatch" -> false
            else -> return null
        }
        if (key(rule) == key(expected) || key(rule) == key(observed) || key(rule).length < 2) return null
        val a = number(observed)
        val b = number(expected)
        if (motion != null) {
            if (!matches || !motion.accepts(kind,target,observed,expected,rule)) return null
        } else if (matches != equivalent(observed,expected)) return null
        if (kind == "row_op") {
            val inputs = row.get("inputs")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            if (inputs.size() != 3 || a == null || b == null) return null
            val (x,y,k) = inputs.map { el ->
                if (!el.isJsonPrimitive || !el.asJsonPrimitive.isString) return null
                number(el.asString) ?: return null
            }
            if ((x - k * y).compareTo(b) != 0) return null
            val (assigned, dst, multiplier, src) = rowSubtraction.matchEntire(key(rule))?.destructured ?: return null
            if (dst == src || assigned.isNotEmpty() && assigned != dst ||
                number(multiplier.ifEmpty { "1" })?.compareTo(k) != 0) return null
            if (row.has("column") || row.has("columns")) {
                val column = row.positive("column") ?: return null
                val columns = row.positive("columns") ?: return null
                if (column > columns) return null
            }
        } else if (kind == "step") {
            if (motion == null && !stepRule(target,expected,rule)) return null
        } else if (binary.matches(key(rule))) {
            if (b == null || !agrees(rule,b)) return null
        }
        return CoachFact(id,kind,target,box,observed,expected,rule,matches,row.positive("column"),row.positive("columns"))
    }

    private fun arithmetic(stem: String) = key(stem)
        .replace(Regex("""^请?(?:计算|求出?|已知|解方程)"""),"")
        .trim('：',':','。','?','？','=').replace(Regex("""(?:的|[，,]求)[和差积商值]$"""),"")

    // Only an explicit, self-contained problem can authorize a result without row operations.
    // Do not use a matrix supplied by an evidence rule as the source of truth for that rule.
    private val matrixLiteral = Regex("""A=\[\[(.{1,720}?)\]\]""")
    private val similarityProblem = Regex(
        """(?:已知|设|若)?(?:矩阵)?A=\[\[(.{1,720}?)\]\],?(?:与|和|及|,)(?:对角矩阵|矩阵)?D=diag\((.{1,180})\)(?:,若?A[与和]D)?相似,?求出?(?:参数)?x[,、和与]y(?:的值)?[。?？]?"""
    )

    private fun matrixText(stem: String) = key(stem).replace('，', ',').replace('（', '(').replace('）', ')')
    private fun rowsOf(body: String): List<List<String>>? {
        val rows = body.split("],[").map { it.split(',') }
        return rows.takeIf { rows.size in 2..4 && rows.all { row ->
            row.size == rows.size && row.all { v -> v.length in 1..40 }
        } }
    }

    /** Add the signed products only when both the literal matrix and the correction agree. */
    fun determinantNote(stem: String, tip: String, detail: String): String? {
        if (("常数" !in tip && "常数" !in detail) || splitNumber.containsMatchIn(stem)) return null
        val literal = matrixLiteral.findAll(matrixText(stem)).singleOrNull() ?: return null
        val rows = rowsOf(literal.groupValues[1]) ?: return null
        val value = CoachExactMath.determinant(rows) ?: return null
        val correction = Regex("""det\(A\)(?:=|应为|应等于|应写成)([a-zA-Z0-9+\-*/^().]+)""")
        if (correction.findAll(matrixText("$tip，$detail")).none {
                CoachExactMath.equivalent(it.groupValues[1],value) == true
            }) return null
        val sum = CoachExactMath.constantSum(rows) ?: return null
        return "常数项 $sum，因此 det(A)=$value".takeIf { it.length <= 54 }
    }

    fun sameMatrix(m: List<List<String>>, n: List<List<String>>) = m == n ||
        m.size == n.size && m.indices.all { i ->
            m[i].size == n[i].size && m[i].indices.all { j -> CoachExactMath.equivalent(m[i][j], n[i][j]) == true }
        }

    fun consistentMatrices(stem: String, matrices: List<List<List<String>>>): Boolean {
        val text = matrixText(stem)
        val literal = matrixLiteral.find(text)
        val a = if (literal == null) {
            if ("A=[[" in text) return false
            matrices.firstOrNull() ?: return false
        } else {
            if (splitNumber.containsMatchIn(stem) || matrixLiteral.findAll(text).count() != 1) return false
            rowsOf(literal.groupValues[1]) ?: return false
        }
        val diagonal = similarityProblem.matchEntire(text)?.groupValues?.get(2)?.split(',')
        val d = diagonal?.takeIf { it.size == a.size }?.mapIndexed { i, value ->
            List(a.size) { j -> if (i == j) value else "0" }
        }
        return matrices.all { sameMatrix(it,a) || d != null && sameMatrix(it,d) }
    }

    private fun verifySimilarity(facts: List<CoachFact>, final: CoachFact, stem: String): Boolean {
        if (splitNumber.containsMatchIn(stem) || facts.size !in 3..7) return false
        val (body, diagonal) = similarityProblem.matchEntire(matrixText(stem))?.destructured ?: return false
        val a = rowsOf(body) ?: return false
        val proof = CoachExactMath.similarity(a, diagonal.split(',')) ?: return false
        fun solution(s: String) = matrixText(s).replace('、', ',').split(',').sorted() ==
            listOf("x="+proof.x,"y="+proof.y)
        if (!solution(final.observed) || !solution(final.expected) ||
            !Regex("""由?联立(?:上述)?(?:迹[和与]行列式|两式|方程组|(?:两个)?方程)?(?:求解|解得)?[。]?""").matches(key(final.rule))) return false
        val seen = mutableSetOf<String>()
        for ((index, fact) in facts.withIndex()) {
            if (facts.take(index).any { sameTarget(it.box, fact.box) }) return false
            if (fact == final) continue
            val target = key(fact.target)
            val result = when (target) {
                "tr(A)" -> proof.trace.a
                "det(A)" -> proof.determinant.a
                "tr(D)" -> proof.trace.d
                "det(D)" -> proof.determinant.d
                "由迹求y" -> proof.trace.solvedY
                "由行列式求y" -> proof.determinant.solvedY
                else -> return false
            } ?: return false
            val name = if (target.endsWith("求y")) "y" else target
            fun agreesWithSource(value: String) =
                key(value.substringBefore('=', name)) == name &&
                    CoachExactMath.equivalent(value.substringAfter('='), result) == true
            if (fact.kind != "step" || !seen.add(target) ||
                !agreesWithSource(fact.observed) || !agreesWithSource(fact.expected) ||
                !stepRule(name, fact.expected, fact.rule, requireFormula = true)) return false
        }
        return "tr(A)" in seen && "det(A)" in seen
    }

    fun hasUnitValues(root: JsonObject): Boolean {
        val unit = Regex("""\d\s*(?:kg|m|s|N|Pa|J|W|V|A|Hz|米|秒|千克)(?:[/·^²³\s]|$)""")
        return root.get("evidence")?.takeIf { it.isJsonArray }?.asJsonArray?.any { el ->
            el.isJsonObject && listOf("observed","expected").any { name ->
                el.asJsonObject.get(name)?.takeIf { it.isJsonPrimitive }?.asString?.let { unit.containsMatchIn(it) } == true
            }
        } == true
    }

    fun evidence(root: JsonObject, scale: Int, stem: String): List<CoachFact>? {
        val array = root.get("evidence")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (array.size() !in 1..64) return null
        val parsed = root.get("stem")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
        val motion = if (root.get("status")?.takeIf { it.isJsonPrimitive }?.asString == "verified" &&
            (CoachMotion.applies(stem) || CoachMotion.applies(parsed))) {
            val proof = CoachMotion.read(stem) ?: return null
            if (!proof.sameQuestion(CoachMotion.read(parsed))) return null
            proof
        } else null
        val facts = array.map { el ->
            if (!el.isJsonObject) return null
            fact(el.asJsonObject, scale, motion) ?: return null
        }
        if (motion != null && (facts.map { it.kind } != listOf("step","final") ||
                facts[0].box.y2 > facts[1].box.y1)) return null
        if (facts.distinctBy { it.id }.size != facts.size ||
            facts.distinctBy { key(it.target) to it.box }.size != facts.size) return null
        val expression = arithmetic(stem)
        for (fact in facts.filter { it.kind == "final" }) {
            if (binary.matches(expression) && number(fact.expected)?.let { agrees(expression,it) } != true) return null
            // A matching pair supplied by the model cannot overrule an explicit polynomial.
            if (stem.trimStart().startsWith("化简") || stem.trimStart().startsWith("计算")) {
                val source = stem.trim().drop(2).trim('：',':','。','?','？',' ')
                CoachExactMath.simplify(source)?.let { result ->
                    if (CoachExactMath.equivalent(fact.expected, result) != true) return null
                }
            }
        }
        if (facts.groupBy { key(it.target) }.values.any { group ->
                group.distinctBy { key(it.expected) to key(it.observed) }.size > 1
            }) return null
        return facts
    }

    fun canVerify(facts: List<CoachFact>, stem: String, problemType: String, summary: String): Boolean {
        if (facts.any { !it.matches } || !meaningful(summary) || doubtful(summary) || doubtful(stem) || doubtful(problemType) ||
            Regex("""写错|并非|不是|应当?是|可能|疑问|重拍""").containsMatchIn(summary) || conflict.containsMatchIn(key(summary)
                .replace("没有错误","").replace("未发现错误","").replace("无错误",""))) return false
        val final = facts.singleOrNull { it.kind == "final" } ?: return false
        // Require an actual affirmative conclusion. A number, a blank-area notice
        // or a conflicting answer in the summary cannot be promoted to a pass.
        val conclusion = key(summary)
        if (Regex("""[不未没无法](?:能|可|予以|确认|判定|判断|算|完全|确定|认为|验证|视为|给出|够){0,4}(?:通过|成立|相符|一致|吻合|符合|正确|无误|判定|判断)|裁掉|裁切|被截|遮挡|空白|存疑|仍需核对""")
                .containsMatchIn(conclusion)) return false
        val equalities = Regex("""(?<![a-zA-Z0-9.])([+\-]?\d+(?:\.\d+)?[+\-*/][+\-]?\d+(?:\.\d+)?)=([+\-]?\d+(?:\.\d+)?)(?![.\d])""")
            .findAll(conclusion).toList()
        if (equalities.any { m ->
                val rhs = number(m.groupValues[2])
                rhs == null || !agrees(m.groupValues[1],rhs)
            }) return false
        val stated=Regex("""(?:答案|结果|得数|学生也?写|作答|写出)(?:是|为|了|的是|[:：])?([+\-]?\d+(?:\.\d+)?(?:/\d+)?)""")
            .findAll(conclusion).toList()
        if (stated.any { equivalent(it.groupValues[1],final.expected) != true }) return false
        val corroborated = stated.isNotEmpty() && equalities.any { m ->
            m.groupValues[1] == arithmetic(stem) && equivalent(m.groupValues[2],final.expected) == true
        }
        if (!corroborated && !Regex("""相符|一致|正确|无误|通过|没有错误|未发现错误|吻合|符合|成立""")
                .containsMatchIn(conclusion)) return false
        for (assignment in Regex("""[a-z]=[+\-]?\d+(?:\.\d+)?(?:/\d+)?""").findAll(conclusion)) {
            if (assignment.value !in key(final.expected).split(',', '，','、')) return false
        }
        val equation = arithmetic(stem)
        if (equation.count { it == '=' } == 1 && equation.all { it in "0123456789.+-*/^=()abcdefghijklmnopqrstuvwxyz" }) {
            val variable = equation.filter(Char::isLetter).toSet().singleOrNull() ?: return false
            val value = key(final.expected).removePrefix("$variable=")
            if (ratio(value) == null) return false
            val (left,right) = equation.replace(variable.toString(),"($value)").split('=')
            if (CoachExactMath.equivalent(left,right) != true) return false
        }
        val rows = facts.filter { it.kind == "row_op" }
        if (rows.isEmpty() && facts.indices.any { i -> facts.take(i).any { sameTarget(it.box,facts[i].box) } }) return false
        if (choice.matches(key(final.expected))) {
            val selections = Regex("""(?:选项?|答案是|答案为)([A-D甲乙丙丁])""").findAll(key(final.rule + summary))
            if (selections.any { it.groupValues[1] != key(final.expected) }) return false
            if (Regex("""([A-D甲乙丙丁])(?:是|为)唯一""").findAll(key(final.rule)).any {
                    it.groupValues[1] != key(final.expected) }) return false
        }
        if (rows.isEmpty() && facts.size >= 2 && number(final.expected) != null &&
            !binary.matches(key(final.rule))) {
            val last = facts.last { it !== final }
            if (number(last.expected) != null && equivalent(last.expected,final.expected) != true) return false
        }
        val topic = key(stem + problemType)
        if (rows.isNotEmpty() || matrix.containsMatchIn(topic)) {
            if (rows.isEmpty()) {
                if ("行变换" in topic || "初等行" in topic || "消元" in topic || "增广" in topic) return false
                return verifySimilarity(facts, final, stem)
            }
            if ("相似" in topic) return false
            // Never promote a single matching cell to a verified matrix.
            val groups = rows.groupBy { key(it.rule) }.values
            for (group in groups) {
                val width = group.map { it.columns }.distinct().singleOrNull() ?: return false
                if (width !in 2..64 || group.size != width || group.map { it.column }.toSet() != (1..width).toSet()) return false
                // A single reported result row can be cross-checked against each expected cell.
                val values = key(final.expected)
                if (groups.size == 1 && values.startsWith('(') && values.endsWith(')') && ',' in values) {
                    val cells = values.drop(1).dropLast(1).split(',')
                    if (cells.size != width || group.any {
                            number(cells[it.column!! - 1])?.compareTo(number(it.expected)) != 0
                        }) return false
                }
            }
        }
        // For nontrivial work require a separate, located comparison in addition to the final.
        return facts.size >= 2 || binary.matches(arithmetic(stem))
    }
}
