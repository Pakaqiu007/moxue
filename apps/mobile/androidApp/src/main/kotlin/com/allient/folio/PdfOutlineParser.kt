package com.allient.folio

import android.os.ParcelFileDescriptor
import io.legere.pdfiumandroid.PdfiumCore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

/**
 * Pure-Kotlin PDF `/Outlines` (table-of-contents) parser supporting:
 * - Multi-level nested outline trees (`/First`, `/Next`, `/Title`)
 * - Direct `/Dest` arrays, indirect `/Dest` refs, `/A << /S /GoTo /D ... >>`, and named `/Dests`
 * - Compressed `/ObjStm` object streams (`FlateDecode`)
 * - UTF-16BE (BOM `FE FF`), UTF-8 (BOM `EF BB BF`), hex strings `<...>`, literal strings `(...)`, and PDFDocEncoding
 *
 * Works both on Android (as fallback when Pdfium is unavailable or returns empty) and in pure JVM unit tests.
 */
internal object PdfOutlineParser {
    private const val MAX_DEPTH = 32
    private const val MAX_NODES = 5_000

    fun parse(bytes: ByteArray): List<DocOutlineNode> {
        if (bytes.size < 8) return emptyList()
        val text = String(bytes, Charsets.ISO_8859_1)
        if (!text.contains("%PDF-")) return emptyList()

        val objects = HashMap<Int, String>(256)
        parseTopLevelObjects(bytes, text, objects)
        expandObjectStreams(bytes, text, objects)

        val rootObj = findRootObjNum(text, objects) ?: return emptyList()
        val catalog = objects[rootObj] ?: return emptyList()
        val outlinesRef = extractRef(catalog, "Outlines") ?: return emptyList()
        val outlinesDict = objects[outlinesRef] ?: return emptyList()
        val firstItem = extractRef(outlinesDict, "First") ?: return emptyList()

        val pageIndexByObj = buildPageIndexMap(catalog, objects)
        if (pageIndexByObj.isEmpty()) return emptyList()
        val namedDests = buildNamedDests(catalog, objects)

        var count = 0
        val visited = HashSet<Int>()
        fun walkSiblings(startRef: Int?, prefix: String, depth: Int): List<DocOutlineNode> {
            if (startRef == null || depth > MAX_DEPTH || count >= MAX_NODES) return emptyList()
            val result = mutableListOf<DocOutlineNode>()
            var cur: Int? = startRef
            var idx = 0
            while (cur != null && count < MAX_NODES) {
                if (!visited.add(cur)) break
                val body = objects[cur] ?: break
                val rawTitle = extractPdfString(body, "Title")
                val targetPage = resolveDestination(body, objects, pageIndexByObj, namedDests)
                val id = "$prefix-$idx"
                count++
                val childFirst = extractRef(body, "First")
                val children = walkSiblings(childFirst, id, depth + 1)
                val title = rawTitle?.trim().orEmpty().ifBlank { targetPage?.let { "第 ${it + 1} 页" } ?: "" }
                if (title.isNotEmpty()) {
                    result += DocOutlineNode(
                        id = id,
                        title = title,
                        pageIndex = targetPage,
                        children = children,
                    )
                }
                cur = extractRef(body, "Next")
                idx++
            }
            return result
        }
        return walkSiblings(firstItem, "pdf", 0)
    }

    private val OBJ_HEADER = Regex("""(?m)(?:^|[\r\n\s])(\d+)\s+\d+\s+obj\b""")
    private val ENDOBJ = Regex("""\bendobj\b""")

    private fun parseTopLevelObjects(bytes: ByteArray, text: String, out: MutableMap<Int, String>) {
        var match = OBJ_HEADER.find(text)
        while (match != null) {
            val objNum = match.groupValues[1].toIntOrNull()
            val start = match.range.last + 1
            val endMatch = ENDOBJ.find(text, start) ?: break
            if (objNum != null) {
                // Keep later definitions (incremental updates override earlier objects).
                out[objNum] = text.substring(start, endMatch.range.first)
            }
            match = OBJ_HEADER.find(text, endMatch.range.last + 1)
        }
    }

