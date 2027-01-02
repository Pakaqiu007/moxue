package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachPaperCopyTest {
    private fun correction(tip: String, detail: String) =
        CoachCanvasLayout.paperCorrection(tip, detail, "符号对吗？", "符号")

    @Test fun explainTheFirstErrorWithoutReplacingItWithAGuide() {
        val tip = "化简漏掉了常数项 -3；应写成 det(A)=4x-3，而不是 4x。"
        assertEquals(tip, correction(tip, "展开式正确。"))
        assertEquals("乘积漏乘系数。应为 6y。", correction("此步有错", "乘积漏乘系数。应为 6y。"))
        val move = correction("移项漏变号", "把 +3 移到右边应变为 -3。")
        assertTrue(move, "漏变号" in move && "-3" in move && "？" !in move)
    }

    @Test fun neverCropAFormulaOrDisplayItsSourceAfterShortening() {
        for (raw in listOf(
            """分母求导前需先整体平方应写成\frac{(a+b)\sqrt{x^2+y^2}+3}{(c+d)^2}。""",
            """化简后的分子漏了一个系数，应写成 \sqrt{(a+b)^2+(c+d)^2+(e+f)^2}。""",
            "合并同类项时合并错了系数应写成P(x)=(x+y)(x-y)+x^3+3x^2y+3xy^2+y^3。",
        )) {
            val result = correction(raw, "先看分母。")
            assertEquals(raw, result)
            assertFalse(result, '\\' in CoachMathText.plain(result))
        }
    }

    @Test fun compactSolveKeepsTheRadicalAndHidesOversizeMath() {
        val title = "点到平面的距离计算"
        val mini = CoachCanvasLayout.miniBarDisplayText(title, """\sqrt{2}""", 22)
        assertEquals("$title · √2", CoachMathText.plain(mini))
        assertTrue(CoachMathText.parseSegments(mini).any { it is MathSegment.Sqrt })
        assertEquals(title, CoachCanvasLayout.miniBarDisplayText(title, """d=\frac{10}{\sqrt{50}}""", 26))
        assertEquals(title, CoachCanvasLayout.miniBarDisplayText(title, """\sqrt{2}""", 13))
    }
}
