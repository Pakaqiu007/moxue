package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.File
import java.lang.ref.WeakReference
import kotlin.math.*

internal enum class QuestionShape(val label:String) { Rect("矩形圈题"), Free("自由圈题"), Screen("截取可见笔记"), Scan("AI 扫屏背诵") }

internal data class ChatSheet(val page:NotebookPage,val x:Float,val y:Float,val width:Float,val height:Float,
                         val clip:RectF)

// Take geometry on the UI thread. Only notebook data, never a screenshot of the window, goes to the renderer.
private fun sheets(origin:Offset, pages:List<NotebookPage>, active:NotebookPage, canvas:InkCanvasView?,
                   visible:Map<String,WeakReference<InkCanvasView>>, stacked:Boolean):List<ChatSheet> {
    val found=if(stacked) visible.mapNotNull { (id,ref) ->
        val view=ref.get()?.takeIf{it.isAttachedToWindow && it.isShown} ?: return@mapNotNull null
        val page=if(id==active.id) active else pages.firstOrNull{it.id==id} ?: return@mapNotNull null
        page to view
    } else listOf(active to (canvas ?: return emptyList()))
    return found.mapNotNull { (page,view) ->
        if(view.width<=0 || view.height<=0 || !view.isAttachedToWindow)return@mapNotNull null
        val xy=IntArray(2);view.getLocationInWindow(xy)
        val left=xy[0]-origin.x;val top=xy[1]-origin.y
        val offset=view.pagePoint(0f,0f)
        val w=view.width*view.zoom;val h=w*view.pageShape
        val x=left-offset.x*w;val y=top-offset.y*h
        val clip=RectF(left,top,left+view.width,top+view.height)
        if(!view.infiniteCanvas && !clip.intersect(x,y,x+w,y+h))return@mapNotNull null
        ChatSheet(page,x,y,w,h,clip)
    }
}

// The model only sees the crop. Its output cannot specify a document or page.
internal class StudyCrop(val page: NotebookPage, val side: Boolean, val area: RectF, val visible: RectF) {
    fun boxes(json: org.json.JSONArray, layer: String): List<InkBlock> {
        require(json.length() in 1..24)
        return List(json.length()) { i ->
            val b = json.getJSONObject(i)
            fun num(name: String) = (b.get(name) as Number).toFloat().also { require(it in 0f..1f) }
            val x = num("x")
            val y = num("y")
            val w = num("width")
            val h = num("height")
            require(w >= .005f && h >= .005f && x+w <= 1.0001f && y+h <= 1.0001f)
            val rect = RectF(area.left+x*area.width(),area.top+y*area.height(),
                area.left+(x+w)*area.width(),area.top+(y+h)*area.height())
            require(rect.intersect(visible))
            InkBlock(kind=InkBlock.Cover,layerId=layer,x=rect.left,y=rect.top,width=rect.width(),height=rect.height(),
                fill=CoverFill,borderColor=CoverFill,headerRow=false,headerColumn=false)
        }
    }
}

private fun cropTarget(points:List<Offset>, layers:List<ChatSheet>, side:Boolean): StudyCrop? {
    val bounds = RectF(points.minOf { it.x },points.minOf { it.y },points.maxOf { it.x },points.maxOf { it.y })
    val sheet = layers.singleOrNull { RectF.intersects(bounds,it.clip) } ?: return null
    fun local(r: RectF) = RectF((r.left-sheet.x)/sheet.width,(r.top-sheet.y)/sheet.height,
        (r.right-sheet.x)/sheet.width,(r.bottom-sheet.y)/sheet.height)
    return StudyCrop(sheet.page,side,local(bounds),local(sheet.clip))
}

private fun renderCrop(dir:File,points:List<Offset>,sheets:List<ChatSheet>):String {
    val left=points.minOf{it.x};val top=points.minOf{it.y}
    val width=points.maxOf{it.x}-left;val height=points.maxOf{it.y}-top
    require(min(width,height)>8 && sheets.isNotEmpty())
    val ratio=min(2f,1600f/max(width,height))
    val bmp=Bitmap.createBitmap(ceil(width*ratio).toInt(),ceil(height*ratio).toInt(),Bitmap.Config.ARGB_8888)
    val c=Canvas(bmp);c.drawColor(android.graphics.Color.WHITE)
    c.scale(ratio,ratio);c.translate(-left,-top)
    val cut=Path()
    points.forEachIndexed{i,p->if(i==0)cut.moveTo(p.x,p.y)else cut.lineTo(p.x,p.y)}
    cut.close();c.clipPath(cut)
    var drawn=false
    for(s in sheets){
        c.save()
        if(c.clipRect(s.clip)){
            c.translate(s.x,s.y)
            val w=(s.width*ratio).roundToInt().coerceAtLeast(1)
            val h=(s.height*ratio).roundToInt().coerceAtLeast(1)
            c.scale(s.width/w,s.height/h)
            NotebookRenderer.drawPage(c,s.page,w,h,dir)
            drawn=true
        }
        c.restore()
    }
    require(drawn)
    return bmp.forChat()
}