    private fun expandObjectStreams(bytes: ByteArray, text: String, objects: MutableMap<Int, String>) {
        val snapshot = objects.entries.toList()
        for ((_, body) in snapshot) {
            if (!body.contains("/ObjStm")) continue
            val n = extractInt(body, "N") ?: continue
            val first = extractInt(body, "First") ?: continue
            val streamBytes = extractStreamBytes(body) ?: continue
            val decoded = if (body.contains("/FlateDecode")) inflate(streamBytes) ?: continue else streamBytes
            if (first <= 0 || first > decoded.size) continue
            val header = String(decoded, 0, first, Charsets.ISO_8859_1)
            val nums = Regex("""\d+""").findAll(header).mapNotNull { it.value.toIntOrNull() }.toList()
            val pairCount = minOf(n, nums.size / 2)
            for (i in 0 until pairCount) {
                val objNum = nums[i * 2]
                val relOffset = nums[i * 2 + 1]
                val start = first + relOffset
                val end = if (i + 1 < pairCount) first + nums[(i + 1) * 2 + 1] else decoded.size
                if (start in 0 until end && end <= decoded.size && !objects.containsKey(objNum)) {
                    objects[objNum] = String(decoded, start, end - start, Charsets.ISO_8859_1)
                }
            }
        }
    }

    private fun extractStreamBytes(objBody: String): ByteArray? {
        val streamIdx = objBody.indexOf("stream")
        if (streamIdx < 0) return null
        var dataStart = streamIdx + 6
        if (dataStart < objBody.length && objBody[dataStart] == '\r') dataStart++
        if (dataStart < objBody.length && objBody[dataStart] == '\n') dataStart++
        val endIdx = objBody.lastIndexOf("endstream")
        if (endIdx <= dataStart) return null
        var dataEnd = endIdx
        while (dataEnd > dataStart && (objBody[dataEnd - 1] == '\n' || objBody[dataEnd - 1] == '\r')) dataEnd--
        return objBody.substring(dataStart, dataEnd).toByteArray(Charsets.ISO_8859_1)
    }

