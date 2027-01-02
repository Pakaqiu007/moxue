package com.allient.folio

import kotlinx.coroutines.ensureActive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import java.io.File
import kotlin.math.roundToInt

/** Origin of the live view in the overlay's coordinate space. Re-evaluate on zoom, pan or scroll. */
internal fun InkCanvasView.inkViewport(left: Float = 0f, top: Float = 0f): InkViewport {
    return paperViewport(left, top)
}

internal fun QuestionPictures.coachStem(id: String) = InkStem.Picture { withContext(historyIO) { read(id) } }

/**
 * Renders the selected document [area] 1:1 faithfully using [NotebookRenderer.drawPage]
 * (including paper color, template, PDF/images, texts, blocks, and strokes — NO Android system screenshot,
 * NO strip re-stacking!).
 *
 * When [withRuler] is true, draws a subtle 0..10 normalized coordinate ruler strictly inside a narrow
 * outer border padding outside the inner content rect, NEVER shifting or altering any inner pixel.
 */
internal fun renderCoachRegionBitmap(
    page: NotebookPage,
    area: InkRect,
    aspect: Float,
    filesDir: File?,
    withRuler: Boolean = false,
    maxEdgePx: Int = 1680,
): Bitmap {
    require(aspect.isFinite() && aspect > 0f)
    val layout = InkSheet(
        version = InkVersion(InkQuestion("r", page.id, "r"), 0),
        area = area,
        aspect = aspect,
        strokes = emptyList(),
        steps = emptyList(),
        page = page,
    ).regionLayout(maxEdgePx, withRuler)

    val bitmap = Bitmap.createBitmap(layout.totalWidth, layout.totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paperArgb = PagePaper.argb(page.paperColor)

    if (withRuler) {
        canvas.drawColor(Color.rgb(245, 247, 250))
    } else {
        canvas.drawColor(paperArgb)
    }

    // Draw the exact 1:1 inner region strictly inside [contentLeft..contentRight, contentTop..contentBottom].
    val fullPageW = (layout.contentWidth / area.width.coerceAtLeast(1e-4f)).roundToInt().coerceIn(1, 20000)
    val fullPageH = (fullPageW * aspect).roundToInt().coerceAtLeast(1)
    val scaleX = layout.contentWidth / (area.width * fullPageW)
    val scaleY = layout.contentHeight / (area.height * fullPageH)

    // Pre-resolve high-res page/PDF images so tight crops on PDF-backed pages never sample a stale low-res cache entry.
    val visibleLayers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    val resolvedImages: Map<String, Bitmap>? = page.images
        .filter { it.layerId in visibleLayers }
        .map { it.path }
        .distinct()
        .takeIf { it.isNotEmpty() }
        ?.mapNotNull { path ->
            NotebookImageStore.get(path, filesDir, allowDecode = true, maxEdge = 2400)?.let { path to it }
        }
        ?.toMap()
        ?.takeIf { it.isNotEmpty() }

    canvas.save()
    canvas.clipRect(
        layout.contentLeft,
        layout.contentTop,
        layout.contentLeft + layout.contentWidth,
        layout.contentTop + layout.contentHeight,
    )
    // Fill actual paper color first so infinite paper (inf-*) and dark paper preserve white ink legibility 1:1.
    canvas.drawColor(paperArgb)
    canvas.translate(layout.contentLeft.toFloat(), layout.contentTop.toFloat())
    canvas.scale(scaleX, scaleY)
    canvas.translate(-area.left * fullPageW, -area.top * fullPageH)
    NotebookRenderer.drawPage(
        canvas = canvas,
        page = page,
        width = fullPageW,
        height = fullPageH,
        filesDir = filesDir,
        allowImageDecode = true,
        imageBitmaps = resolvedImages,
        drawBackground = true,
        covers = false,
    )
    // Never let a paper re-render uncover a masked answer, including the corners and translucent fills.
    val coverPaint = Paint().apply { color = paperArgb or Color.BLACK }
    for (block in page.blocks) {
        if (block.kind != InkBlock.Cover || block.layerId !in visibleLayers) continue
        canvas.drawRect(block.x * fullPageW, block.y * fullPageH,
            (block.x + block.width) * fullPageW, (block.y + block.height) * fullPageH, coverPaint)
    }
    canvas.restore()

    if (withRuler) {
        drawOuterRuler(canvas, layout)
    }
    return bitmap
}

private fun drawOuterRuler(canvas: Canvas, layout: InkRegionLayout) {
    val left = layout.contentLeft.toFloat()
    val top = layout.contentTop.toFloat()
    val right = left + layout.contentWidth
    val bottom = top + layout.contentHeight

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(198, 206, 218)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(112, 126, 146)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(92, 106, 126)
        textSize = 13f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    // Hairline border around the untouched 1:1 content rect
    canvas.drawRect(left - 0.75f, top - 0.75f, right + 0.75f, bottom + 0.75f, borderPaint)

    // Subtle 0..10 ticks strictly in the outer top and left padding
    for (i in 0..10) {
        val frac = i / 10f
        val tx = left + frac * layout.contentWidth
        val ty = top + frac * layout.contentHeight
        val major = i % 2 == 0 || i == 5
        val tickLen = if (major) 7f else 4f

        // Top ruler
        canvas.drawLine(tx, top - 1f, tx, top - 1f - tickLen, tickPaint)
        if (major) {
            val labelX = tx.coerceIn(left + 6f, right - 6f)
            canvas.drawText(i.toString(), labelX, top - 10f, labelPaint)
        }

        // Left ruler
        canvas.drawLine(left - 1f, ty, left - 1f - tickLen, ty, tickPaint)
        if (major) {
            val labelY = (ty + 4.5f).coerceIn(top + 11f, bottom - 2f)
            canvas.drawText(i.toString(), left - 16f, labelY, labelPaint)
        }
    }
}

/** 1:1 faithful region bitmap for this [InkSheet]. Uses [NotebookRenderer.drawPage] when [page] is available. */
internal fun InkSheet.regionBitmap(
    filesDir: File?,
    withRuler: Boolean = false,
    maxEdgePx: Int = 1680,
): Bitmap {
    val p = page
    if (p != null) {
        return renderCoachRegionBitmap(p, area, aspect, filesDir, withRuler, maxEdgePx)
    }
    // Fallback if constructed without a NotebookPage reference (e.g. synthetic stroke-only test).
    val layout = regionLayout(maxEdgePx, withRuler)
    val bitmap = Bitmap.createBitmap(layout.totalWidth, layout.totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(if (withRuler) Color.rgb(245, 247, 250) else Color.WHITE)
    canvas.save()
    canvas.clipRect(
        layout.contentLeft,
        layout.contentTop,
        layout.contentLeft + layout.contentWidth,
        layout.contentTop + layout.contentHeight,
    )
    canvas.drawColor(Color.WHITE)
    val pageW = layout.contentWidth / area.width
    val pageH = pageW * aspect
    canvas.translate(layout.contentLeft - area.left * pageW, layout.contentTop - area.top * pageH)
    for (ink in strokes) {
        val visible = if (Color.luminance(ink.color) > .72f) ink.copy(color = Color.BLACK) else ink
        NotebookRenderer.drawStroke(canvas, visible, pageW, pageH)
    }
    canvas.restore()
    if (withRuler) drawOuterRuler(canvas, layout)
    return bitmap
}

/** Legacy numbered strip bitmap retained only for backward-compatible step-number tests. */
internal fun InkSheet.numberedBitmap(steps: List<InkStepBox>): Bitmap = inkBitmap(steps,numbered = true)

private fun InkSheet.inkBitmap(steps: List<InkStepBox>, numbered: Boolean): Bitmap {
    val crop = crop(steps)
    val bitmap = Bitmap.createBitmap(crop.width,crop.height,Bitmap.Config.ARGB_8888)
    val c = Canvas(bitmap)
    c.drawColor(Color.WHITE)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 22f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    val strokesById = strokes.associateBy { it.id }
    for (strip in crop.strips) {
        val v = strip.viewport
        val allowed = v.project(area)
        c.save()
        c.clipRect(InkCrop.MARGIN,strip.top,crop.width,strip.top + strip.height)
        c.clipRect(allowed.left,allowed.top,allowed.right,allowed.bottom)
        c.translate(v.x,v.y)
        for (id in strip.box.strokeIds) {
            val ink = strokesById.getValue(id)
            // White ink from dark paper must stay legible on the white preview.
            val visible = if (Color.luminance(ink.color) > .72f) ink.copy(color = Color.BLACK) else ink
            NotebookRenderer.drawStroke(c,visible,v.width,v.height)
        }
        c.restore()
        if (!numbered) continue
        val y = strip.top + strip.height / 2f
        paint.color = Color.rgb(28,72,158)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        c.drawCircle(26f,y,19f,paint)
        paint.style = Paint.Style.FILL
        c.drawText(strip.box.step.toString(),26f,y - (paint.ascent()+paint.descent())/2f,paint)
    }
    return bitmap
}

internal fun inkTutor(context: Context, limit: Int?, transport: CoachTransport = teacherTransport(context)): InkTutorSession {
    val app = context.applicationContext
    return InkTutorSession(
        limit = limit,
        transport = transport,
        render = { s, boxes -> withContext(Dispatchers.Default) { s.numberedBitmap(boxes).forChat() } },
        transcribe = { strokes ->
            withContext(Dispatchers.IO) {
                withTimeout(15000) { HandwritingRecognizer.readInstalled(strokes, HandwritingRecognizer.language(app)) }
            }
        },
        ocr = { sheet ->
            withContext(Dispatchers.IO) {
                val bmp = if (sheet.page != null) sheet.regionBitmap(app.filesDir, withRuler = false)
                else sheet.inkBitmap(sheet.steps, numbered = false)
                CourseOcr(app).use { it.text(bmp) }
            }
        },
        renderRegion = { s, action ->
            withContext(Dispatchers.IO) {
                val bmp = s.regionBitmap(app.filesDir, withRuler = action.usesRuler)
                val w = bmp.width
                val h = bmp.height
                InkRenderedRegion(bmp.forChat(quality = 92), w, h, action.usesRuler)
            }
        },
    )
}

/** Same active model and streaming client as ScanDialog. Reading settings is deferred until confirmation. */
internal fun teacherTransport(context: Context): CoachTransport {
    val app = context.applicationContext
    return RemoteCoachTransport { image ->
        withContext(Dispatchers.IO) {
            val vault = InkVault(app)
            val source = vault.read("current").optString("source","DeepSeek")
            val cfg = vault.read("profile-$source")
            if (!cfg.publicProfile().optBoolean("ready") || image && !cfg.acceptsCoachImages())
                throw CoachFailure(InkError.UNCONFIGURED)
            RemoteTeacher(cfg,vault)
        }
    }
}

internal class RemoteCoachTransport(
    private val resolve: suspend (image: Boolean) -> RemoteTeacher,
) : CoachTransport {
    override val supportsParameterRetry: Boolean get() = true
    override suspend fun complete(system: String, input: String, jpeg: String?) =
        streamCoach(resolve(jpeg != null),system,input,jpeg)

    override suspend fun send(system: String, input: String, jpeg: String, dispatch: () -> Unit): String {
        if (!jpeg.startsWith("data:image/")) throw CoachFailure(InkError.IMAGE)
        return streamCoach(resolve(true),system,input,jpeg,dispatch)
    }
}

internal suspend fun streamCoach(provider: TeachingProvider, system: String, input: String, jpeg: String?,
                                 dispatch: () -> Unit = {}): String {
    val visible=StringBuffer()
    return try { withTimeout(60000) {
        suspendCancellableCoroutine { pending ->
            val io = Dispatchers.IO.asExecutor()
            pending.invokeOnCancellation { io.execute { try { provider.stop() } catch (_: Exception) { /* Cancelled */ } } }
            io.execute {
                if (!pending.isActive) return@execute
                pending.resumeWith(runCatching {
                    val messages = JSONArray().put(jo("role" to "user","content" to input))
                    val instructions = if (system == CoachProtocol.HINT || system == CoachProtocol.CHECK) {
                        val steps = org.json.JSONObject(input).optJSONArray("steps")
                        if (steps != null && steps.length() > 0) {
                            CoachProtocol.instruction(system, List(steps.length()) { steps.getInt(it) })
                        } else system
                    } else system
                    val coachAction = when (system) {
                        CoachProtocol.SOLVE -> InkAction.SOLVE.name
                        CoachProtocol.REGION_HINT, CoachProtocol.HINT -> InkAction.HINT.name
                        CoachProtocol.VISUAL -> InkAction.VISUAL.name
                        CoachProtocol.NEXT_STEP -> InkAction.NEXT_STEP.name
                        CoachProtocol.REGION_CHECK, CoachProtocol.CHECK -> InkAction.CHECK.name
                        else -> runCatching { org.json.JSONObject(input).optString("mode").uppercase() }.getOrDefault("")
                    }
                    val request = jo("system" to instructions,"messages" to messages,"textOnly" to true,
                        "studyScan" to true,"inkCoach" to true,"coachAction" to coachAction)
                    if (jpeg != null) request.put("image",jpeg)
                    val text = StringBuilder()
                    val collect: (String) -> Unit = { chunk ->
                        if (!pending.isActive) throw CancellationException()
                        if(provider !is RemoteTeacher)visible.append(chunk.take((32000-visible.length).coerceAtLeast(0)))
                        if (chunk.length > 32000 - text.length) throw CoachFailure(InkError.INCOMPLETE)
                        text.append(chunk)
                    }
                    try {
                        if (provider is RemoteTeacher) provider.stream(request,dispatch,collect){visible.append(it)}
                        else provider.stream(request,collect)
                    } catch (_: java.net.SocketTimeoutException) {
                        throw CoachFailure(InkError.TIMEOUT)
                    } catch (_: java.net.MalformedURLException) {
                        throw CoachFailure(InkError.PROVIDER_CONFIG)
                    } catch (_: IllegalArgumentException) {
                        throw CoachFailure(InkError.PROVIDER_CONFIG)
                    }
                    text.toString()
                })
            }
        }
    } } catch (e:Exception){
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if(visible.isNotBlank())StudyDrafts.interrupted(visible.toString()) else throw e
    }
}
