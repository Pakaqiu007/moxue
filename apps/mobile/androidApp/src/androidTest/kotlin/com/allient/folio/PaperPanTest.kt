package com.allient.folio

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class PaperPanTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun page() = InkCanvasView(inst.targetContext) {}.apply {
        freePan = true
        fingerDrawing = false
        singlePageFingerSwipeEnabled = true
        pageWidthPx = 500
        layout(0, 0, 1000, 800)
    }

    private fun InkCanvasView.drag(two: Boolean) {
        val start = SystemClock.uptimeMillis()
        var time = start
        fun send(action:Int, dx:Float, dy:Float, count:Int) {
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id=i;toolType=MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = 390f + i*180f + dx; y = 370f + dy; pressure = 1f; size = .02f
            } }
            val e = MotionEvent.obtain(start,time,action,count,props,coords,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
            try { dispatchTouchEvent(e) } finally { e.recycle() }
            time += 16
        }
        send(MotionEvent.ACTION_DOWN,0f,0f,1)
        if(two) send(MotionEvent.ACTION_POINTER_DOWN or 256,0f,0f,2)
        for(i in 1..10) send(MotionEvent.ACTION_MOVE,12f*i,5f*i,if(two)2 else 1)
        if(two) send(MotionEvent.ACTION_POINTER_UP or 256,120f,50f,2)
        send(MotionEvent.ACTION_UP,120f,50f,1)
    }

    @Test fun singleFingerMovesSmallPageAndResetRestoresFit() = inst.runOnMainSync {
        val view = page()
        assertEquals(250f,view.documentPanX,.1f)
        view.drag(false)
        assertEquals(370f,view.documentPanX,.1f)
        assertEquals(.375f,view.viewportCenterY,.001f)
        view.layout(0,0,850,800)
        assertEquals(370f,view.documentPanX,.1f)
        view.resetViewport()
        assertEquals(175f,view.documentPanX,.1f)
        assertEquals(.5f,view.viewportCenterY,.001f)
        assertTrue(view.strokes.isEmpty())
    }

    @Test fun twoFingerDragDoesNotTurnPage() = inst.runOnMainSync {
        val view = page()
        var turns = 0
        view.onPageDrag = { _,_ -> turns++ }
        view.drag(true)
        assertEquals(0,turns)
        assertEquals(370f,view.documentPanX,.1f)
        view.freePan = false
        assertEquals(250f,view.documentPanX,.1f)
        assertEquals(.5f,view.viewportCenterY,.001f)
    }

    @Test fun sharedPageKeepsHorizontalOffset() = inst.runOnMainSync {
        val view = InkCanvasView(inst.targetContext) {}
        view.documentZoom = true
        view.freePan = true
        view.applyDocumentViewport(.6f,75f)
        view.layout(0,0,1000,800)
        assertEquals(75f,view.documentPanX,.1f)
        view.applyDocumentViewport(.6f,400f)
        assertEquals(400f,view.documentPanX,.1f)
        assertEquals(0f,view.takeDocumentShift(),.1f)
    }

    @Test fun keepPaperReachableAtBothEnds() {
        assertEquals(-552f,paperOffset(-3000f,1000f,600f,48f),.1f)
        assertEquals(952f,paperOffset(3000f,1000f,600f,48f),.1f)
        assertEquals(-10f,paperOffset(-99f,100f,20f,48f),.1f)
    }
}