    private fun inflate(compressed: ByteArray): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 2)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                    if (out.size() > 16 * 1024 * 1024) return null
                }
            }
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun findRootObjNum(text: String, objects: Map<Int, String>): Int? {
        val trailerMatches = Regex("""/Root\s+(\d+)\s+\d+\s+R\b""").findAll(text).toList()
        trailerMatches.lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        return objects.entries.firstOrNull { (_, body) ->
            Regex("""/Type\s*/Catalog\b""").containsMatchIn(body)
        }?.key
    }

    private fun buildPageIndexMap(catalog: String, objects: Map<Int, String>): Map<Int, Int> {
        val pagesRef = extractRef(catalog, "Pages") ?: return emptyMap()
        val order = mutableListOf<Int>()
        val seen = HashSet<Int>()
        fun walk(ref: Int, depth: Int) {
            if (depth > 64 || !seen.add(ref)) return
            val body = objects[ref] ?: return
            val kidsArray = extractBracketArray(body, "Kids")
            if (kidsArray != null) {
                for (m in Regex("""(\d+)\s+\d+\s+R\b""").findAll(kidsArray)) {
                    m.groupValues[1].toIntOrNull()?.let { walk(it, depth + 1) }
                }
            } else if (Regex("""/Type\s*/Page\b""").containsMatchIn(body)) {
                order += ref
            }
        }
        walk(pagesRef, 0)
        return order.mapIndexed { index, objNum -> objNum to index }.toMap()
    }

    private fun buildNamedDests(catalog: String, objects: Map<Int, String>): Map<String, String> {
        val dests = HashMap<String, String>()
        // Legacy /Dests dictionary on Catalog
        extractRef(catalog, "Dests")?.let { ref ->
            objects[ref]?.let { dict ->
                for (m in Regex("""/([^\s/\[\]<>()]+)\s+(\[[^\]]*\]|\d+\s+\d+\s+R)""").findAll(dict)) {
                    dests[m.groupValues[1]] = m.groupValues[2]
                }
            }
        }
        // PDF 1.2+ /Names -> /Dests name tree
        val namesDict = extractRef(catalog, "Names")?.let(objects::get) ?: extractInlineDict(catalog, "Names")
        if (namesDict != null) {
            val destTreeRoot = extractRef(namesDict, "Dests")?.let(objects::get) ?: extractInlineDict(namesDict, "Dests")
            val seen = HashSet<Int>()
            fun walkTree(nodeBody: String, depth: Int) {
                if (depth > 32) return
                extractBracketArray(nodeBody, "Names")?.let { arr ->
                    parseNameTreePairs(arr, dests)
                }
                extractBracketArray(nodeBody, "Kids")?.let { kids ->
                    for (m in Regex("""(\d+)\s+\d+\s+R\b""").findAll(kids)) {
                        val kidRef = m.groupValues[1].toIntOrNull() ?: continue
                        if (seen.add(kidRef)) objects[kidRef]?.let { walkTree(it, depth + 1) }
                    }
                }
            }
            if (destTreeRoot != null) walkTree(destTreeRoot, 0)
        }
        return dests
    }

    private fun parseNameTreePairs(arrayContent: String, out: MutableMap<String, String>) {
        var i = 0
        val n = arrayContent.length
        while (i < n) {
            while (i < n && arrayContent[i].isWhitespace()) i++
            if (i >= n) break
            val keyPair = readTokenString(arrayContent, i) ?: break
            val key = keyPair.first
            i = keyPair.second
            while (i < n && arrayContent[i].isWhitespace()) i++
            if (i >= n) break
            val valStart = i
            when (arrayContent[i]) {
                '[' -> {
                    val close = arrayContent.indexOf(']', i)
                    if (close < 0) break
                    out[key] = arrayContent.substring(valStart, close + 1)
                    i = close + 1
                }
                '<' -> {
                    val close = arrayContent.indexOf(">>", i)
                    if (close < 0) break
                    out[key] = arrayContent.substring(valStart, close + 2)
                    i = close + 2
                }
                else -> {
                    val refMatch = Regex("""\d+\s+\d+\s+R""").matchAt(arrayContent, i)
                    if (refMatch != null) {
                        out[key] = refMatch.value
                        i = refMatch.range.last + 1
                    } else {
                        while (i < n && !arrayContent[i].isWhitespace()) i++
                    }
                }
            }
        }
    }

    private fun resolveDestination(
        itemBody: String,
        objects: Map<Int, String>,
        pageIndexByObj: Map<Int, Int>,
        namedDests: Map<String, String>,
    ): Int? {
        // 1. Direct /Dest on the outline item
        resolveDestKey(itemBody, "Dest", objects, pageIndexByObj, namedDests)?.let { return it }
        // 2. Action /A (inline or indirect) with /S /GoTo and /D
        val actionBody = extractRef(itemBody, "A")?.let(objects::get) ?: extractInlineDict(itemBody, "A")
        if (actionBody != null && (!actionBody.contains("/S") || Regex("""/S\s*/GoTo\b""").containsMatchIn(actionBody))) {
            resolveDestKey(actionBody, "D", objects, pageIndexByObj, namedDests)?.let { return it }
        }
        return null
    }

    private fun resolveDestKey(
        dict: String,
        key: String,
        objects: Map<Int, String>,
        pageIndexByObj: Map<Int, Int>,
        namedDests: Map<String, String>,
    ): Int? {
        // Array directly: /Dest [4 0 R /Fit]
        extractBracketArray(dict, key)?.let { arr ->
            return pageFromDestArray(arr, pageIndexByObj)
        }
        // Indirect reference: /Dest 12 0 R (may point to array or dictionary with /D)
        extractRef(dict, key)?.let { ref ->
            val target = objects[ref] ?: return null
            if (target.trimStart().startsWith("[")) {
                return pageFromDestArray(target, pageIndexByObj)
            }
            extractBracketArray(target, "D")?.let { arr ->
                return pageFromDestArray(arr, pageIndexByObj)
            }
        }
        // Named destination as string /Dest (sec1) or name /Dest /sec1
        val destName = extractPdfString(dict, key) ?: extractPdfName(dict, key)
        if (destName != null) {
            val mapped = namedDests[destName] ?: return null
            if (mapped.startsWith("[")) return pageFromDestArray(mapped, pageIndexByObj)
            val ref = Regex("""^(\d+)\s+\d+\s+R""").find(mapped)?.groupValues?.get(1)?.toIntOrNull()
            if (ref != null) {
                val target = objects[ref] ?: return null
                extractBracketArray(target, "D")?.let { return pageFromDestArray(it, pageIndexByObj) }
                return pageFromDestArray(target, pageIndexByObj)
            }
        }
        return null
    }

    private fun pageFromDestArray(arrayText: String, pageIndexByObj: Map<Int, Int>): Int? {
        val ref = Regex("""(\d+)\s+\d+\s+R\b""").find(arrayText)?.groupValues?.get(1)?.toIntOrNull()
        if (ref != null) return pageIndexByObj[ref]
        val directIndex = Regex("""^\s*\[?\s*(\d+)\b""").find(arrayText)?.groupValues?.get(1)?.toIntOrNull()
        return directIndex?.takeIf { it in 0 until pageIndexByObj.size }
    }

    private fun extractRef(body: String, key: String): Int? =
        Regex("""/$key\s+(\d+)\s+\d+\s+R\b""").find(body)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractInt(body: String, key: String): Int? =
        Regex("""/$key\s+(\d+)\b""").find(body)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractPdfName(body: String, key: String): String? =
        Regex("""/$key\s*/([^\s/\[\]<>()]+)""").find(body)?.groupValues?.get(1)

    private fun extractBracketArray(body: String, key: String): String? {
        val m = Regex("""/$key\s*\[""").find(body) ?: return null
        val start = m.range.last + 1
        var depth = 1
        var i = start
        while (i < body.length && depth > 0) {
            when (body[i]) {
                '(' -> i = skipLiteral(body, i)
                '[' -> { depth++; i++ }
                ']' -> { depth--; if (depth == 0) return body.substring(start, i); i++ }
                else -> i++
            }
        }
        return null
    }

    private fun extractInlineDict(body: String, key: String): String? {
        val m = Regex("""/$key\s*<<""").find(body) ?: return null
        val start = m.range.last + 1
        var depth = 1
        var i = start
        while (i + 1 < body.length && depth > 0) {
            if (body[i] == '(') {
                i = skipLiteral(body, i)
            } else if (body[i] == '<' && body[i + 1] == '<') {
                depth++; i += 2
            } else if (body[i] == '>' && body[i + 1] == '>') {
                depth--; if (depth == 0) return body.substring(start, i); i += 2
            } else {
                i++
            }
        }
        return null
    }

    private fun skipLiteral(s: String, openParen: Int): Int {
        var i = openParen + 1
        var depth = 1
        while (i < s.length && depth > 0) {
            when (s[i]) {
                '\\' -> i += 2
                '(' -> { depth++; i++ }
                ')' -> { depth--; i++ }
                else -> i++
            }
        }
        return i
    }

    private fun extractPdfString(body: String, key: String): String? {
        val m = Regex("""/$key\s*""").find(body) ?: return null
        val pos = m.range.last + 1
        if (pos >= body.length) return null
        return readTokenString(body, pos)?.first
    }

    private fun readTokenString(s: String, start: Int): Pair<String, Int>? {
        if (start >= s.length) return null
        return when (s[start]) {
            '(' -> readLiteralString(s, start)
            '<' -> if (start + 1 < s.length && s[start + 1] != '<') readHexString(s, start) else null
            else -> null
        }
    }

    private fun readLiteralString(s: String, start: Int): Pair<String, Int>? {
        val out = ByteArrayOutputStream()
        var i = start + 1
        var depth = 1
        while (i < s.length && depth > 0) {
            val c = s[i]
            when (c) {
                '\\' -> {
                    i++
                    if (i >= s.length) break
                    when (val esc = s[i]) {
                        'n' -> { out.write('\n'.code); i++ }
                        'r' -> { out.write('\r'.code); i++ }
                        't' -> { out.write('\t'.code); i++ }
                        'b' -> { out.write('\b'.code); i++ }
                        'f' -> { out.write(12); i++ }
                        '(', ')', '\\' -> { out.write(esc.code); i++ }
                        '\r' -> { i++; if (i < s.length && s[i] == '\n') i++ }
                        '\n' -> i++
                        in '0'..'7' -> {
                            var oct = esc - '0'
                            i++
                            repeat(2) {
                                if (i < s.length && s[i] in '0'..'7') {
                                    oct = oct * 8 + (s[i] - '0')
                                    i++
                                }
                            }
                            out.write(oct and 0xFF)
                        }
                        else -> { out.write(esc.code); i++ }
                    }
                }
                '(' -> { depth++; out.write('('.code); i++ }
                ')' -> { depth--; if (depth > 0) out.write(')'.code); i++ }
                else -> { out.write(c.code and 0xFF); i++ }
            }
        }
        return decodePdfTextBytes(out.toByteArray()) to i
    }

    private fun readHexString(s: String, start: Int): Pair<String, Int>? {
        val close = s.indexOf('>', start + 1)
        if (close < 0) return null
        val hex = StringBuilder()
        for (i in (start + 1) until close) {
            val ch = s[i]
            if (!ch.isWhitespace()) hex.append(ch)
        }
        if (hex.length % 2 == 1) hex.append('0')
        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        return decodePdfTextBytes(bytes) to (close + 1)
    }

    internal fun decodePdfTextBytes(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            sb.append(PDF_DOC_ENCODING[u])
        }
        return sb.toString()
    }

    private val PDF_DOC_ENCODING: CharArray = CharArray(256) { i ->
        when (i) {
            0x80 -> '\u2022'; 0x81 -> '\u2020'; 0x82 -> '\u2021'; 0x83 -> '\u2026'
            0x84 -> '\u2014'; 0x85 -> '\u2013'; 0x86 -> '\u0192'; 0x87 -> '\u2044'
            0x88 -> '\u2039'; 0x89 -> '\u203A'; 0x8A -> '\u2212'; 0x8B -> '\u2030'
            0x8C -> '\u201E'; 0x8D -> '\u201C'; 0x8E -> '\u201D'; 0x8F -> '\u2018'
            0x90 -> '\u2019'; 0x91 -> '\u201A'; 0x92 -> '\u2122'; 0x93 -> '\uFB01'
            0x94 -> '\uFB02'; 0x95 -> '\u0141'; 0x96 -> '\u0152'; 0x97 -> '\u0160'
            0x98 -> '\u0178'; 0x99 -> '\u017D'; 0x9A -> '\u0131'; 0x9B -> '\u0142'
            0x9C -> '\u0153'; 0x9D -> '\u0161'; 0x9E -> '\u017E'; 0xA0 -> '\u20AC'
            else -> i.toChar()
        }
    }
}

