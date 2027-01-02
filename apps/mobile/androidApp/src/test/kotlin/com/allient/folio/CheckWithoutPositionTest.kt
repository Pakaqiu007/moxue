package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CheckWithoutPositionTest {
    private val version = InkVersion(InkQuestion("fixture", "p", "q"), 1)
    private val area = InkRect(.1f,.2f,.9f,.8f)
    private val sheet = InkSheet(version,area,1f,emptyList(),emptyList(),hasContent=true)
    private val reply = """{"stem":"检查等式 2+3=6","problemType":"加法","summary":"求和多算了 1。",
        "errors":[{"id":1,"type":"error","shortTip":"和应为 5，写成了 6。","detail":"2+3=5，多算了 1。","knowledgeTag":"加法"},
        {"id":2,"type":"consequence","dependsOnStep":1}],"mistakeTags":["加法"]}"""
    private fun parse(raw:String) = (CoachProtocol.regionReport(raw,sheet,InkAction.CHECK) as CoachReading.Clear).value

    @Test fun missingPositionNeverProvidesALineLocationOrGrade() {
        for (field in listOf("", """"box":null,""" , """"box":[22,31,240,300],""")) {
            val r=parse(reply.replace(""""shortTip":""",field+""""shortTip":"""))
            assertTrue(r.hasValidErrorGraph(version))
            assertEquals(listOf(null,1),r.overlays.map { it.dependsOnStep })
            assertEquals("和应为 5，写成了 6。",r.firstError!!.shortTip)
            assertTrue(r.overlays.all { it.box.regionOnly && it.box.bounds==area && it.normalizedBox==null })
            assertNull(r.firstError!!.project(version,InkViewport(0f,0f,1200f,848f)))
            assertFalse(r.canShowPass(version))
            assertFalse(r.canArchive(version))
            assertNull(r.practiceStatus(version))
        }
    }

    @Test fun missingDependentLocationDoesNotEraseTheLocatedCause() {
        val r=parse(reply.replace(""""shortTip":""",""""box":[0.1,0.2,0.6,0.4],"shortTip":"""))
        assertFalse(r.firstError!!.box.regionOnly)
        assertNotNull(r.firstError!!.project(version,InkViewport(0f,0f,1200f,848f)))
        assertTrue(r.overlays.last().box.regionOnly)
        assertFalse(r.canShowPass(version))
        assertFalse(r.canArchive(version))
    }

    @Test fun missingCoordinatesCannotBypassEvidenceOrDependencyChecks() {
        assertTrue(parse(reply.replace("求和多算了 1。","看不清原式。")).overlays.isEmpty())
        assertTrue(runCatching { parse(reply.replace(""""dependsOnStep":1""",""""dependsOnStep":3""")) }.isFailure)
        val v2=reply.replace("{\"stem\"","{\"checkVersion\":2,\"status\":\"errors\",\"coverage\":\"complete\",\"stem\"")
        assertTrue(parse(v2).overlays.isEmpty())
    }
}
