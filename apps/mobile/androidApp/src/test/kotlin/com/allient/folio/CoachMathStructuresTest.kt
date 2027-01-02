package com.allient.folio

import com.google.gson.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class CoachMathStructuresTest {
    @Test fun rowOperationsPreserveDirectionAndLabelsAsOneRelation() {
        val input = """A\xrightarrow[R_3]{R_2-3R_1}B"""
        val arrow = CoachMathText.parseSegments(input).filterIsInstance<MathSegment.Labelled>().single()
        assertEquals("→",arrow.extend)
        assertEquals("R₂-3R₁",CoachMathText.plainSegments(arrow.above))
        assertEquals("R₃",CoachMathText.plainSegments(arrow.below))
        assertEquals("A→[R₂-3R₁][下标 R₃]B",CoachMathText.plain(input))
        assertEquals("←[代回]",CoachMathText.plain("""\overset{\text{代回}}{\leftarrow}"""))
        assertEquals("=[下标 定义]",CoachMathText.plain("""\underset{定义}{=}"""))
        assertEquals("""\xrightarrow{r_1""",CoachMathText.plain("""\xrightarrow{r_1"""))
    }
    private val v = InkVersion(InkQuestion("note","page","problem"),1)
    private val sheet = InkSheet(v,InkRect(0f,0f,1f,1f),1f,emptyList(),emptyList(),hasContent = true)
    private val matrix = """\begin{bmatrix}1&2\\3&4\end{bmatrix}"""
    private fun grid(s: String) = CoachMathText.parseSegments(s).filterIsInstance<MathSegment.Grid>().single()
    private fun read(raw: String, mode: InkAction = InkAction.SOLVE) =
        (CoachProtocol.regionReport(raw,sheet,mode) as CoachReading.Clear).value

    @Test fun environmentsPreserveRowsFencesAlignmentAndRule() {
        for (kind in listOf("matrix","pmatrix","bmatrix","Bmatrix","vmatrix","Vmatrix","smallmatrix")) {
            val g = grid(matrix.replace("bmatrix",kind))
            assertEquals(kind,g.kind)
            assertEquals(listOf(2,2),g.rows.map { it.size })
            assertEquals("3",CoachMathText.plainSegments(g.rows.last().first()))
        }
        val a = """\left[\begin{array}{rr|l}1&2&-3\\[2pt]4&5&6\end{array}\right]"""
        val g = grid(a)
        assertEquals("rrl",g.alignment)
        assertEquals(listOf(2),g.rules)
        assertEquals("[",g.left)
        assertEquals("]",g.right)
        assertEquals("[1, 2 | -3; 4, 5 | 6]",formatMathPlain(a))
        assertEquals("det([1, 2], [3, 4])",formatMathPlain(matrix.replace("bmatrix","vmatrix")))
        assertEquals("det([1, 2], [3, 4])",formatMathPlain("\\left|"+matrix.replace("bmatrix","matrix")+"\\right|"))
        assertEquals("bmatrix",grid("[[1,2],[3,4]]").kind)
        assertEquals("‖",grid(matrix.replace("bmatrix","Vmatrix")).left)
    }

    @Test fun nestedFractionsRootsCasesAndChineseCommandBoundaries() {
        val cases = """f(x)=\begin{cases}\frac{\sqrt[3]{x^2+1}}{2}&x\ge0\\-x&\text{否则}\end{cases}"""
        val g = grid(cases)
        assertEquals("{",g.left)
        val fraction = g.rows[0][0].single() as MathSegment.Fraction
        val root = fraction.numerator.single() as MathSegment.Sqrt
        assertEquals("3",root.index)
        assertTrue(root.radicand.any { it is MathSegment.Run && it.style == MathRunStyle.SUP })
        assertTrue(formatMathPlain(cases).endsWith("否则}"))
        assertEquals("α与β相加，x∈ℝ，A⊆ℂ，∅，⋮⋱",formatMathPlain("""\alpha与\beta相加，x\in\mathbb{R}，A\subseteq\mathbb{C}，\emptyset，\vdots\ddots"""))
        assertEquals("(1/(ab))·c",formatMathPlain("""\frac{1}{ab}c"""))
        assertEquals("""\unknown{a+b}""",formatMathPlain("""\unknown{a+b}"""))
        assertTrue(formatMathPlain("""\vec{AB}""").contains("→"))
        assertEquals("xᵢ²",formatMathPlain("x_i^2"))
        assertEquals("f(x)=1\n=2", formatMathPlain("""\begin{aligned}f(x)=1\\=2\end{aligned}"""))
    }

    @Test fun absentFontGlyphsUseReadableAliasesOnlyForDisplay() {
        val source = formatMathPlain("""集合 \alpha\in\mathbb{F}，x_i\ne0""")
        assertEquals("集合 α∈𝔽，xᵢ≠0",source)
        assertEquals(source,CoachMathText.visibleSymbols(source) { true })
        assertEquals("""集合 α\in \mathbb{F}，x_{i}!=0""",
            CoachMathText.visibleSymbols(source) { it == "α" })
    }

    @Test fun outerCellSeparatorsIgnoreNestedEnvironmentsAndEscapedAmpersands() {
        val mixed = """\begin{pmatrix}\text{a\&b}&\begin{matrix}x&y\\u&v\end{matrix}\\\frac{1}{2}&z\end{pmatrix}"""
        val g = grid(mixed)
        assertEquals(listOf(2,2),g.rows.map { it.size })
        assertEquals("a&b",CoachMathText.plainSegments(g.rows[0][0]))
        assertTrue(g.rows[0][1].single() is MathSegment.Grid)
        assertTrue(g.rows[1][0].single() is MathSegment.Fraction)
        assertEquals("1/2",CoachMathText.plainSegments(g.rows[1][0]))
        val wide = """\begin{bmatrix}""" + "1&".repeat(40) + """1\end{bmatrix}"""
        val deep = "\\sqrt{".repeat(1000) + "x" + "}".repeat(1000)
        for (bad in listOf(wide,deep,matrix.dropLast(2),matrix.replace("3&4","3"),"""\frac{x}{""")) {
            assertEquals(bad,formatMathPlain(bad))
        }
    }

    @Test fun bothWireFormatsCanSplitAtEveryPositionWithoutChangingRows() {
        val inner = """{"steps":[${JsonPrimitive(matrix)}]}"""
        for (responses in listOf(false,true)) for (i in 0..inner.length) {
            val chunks = listOf(inner.take(i),inner.drop(i)).joinToString("") { part ->
                val p = JsonPrimitive(part)
                if (responses) "data: {\"type\":\"response.output_text.delta\",\"delta\":$p}\n\n"
                else "data: {\"choices\":[{\"delta\":{\"content\":$p}}]}\n\n"
            }
            val end = if (responses) "data: {\"type\":\"response.completed\",\"response\":{\"output_text\":" +
                JsonPrimitive(inner) + "}}\n\n"
                else "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
            val text = CoachWire.read((chunks+end).reader().buffered(),responses)
            assertEquals(inner,text)
            val result = read(text).solution!!
            assertEquals(matrix,result.steps.single().content)
            assertTrue(result.toPasteText().contains("[1, 2; 3, 4]"))
        }
    }

    @Test fun repairMisEscapesWithoutSwallowingValidJsonControlOrUnicodeEscapes() {
        val raw = """{"steps":["a\t第一列\r换行\n再一行\u03b1\ne 0，\neq时\frac{a}{b}","$matrix"]}"""
        val r = read(raw).solution!!
        assertEquals("a\t第一列\n换行\n再一行α\\ne 0，\\neq时\\frac{a}{b}",r.steps[0].content)
        assertEquals("[1, 2; 3, 4]",formatMathPlain(r.steps[1].content))
        assertEquals("[1, 2; 3, 4]",formatMathPlain(matrix.replace("\\","\\\\")))
        assertEquals("""\frac{1}{2}""",(CoachProtocol.stem("""{"stem":"\frac{1}{2}"}""",v) as CoachReading.Clear).value)
        val fixed = CoachProtocol.repairLatexEscapesInJson(raw)
        assertEquals(fixed,CoachProtocol.repairLatexEscapesInJson(fixed))
        assertTrue(read("""{"steps":["0<a<2 且 b>1"]}""").solution!!.finalAnswer.isEmpty())
        for (bad in listOf("<script>1</script>","<a href='x'>x</a>","\\input{x}","\\href{a}{b}")) {
            assertTrue(runCatching { read("""{"steps":[${JsonPrimitive(bad)}]}""") }.isFailure)
        }
    }

    @Test fun rawAndEscapedMatrixRowsPreserveLetterAndFractionAtRowStart() {
        val letters = """\begin{pmatrix}a&b\\c&d\end{pmatrix}"""
        val fractions = """\begin{pmatrix}a&b\\\frac{1}{2}&d\end{pmatrix}"""
        for (raw in listOf(
            """{"steps":["$letters","$fractions"]}""",
            """{"steps":[${JsonPrimitive(letters)},${JsonPrimitive(fractions)}]}"""
        )) {
            val (first,second) = read(raw).solution!!.steps
            assertEquals("(a, b; c, d)",formatMathPlain(first.content))
            assertTrue(grid(second.content).rows[1][0].single() is MathSegment.Fraction)
            val fixed = CoachProtocol.repairLatexEscapesInJson(raw)
            assertEquals(fixed,CoachProtocol.repairLatexEscapesInJson(fixed))
        }
        assertTrue(PaperHintPolicy.plain("0<a<2 且 b>1"))
        assertFalse(PaperHintPolicy.plain("<script>1</script>"))
    }

    @Test fun noTruncatedGradeOrPlotAndEditableWrappingKeepsCodePoints() {
        val result = read("""{"steps":[${JsonPrimitive("甲".repeat(398)+matrix)}]}""").solution!!
        assertTrue(result.finalAnswer.isBlank())
        assertTrue(result.steps.last().content.endsWith(matrix))
        assertTrue(runCatching { read("""{"steps":[${JsonPrimitive("甲".repeat(3990)+matrix)}]}""") }.isFailure)
        assertTrue(runCatching { read("""{"elements":[{"type":"curve","expr":"x${" ".repeat(159)}+1"}]}""",InkAction.VISUAL) }.isFailure)
        val text = "行一 ℝ，𝔽 αβγ \n" + formatMathPlain(matrix)
        val wrapped = wrapCoachPlain(text,4f) { it.length.toFloat() }
        assertEquals(text.replace("\n",""),wrapped.replace("\n",""))
        assertTrue(wrapped.lines().all { it.length <= 4 && it.firstOrNull()?.isLowSurrogate() != true })
        val preview = coachMathPreview("求矩阵 "+matrix,9)
        assertFalse(coachMathPreview("矩阵        "+matrix,11).contains("["))
        assertFalse(preview.contains("["))
        assertFalse(preview.contains("begin"))
        assertTrue(preview.length <= 9)
    }

    @Test fun hintsRejectDisguisedAnswersButKeepScaffoldsAndVisibleStageNames() {
        for (leak in listOf("答案就是4","x=42","\\boxed{4}","所以答案是4","选项A","4","令 x = 12","x=3+□")) {
            assertTrue(leak,runCatching {
                read("""{"hints":["先看左侧",${JsonPrimitive(leak)}]}""",InkAction.HINT)
            }.isFailure)
        }
        val ov = read("""{"stem":"解方程2x+3=11","hints":["观察左侧","观察左侧。","核对加号","2x=11−□"]}""",InkAction.NEXT_STEP).overlays.single()
        assertEquals(3,ov.hintCount)
        assertEquals("观察",ov.hintStageAt(1))
        assertEquals("试填一步",ov.hintStageAt(3))
        assertEquals("2x=11−□",ov.hintAt(3))
        val hint = "观察这一行\n"+matrix
        assertEquals(hint,read("""{"hints":[${JsonPrimitive(hint)}]}""",InkAction.HINT).overlays.single().hintAt(1))
    }
}