/** Frozen page transform and polygon. Never recapture a different page or silently widen the selection. */
internal class ChatCrop private constructor(
    val id:String, private val path:List<Offset>, private val sheets:List<ChatSheet>,
    val preview:String
) {
    val pageId get()=sheets.singleOrNull()?.page?.id

    companion object {
        fun capture(dir:File,path:List<Offset>,layers:List<ChatSheet>):ChatCrop {
            val bounds=RectF(path.minOf{it.x},path.minOf{it.y},path.maxOf{it.x},path.maxOf{it.y})
            val involved=layers.filter{RectF.intersects(it.clip,bounds)}
            val preview=renderCrop(dir,path,involved)
            return ChatCrop(java.util.UUID.randomUUID().toString(),path.toList(),involved,preview)
        }
    }

    // Recheck the actual pixels when a participating page changed. A mark outside a
    // freehand lasso (even inside its bounding rectangle) does not invalidate the preview.
    fun reread(dir:File,notes:List<Notebook>):ChatCrop? {
        var changed=false
        val latest=sheets.map { old ->
            val page=notes.asSequence().filter { it.deletedAt==0L }.flatMap { it.pages.asSequence() }
                .singleOrNull{it.id==old.page.id} ?: return null
            if(page!==old.page) changed=true
            old.copy(page=page)
        }
        if(!changed)return this
        val image=renderCrop(dir,path,latest)
        return ChatCrop(id,path,latest,image)
    }

    fun packet(refresh:Boolean=false)=jo("type" to "file","captureId" to id,"image" to preview,
        "multi" to (sheets.size>1),"refreshed" to refresh)
}

private fun rectangle(a:Offset,b:Offset)=listOf(a,Offset(b.x,a.y),b,Offset(a.x,b.y))

@Composable
internal fun QuestionCapture(panel:StudyPanel,pages:List<NotebookPage>,page:NotebookPage,canvas:InkCanvasView?,
                             visible:Map<String,WeakReference<InkCanvasView>>,stacked:Boolean){
    val shape=panel.capture ?: return
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var origin by remember {mutableStateOf<Offset?>(null)}
    var extent by remember {mutableStateOf(Offset.Zero)}
    var points by remember(shape){mutableStateOf(emptyList<Offset>())}
    var working by remember {mutableStateOf(false)}
    fun grab(poly:List<Offset>){
        val start=origin ?: return
        if(working)return
        if(poly.size<3){points=emptyList();return}
        working=true
        val layers=sheets(start,pages,page,canvas,visible,stacked)
        scope.launch {
            try {
                if (shape == QuestionShape.Scan) {
                    val layer = layers.single { it.page.id == page.id }
                    val visible = RectF(layer.clip)
                    require(visible.intersect(0f,0f,extent.x,extent.y))
                    val rect = rectangle(Offset(visible.left,visible.top),Offset(visible.right,visible.bottom))
                    val crop = requireNotNull(cropTarget(rect,listOf(layer),panel.desk.captureSide))
                    val image = withContext(Dispatchers.IO){ renderCrop(ctx.filesDir,rect,listOf(layer)) }
                    panel.scan = ScanPreview(crop,image)
                } else {
                    val shot=withContext(Dispatchers.IO){ChatCrop.capture(ctx.filesDir,poly,layers)}
                    panel.chatCrop=shot
                    panel.show(shot.packet())
                }
                panel.capture=null
            } catch(e:CancellationException){throw e}
            catch(_:Exception){
                Toast.makeText(ctx,"请在纸面上圈出更大的区域",Toast.LENGTH_SHORT).show()
                points=emptyList()
                if((shape==QuestionShape.Screen || shape==QuestionShape.Scan))panel.capture=null
            } finally {working=false}
        }
    }
    val outline = androidx.compose.material3.MaterialTheme.colorScheme.primary
    val latestGrab by rememberUpdatedState(::grab)
    LaunchedEffect(shape,origin,extent){
        if((shape==QuestionShape.Screen || shape==QuestionShape.Scan) && origin!=null && extent!=Offset.Zero)grab(rectangle(Offset.Zero,extent))
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned {
        origin=it.positionInWindow();extent=Offset(it.size.width.toFloat(),it.size.height.toFloat())
    }.background(outline.copy(alpha = .063f))){
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(shape,working,extent){
            if(!working && shape!=QuestionShape.Scan)detectDragGestures(
                onDragStart={points=listOf(it)},
                onDragEnd={latestGrab(points)},onDragCancel={points=emptyList()}
            ){change,_->
                change.consume()
                val p=Offset(change.position.x.coerceIn(0f,extent.x),change.position.y.coerceIn(0f,extent.y))
                if(points.isNotEmpty())points=if(shape==QuestionShape.Rect)rectangle(points.first(),p)
                    else if((p-points.last()).getDistance()>1f && points.size<4000)points+p else points
            }
        }){
            if(points.size>1){
                val path=androidx.compose.ui.graphics.Path()
                points.forEachIndexed{i,p->if(i==0)path.moveTo(p.x,p.y)else path.lineTo(p.x,p.y)}
                path.close()
                drawPath(path,outline.copy(alpha = .11f))
                drawPath(path,outline,style=Stroke(2.dp.toPx()))
            }
        }
        Surface(Modifier.align(Alignment.TopCenter).padding(8.dp),shape=RoundedCornerShape(22.dp),shadowElevation=3.dp){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(if(working)"正在裁剪…" else shape.label+" · 拖动选择",Modifier.padding(start=14.dp),fontSize=12.sp)
                TextButton({panel.capture=null}){Text("取消")}
            }
        }
    }
}
