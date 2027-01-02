package com.allient.folio

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Optional transcription-only fallback. Neither a verdict nor an answer key comes from the model.
 * A matching subexpression never implies that the entire problem has been solved. */
internal object CoachStepAudit {
    private val keys = setOf("checkVersion","status","stem","problemType","work","boxScale")
    private val stepKeys = setOf("kind","observed","box")
    private data class Step(
        val kind: String, val observed: String, val expected: String, val matches: Boolean,
        val box: NormalizedBox, val source: String, val input: List<List<String>>?,
    ) {
        val label get() = when (kind) {
            "trace" -> "矩阵的迹"
            "determinant" -> "行列式"
            else -> "合并同类项"
        }

        fun sameComputation(other: Step): Boolean {
            if (kind != other.kind) return false
            if (input != null && other.input != null) return CoachChecks.sameMatrix(input, other.input)
            return source.filterNot(Char::isWhitespace) == other.source.filterNot(Char::isWhitespace)
        }

        fun evidence() = "$label · $source\n读到 $observed，复算为 $expected"

        fun calculation(): String {
            if (input == null) return "$source=$expected"
            val trace = kind == "trace"
            val method = when {
                trace -> "主对角线相加"
                input.size == 3 -> "按对角线法则展开"
                else -> "按第一行展开"
            }
            val formula = CoachExactMath.expansion(input, trace) ?: return "$method，结果为 $expected"
            return "$method，$formula=$expected"
        }
    }

    private fun JsonElement?.expression(max: Int = 180): String? {
        if (this == null || !isJsonPrimitive || !(asJsonPrimitive.isString || asJsonPrimitive.isNumber)) return null
        return asString.trim().takeIf { it.length in 1..max && CoachProtocol.safeMathProse(it) }
    }

    private fun matrix(value: JsonElement?): List<List<String>>? {
        val rows = value?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (rows.size() !in 2..4) return null
        return rows.map { row ->
            if (!row.isJsonArray || row.asJsonArray.size() != rows.size()) return null
            row.asJsonArray.map { it.expression(40) ?: return null }
        }
    }

    private fun step(row: JsonObject, scale: Int): Step? {
        val kind = row.get("kind").expression(16) ?: return null
        val box = CoachChecks.box(row,scale) ?: return null
        val observed = row.get("observed").expression() ?: return null
        val source: String
        val expected: String
        val input: List<List<String>>?
        when (kind) {
            "trace", "determinant" -> {
                if (row.keySet() != stepKeys + "matrix") return null
                input = matrix(row.get("matrix")) ?: return null
                source = input.joinToString("；") { it.joinToString("，", "(", ")") }
                expected = (if (kind == "trace") CoachExactMath.trace(input)
                    else CoachExactMath.determinant(input)) ?: return null
            }
            "simplify" -> {
                if (row.keySet() != stepKeys + "expression") return null
                input = null
                source = row.get("expression").expression() ?: return null
                expected = CoachExactMath.simplify(source) ?: return null
            }
            else -> return null
        }
        val matches = CoachExactMath.equivalent(observed,expected) ?: return null
        return Step(kind,observed,expected,matches,box,source,input)
    }

    fun read(root: JsonObject, sheet: InkSheet, stem: String, topic: String): InkReport? {
        if (root.get("checkVersion")?.toString() != "2" || root.get("status").expression(16) != "recheck" ||
            !keys.containsAll(root.keySet()) || !CoachProtocol.safeMathProse(stem) || !CoachProtocol.safeMathProse(topic) ||
            !CoachChecks.meaningful(stem) || !CoachChecks.meaningful(topic) ||
            CoachChecks.doubtful(stem) || CoachChecks.doubtful(topic)) return null
        val scale = when (root.get("boxScale")?.toString()) {
            null, "1" -> 1
            "10" -> 10
            else -> return null
        }
        val work = root.get("work")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (work.size() !in 1..12) return null
        val steps = work.map { el ->
            if (!el.isJsonObject) return null
            step(el.asJsonObject,scale) ?: return null
        }
        // A work item carries no matrix identifier. Do not guess which matrix changed
        // between transcriptions or choose between conflicting readings of one line.
        val matrices = steps.mapNotNull { it.input }.distinct()
        if (matrices.isNotEmpty() && !CoachChecks.consistentMatrices(stem, matrices)) return null
        for ((i, step) in steps.withIndex()) {
            for (other in steps.take(i)) {
                if (CoachChecks.sameTarget(step.box, other.box)) return null
                if (step.sameComputation(other) &&
                    CoachExactMath.equivalent(step.observed, other.observed) != true) return null
            }
        }
        val evidence = steps.joinToString("\n") { it.evidence() }
        val mismatches = steps.filterNot { it.matches }
        if (mismatches.isEmpty()) return InkReport(
            sheet.version, InkAction.CHECK, stem, emptyList(),
            InkArchive("复算的 ${steps.size} 处算式相符，尚不能据此判断整题。",topic,emptyList()),
            check = InkCheck(InkCheckState.INSUFFICIENT,evidence),
        )
        // Only independent recomputations from original matrix entries may add
        // roots. A repeated expression or a downstream simplification has no
        // dependency information in this transcription-only protocol.
        val roots = mutableListOf(mismatches.first())
        for (step in mismatches.drop(1)) {
            if (step.input == null || roots.any { it.input == null || step.sameComputation(it) }) continue
            roots += step
        }
        val overlays = roots.mapIndexed { index, step ->
            val reason = CoachExactMath.difference(step.observed,step.expected) ?: "${step.label}有误"
            val sum = step.input?.takeIf { step.kind=="determinant" && reason.contains("常数") }
                ?.let { CoachExactMath.constantSum(it) }
            val correction = if (sum != null) "常数项$sum，应为 " + step.expected
                else "$reason，应为 " + step.expected
            val detail = "${step.label}写成了 ${step.observed}，$reason。${step.calculation()}。"
            CanvasHintOverlay(
                box = sheet.resolveBox(step.box,index+1), type = InkTip.ERROR,
                shortTip = correction.takeIf { it.length <= 48 } ?: "$reason，详见验算",
                detail = detail, knowledgeTag = step.label, mark = InkMark.UNDERLINE,
                span = InkSpan.WHOLE, normalizedBox = step.box,
            )
        }
        if (overlays.distinctBy { it.box.bounds }.size != overlays.size) return null
        return InkReport(sheet.version,InkAction.CHECK,stem,overlays,
            InkArchive(overlays.joinToString("\n") { it.detail },topic,roots.map { it.label }.distinct()),
            check = InkCheck(InkCheckState.ERRORS,evidence,recomputed=true))
    }
}
