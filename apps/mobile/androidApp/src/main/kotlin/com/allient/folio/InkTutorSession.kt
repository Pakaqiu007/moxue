package com.allient.folio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class CoachFailure(val error: InkError) : Exception()

/** One session per editor, shared across pages. Limit counts attempted image requests including retries. */
internal class InkTutorSession(
    limit: Int?,
    private val transport: CoachTransport,
    private val render: suspend (InkSheet,List<InkStepBox>) -> String,
    private val transcribe: suspend (List<InkStroke>) -> String,
    private val ocr: (suspend (InkSheet) -> String)? = null,
    private val renderRegion: (suspend (InkSheet, InkAction) -> InkRenderedRegion)? = null,
) : InkTutor {
    init { require(limit == null || limit >= 0) }
    private var limit = limit

    /** A mode change never resets usage. Each subsequent image rechecks the current cap. */
    @Synchronized fun setLimit(value: Int?) {
        require(value == null || value >= 0)
        limit = value
    }

    private data class Key(
        val question: InkQuestion,
        val action: InkAction,
        val stem: String,
        val regionMode: Boolean,
        val area: InkRect,
        val aspect: Float,
        val contentDigest: Long,
        val mapping: List<Pair<Int,List<String>>>,
        val ink: List<InkStroke>,
    )

    private var revision = -1L
    private var sheet: InkSheet? = null
    private var pending: InkPreview? = null
    private var used = 0
    private var busy = false
    private val stems = linkedMapOf<InkQuestion,String>()
    private val reports = linkedMapOf<Key,InkReport>()
    override val budget get() = synchronized(this) { InkBudget(used,limit,busy) }
    /** An explicit clear followed by Check is a fresh check, even on unchanged ink.
     * Keep unrelated hints and solutions, and never reset the image budget. */
    @Synchronized fun forgetCheck(question: InkQuestion) {
        reports.keys.removeAll { it.question == question && it.action == InkAction.CHECK }
    }
    @Synchronized fun hasRecognizedStem(question: InkQuestion) = question in stems

    /** Call synchronously on edit, erasure, focus change or navigation. Never waits for network IO. */
    @Synchronized override fun invalidate(revision: Long) {
        if (revision <= this.revision) return
        this.revision = revision
        sheet = null
        pending = null
    }

    /** Compute inkSheet off main. Discard an older computation that finished after the next edit. */
    @Synchronized override fun bind(snapshot: InkSheet): Boolean {
        if (snapshot.version.revision < revision || snapshot.version.revision < 0) return false
        if (snapshot.version.revision == revision && sheet != null) return sheet == snapshot
        invalidate(snapshot.version.revision)
        sheet = snapshot
        return true
    }

    private fun stale(): Nothing = throw CoachFailure(InkError.STALE)
    @Synchronized private fun active(s: InkSheet) {
        if (sheet !== s) stale()
    }

    private fun usesRegionProtocol(request: InkRequest): Boolean =
        request.stem is InkStem.Region ||
            request.action == InkAction.SOLVE ||
            request.action == InkAction.VISUAL ||
            request.action == InkAction.NEXT_STEP

    private suspend fun run(
        version: InkVersion,
        allowNonStrokeContent: Boolean,
        block: suspend (InkSheet) -> InkResult,
    ): InkResult {
        val s = synchronized(this) {
            val selected = sheet?.takeIf { it.version == version } ?: return InkResult.Failed(InkError.STALE)
            if (busy) return InkResult.Failed(InkError.BUSY)
            val empty = if (allowNonStrokeContent) !selected.hasContent else selected.steps.isEmpty()
            if (empty) return InkResult.Failed(InkError.EMPTY)
            busy = true
            selected
        }
        try {
            val result = try { block(s) }
            catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                InkResult.Failed(InkError.TIMEOUT)
            }
            catch (e: CancellationException) { throw e }
            catch (e: CoachFailure) { InkResult.Failed(e.error) }
            catch (_: Exception) { InkResult.Failed(InkError.TRANSPORT) }
            return synchronized(this) { if (sheet === s) result else InkResult.Failed(InkError.STALE) }
        } finally { synchronized(this) { busy = false } }
    }

    private fun InkSheet.legacyKey(action: InkAction, text: String, boxes: List<InkStepBox>) =
        Key(version.question, action, text, false, area, aspect, 0L, boxes.map { it.step to it.strokeIds }, selectedInk(boxes))

    private fun InkSheet.regionKey(action: InkAction, contextStem: String) =
        Key(version.question, action, contextStem, true, area, aspect, contentDigest, emptyList(), strokes)

    private fun remaining(required: Int) {
        val cap = limit ?: return
        if (cap - used < required) throw CoachFailure(InkError.BUDGET)
    }

    override suspend fun prepare(request: InkRequest) = run(
        version = request.version,
        allowNonStrokeContent = usesRegionProtocol(request),
    ) { s ->
        synchronized(this) { pending = null }
        if (usesRegionProtocol(request)) {
            prepareRegion(s, request)
        } else {
            prepareLegacy(s, request)
        }
    }

    private suspend fun prepareRegion(s: InkSheet, request: InkRequest): InkResult {
        if (request.canSendRegion?.invoke(s.area) == false) stale()
        val contextText = when (val stem = request.stem) {
            is InkStem.Region -> stem.contextText
            is InkStem.Text -> stem.value
            is InkStem.Picture -> synchronized(this) { stems[s.version.question] }
        }
        val needsStemRead = request.stem is InkStem.Picture && contextText == null
        if (request.action != InkAction.NEXT_STEP && !needsStemRead && !(request.forceSolve && request.action == InkAction.SOLVE)) {
            val hit = synchronized(this) { reports[s.regionKey(request.action, contextText.orEmpty())] }
            if (hit != null) {
                val rebound = hit.overlays.map { o ->
                    val reboundBox = o.normalizedBox?.let { s.resolveBox(it, o.box.step) } ?: o.box.copy(version = s.version)
                    o.copy(box = reboundBox)
                }
                return InkResult.Ready(hit.copy(version = s.version, overlays = rebound), true)
            }
        }
        synchronized(this) { active(s); remaining(if (needsStemRead) 2 else 1) }
        val picture = if (!needsStemRead) null else try {
            (request.stem as InkStem.Picture).jpeg() ?: throw CoachFailure(InkError.MISSING_STEM)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.MISSING_STEM) }

        val rendered = try {
            val renderer = renderRegion
            if (renderer != null) {
                renderer(s, request.action)
            } else {
                val fallbackJpeg = render(s, s.steps.take(32))
                InkRenderedRegion(fallbackJpeg, 0, 0, request.action.usesRuler)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.IMAGE) }

        if (request.canSendRegion?.invoke(s.area) == false) stale()
        val preview = InkPreview(
            request = request,
            steps = s.steps,
            answerJpeg = rendered.jpeg,
            stemJpeg = picture,
            stemText = contextText,
            hasRuler = rendered.hasRuler,
            regionWidth = rendered.width,
            regionHeight = rendered.height,
        )
        synchronized(this) { active(s); pending = preview }
        return InkResult.Preview(preview)
    }

    private suspend fun prepareLegacy(s: InkSheet, request: InkRequest): InkResult {
        val boxes = s.select(request.action)
        if (boxes.size > 32) throw CoachFailure(InkError.TOO_MANY_STEPS)
        val text = (request.stem as? InkStem.Text)?.value ?: synchronized(this) { stems[s.version.question] }
        val hit = text?.let { synchronized(this) { reports[s.legacyKey(request.action,it,boxes)] } }
        if (hit != null) {
            val mapped = hit.overlays.map { o -> o.copy(box = boxes.single { it.step == o.box.step }) }
            return InkResult.Ready(hit.copy(version = s.version,overlays = mapped),true)
        }
        synchronized(this) { active(s); remaining(if (text == null) 2 else 1) }
        val picture = if (text != null) null else try {
            (request.stem as InkStem.Picture).jpeg() ?: throw CoachFailure(InkError.MISSING_STEM)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.MISSING_STEM) }
        val answer = try { render(s,boxes) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.IMAGE) }
        val preview = InkPreview(request,boxes,answer,picture,text)
        synchronized(this) { active(s); pending = preview }
        return InkResult.Preview(preview)
    }

    private suspend fun <T> send(
        s: InkSheet, system: String, input: String, jpeg: String,
        canSendRegion: ((InkRect) -> Boolean)? = null, parse: (String) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        if (canSendRegion?.invoke(s.area) == false) stale()
        val context = currentCoroutineContext()
        var attempts = 0
        val raw = transport.send(system,input,jpeg) {
            context.ensureActive()
            if (canSendRegion?.invoke(s.area) == false) stale()
            synchronized(this) {
                active(s)
                // One compatibility fallback after an explicit thinking-parameter
                // rejection. Every physical image POST rechecks revision and budget.
                if (attempts >= 2 || attempts > 0 && !transport.supportsParameterRetry) stale()
                remaining(1)
                attempts++
                used++
            }
        }
        currentCoroutineContext().ensureActive()
        active(s)
        return try { parse(raw) }
        catch (e: CoachFailure) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.INVALID_RESPONSE) }
    }

    override suspend fun confirm(preview: InkPreview) = run(
        version = preview.request.version,
        allowNonStrokeContent = usesRegionProtocol(preview.request),
    ) { s ->
        if (usesRegionProtocol(preview.request)) {
            confirmRegion(s, preview)
        } else {
            confirmLegacy(s, preview)
        }
    }

    private suspend fun confirmRegion(s: InkSheet, preview: InkPreview): InkResult {
        val needsStemRead = preview.stemJpeg != null && preview.stemText == null
        synchronized(this) {
            if (pending !== preview) stale()
            pending = null
            remaining(if (needsStemRead) 2 else 1)
        }
        val contextText = if (!needsStemRead) preview.stemText else {
            when (val reading = send(s, CoachProtocol.STEM, "转写题干", requireNotNull(preview.stemJpeg)) {
                try { CoachProtocol.stem(it, s.version) }
                catch (e: CoachFailure) { throw e }
                catch (_: Exception) { throw CoachFailure(InkError.BAD_STEM) }
            }) {
                is CoachReading.Unclear -> return reading.review
                is CoachReading.Clear -> reading.value.also {
                    synchronized(this) {
                        active(s)
                        stems[s.version.question] = it
                        if (stems.size > 16) stems.remove(stems.keys.first())
                    }
                }
            }
        }
        val action = preview.request.action
        val forceSolve = preview.request.forceSolve && action == InkAction.SOLVE
        val system = CoachProtocol.regionSystem(action, forceSolve)
        val input = CoachProtocol.regionInput(action, contextText, forceSolve, preview.request.scan)
        val report = when (val reading = send(s, system, input, preview.answerJpeg, preview.request.canSendRegion) {
            StudyDrafts.presentation(it,s,action,contextText) { text ->
                CoachProtocol.regionReport(text, s, action, contextText, preview.request.scan?.history.orEmpty())
            }
        }) {
            is CoachReading.Unclear -> return reading.review
            is CoachReading.Clear -> reading.value
        }
        if ((action == InkAction.HINT || action == InkAction.NEXT_STEP) && report.overlays.single().usesTemplate) {
            throw CoachFailure(InkError.NO_SPECIFIC_HINT)
        }
        synchronized(this) {
            active(s)
            if (!report.incomplete && action != InkAction.NEXT_STEP && report.reusable()) reports[s.regionKey(action, contextText.orEmpty())] = report
            if (reports.size > 16) reports.remove(reports.keys.first())
        }
        return InkResult.Ready(report, false)
    }

    private suspend fun confirmLegacy(s: InkSheet, preview: InkPreview): InkResult {
        synchronized(this) {
            if (pending !== preview) stale()
            pending = null
            // The user may have reduced the limit while inspecting the preview.
            remaining(if (preview.stemText == null) 2 else 1)
        }
        val text = preview.stemText ?: when (val reading = send(s,CoachProtocol.STEM,"转写题干",requireNotNull(preview.stemJpeg)) {
            try { CoachProtocol.stem(it,s.version) }
            catch (e: CoachFailure) { throw e }
            catch (_: Exception) { throw CoachFailure(InkError.BAD_STEM) }
        }) {
            is CoachReading.Unclear -> return reading.review
            is CoachReading.Clear -> reading.value.also {
                synchronized(this) {
                    active(s)
                    stems[s.version.question] = it
                    if (stems.size > 16) stems.remove(stems.keys.first())
                }
            }
        }
        val action = preview.request.action
        val system = if (action == InkAction.HINT) CoachProtocol.HINT else CoachProtocol.CHECK
        val report = when (val reading = send(s,system,CoachProtocol.input(text,preview.steps),preview.answerJpeg) {
            StudyDrafts.presentation(it,s,action,text){ content -> CoachProtocol.report(content,s.version,action,text,preview.steps) }
        }) {
            is CoachReading.Unclear -> return reading.review
            is CoachReading.Clear -> reading.value
        }
        if (action == InkAction.HINT && report.overlays.single().usesTemplate)
            throw CoachFailure(InkError.NO_SPECIFIC_HINT)
        synchronized(this) {
            active(s)
            if (report.reusable()) reports[s.legacyKey(action,text,preview.steps)] = report
            if (reports.size > 16) reports.remove(reports.keys.first())
        }
        return InkResult.Ready(report,false)
    }

    // A doubtful response must not trap a manual retry in the cache.
    private fun InkReport.reusable() = !incomplete && reference.isBlank() && (action != InkAction.CHECK || practiceStatus(version) != null)

    private suspend fun localText(read: suspend () -> String): String = try {
        read().trim()
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        ""
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { "" }

    override suspend fun offline(version: InkVersion) = run(version, allowNonStrokeContent = true) { s ->
        // The handwriting recognizer receives complete strokes. At a cut or mask use the clipped raster only.
        if (s.strokes.isNotEmpty() && s.page?.blocks?.none { it.kind == InkBlock.Cover } != false &&
            s.strokes.all { it.bounds.run {
                left >= s.area.left && right <= s.area.right && top >= s.area.top && bottom <= s.area.bottom
            } }) {
            val text = localText { transcribe(s.strokes) }
            if (text.isNotEmpty()) return@run InkResult.Offline(version, text)
            currentCoroutineContext().ensureActive()
            active(s)
        }
        val fallback = ocr ?: throw CoachFailure(InkError.OFFLINE_UNAVAILABLE)
        if (s.page == null && s.steps.size > 32) throw CoachFailure(InkError.TOO_MANY_STEPS)
        val recognized = localText { fallback(s) }
        if (recognized.isEmpty()) throw CoachFailure(InkError.OFFLINE_UNAVAILABLE)
        InkResult.Offline(version, recognized, InkOfflineSource.OCR)
    }
}