/** Attaches concrete [NotebookPage.id] values so outline links survive page insertions/reorders. */
internal fun bindOutlinePageIds(nodes: List<DocOutlineNode>, pageIds: List<String>): List<DocOutlineNode> =
    nodes.map { node ->
        val pageId = node.pageIndex?.let { pageIds.getOrNull(it) } ?: node.pageId
        node.copy(pageId = pageId, children = bindOutlinePageIds(node.children, pageIds))
    }

/**
 * Extracts multi-level table-of-contents entries from a local PDF file.
 * Prefers Pdfium's native bookmark reader, falling back to [PdfOutlineParser] if Pdfium yields nothing.
 */
internal fun extractPdfOutlines(localPdf: File, pageCount: Int): List<DocOutlineNode> {
    val fromPdfium = runCatching {
        ParcelFileDescriptor.open(localPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val doc = PdfiumCore().newDocument(pfd)
            try {
                var count = 0
                fun convert(items: List<io.legere.pdfiumandroid.api.Bookmark>, prefix: String, depth: Int): List<DocOutlineNode> {
                    if (depth > 32 || count >= 5_000) return emptyList()
                    return items.mapIndexedNotNull { idx, bm ->
                        if (count >= 5_000) return@mapIndexedNotNull null
                        count++
                        val id = "$prefix-$idx"
                        val target = bm.pageIdx.takeIf { it in 0 until pageCount }?.toInt()
                        val title = bm.title.orEmpty().trim().ifBlank { target?.let { "第 ${it + 1} 页" } ?: "" }
                        if (title.isEmpty()) null
                        else DocOutlineNode(
                            id = id,
                            title = title,
                            pageIndex = target,
                            children = convert(bm.children, id, depth + 1),
                        )
                    }
                }
                convert(doc.getTableOfContents(), "pdf", 0)
            } finally {
                doc.close()
            }
        }
    }.getOrDefault(emptyList())
    if (fromPdfium.isNotEmpty()) return fromPdfium

    if (localPdf.length() > 64L * 1024 * 1024) return emptyList()
    return runCatching { PdfOutlineParser.parse(localPdf.readBytes()) }.getOrDefault(emptyList())
}
