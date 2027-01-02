package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class FocusRulesTest {
    private fun seed(id:String,d:Int)=FocusRules.Fact(id,d,"seed")
    @Test fun causeAndSpacing(){
        val events=listOf(seed("a",20))
        val first=FocusRules.rank("没方向",events,20)
        val typo=FocusRules.rank("抄写笔误",events,20)
        assertTrue(first.score>typo.score)
        assertEquals(first, FocusRules.rank("没方向",events+events,20))
        assertTrue(FocusRules.rank("抄写笔误",events+seed("b",21),21).score>typo.score)
        assertFalse(FocusRules.rank("说不准",events,20).active)
        assertEquals(listOf("短练"),FocusRules.steps("抄写笔误",0))
        assertEquals(3,FocusRules.steps("没方向",0).size)
        val clean=FocusRules.Fact("a",21,"checked","correct","独立迁移","a1")
        val assisted=FocusRules.rank("没方向",events+clean.copy(kind="help"),21)
        val independent=FocusRules.rank("没方向",events+clean,21)
        assertTrue(independent.score<assisted.score)
        assertEquals(0,FocusRules.rank("没方向",events+clean.copy(kind="self"),21).wins)
        assertEquals(0,FocusRules.rank("没方向",events+clean.copy(form="原题"),21).wins)
        assertEquals(1,FocusRules.rank("没方向",events+clean+clean.copy(day=24),24).wins)
        val more=events+clean+clean.copy(day=24,attempt="new")
        assertFalse(FocusRules.rank("没方向",more,24).active)
        assertTrue(FocusRules.rank("没方向",more,31).active)
    }
    @Test fun previouslyObservedSquareErrors(){
        for((a,b) in listOf(5 to 9,7 to 13)){
            val y=a*a
            assertTrue(runCatching{ExerciseGuard.verify("cue",a,b,y,y)}.isFailure)
            assertTrue(runCatching{ExerciseGuard.verify("cue",a,b,a,y+1)}.isFailure)
            assertEquals(y,ExerciseGuard.verify("cue",a,b,a,y).answer)
        }
        for((t,n) in mapOf("copy" to listOf(8,6,-6,-6),"force" to listOf(12,7,5,5),
            "choice" to listOf(9,20,81,-61),"rectangle" to listOf(11,1,11,121),
            "sum" to listOf(4,3,4,32),"calc" to listOf(8,6,-6,2))){
            val (a,b,m,y)=n
            assertEquals(y,ExerciseGuard.verify(t,a,b,m,y).answer)
            assertTrue(runCatching{ExerciseGuard.verify(t,a,b,m+1,y)}.isFailure)
            assertTrue(runCatching{ExerciseGuard.verify(t,a,b,m,y+1)}.isFailure)
        }
    }
}
