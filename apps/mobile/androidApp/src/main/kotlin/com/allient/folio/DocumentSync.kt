package com.allient.folio

import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Cleans noisy resource filenames (extensions, [HW-xxxx] hashes) into readable notebook titles. */
internal object DocumentTitles {
    private val knownExtensions = setOf(
        "pdf", "docx", "pptx", "doc", "ppt", "txt", "md",
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif",
        "csv", "json", "epub",
    )
    private val trailingBracketHash = Regex(
        """[\s_-]*[\[\(【]\s*(?:[A-Za-z]{1,6}[-_])?(?:[0-9A-Fa-f]{8,}|[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12})\s*[\]\)】]\s*$"""
    )
    private val trailingBareHex = Regex("""[\s_-]+[0-9A-Fa-f]{16,}\s*$""")

    fun clean(rawName: String, fallback: String = "学习资料"): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.isEmpty()) return fallback
        val dot = base.lastIndexOf('.')
        val withoutExt = if (dot > 0 && base.substring(dot + 1).lowercase(Locale.ROOT) in knownExtensions) {
            base.substring(0, dot).trim()
        } else base
        var current = withoutExt
        while (true) {
            val next = trailingBracketHash.replace(current, "").let {
                if (it != current) it else trailingBareHex.replace(current, "")
            }.trimEnd { it.isWhitespace() || it == '-' || it == '_' }.trim()
            if (next == current) break
            current = next
        }
        val collapsed = current.replace(Regex("\\s+"), " ").trim()
        val chosen = collapsed.ifBlank { withoutExt.replace(Regex("\\s+"), " ").trim() }
        return chosen.ifBlank { fallback }.take(120)
    }

    /** Normalized comparison key for matching legacy learning.db file rows to home-screen notebooks. */
    fun matchKey(rawName: String): String {
        val cleaned = clean(rawName, "")
        if (cleaned.isEmpty()) return ""
        return Normalizer.normalize(cleaned, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), "")
    }
}

/** Resolves which live home-screen notebook corresponds to an AI Classroom source row. */
internal object SourceNotebookMatcher {
    fun findMatch(notebooks: List<Notebook>, refId: String, docName: String): Notebook? {
        val live = notebooks.filter { it.deletedAt == 0L }
        if (refId.isNotBlank()) {
            live.firstOrNull { it.id == refId }?.let { return it }
        }
        val key = DocumentTitles.matchKey(docName)
        if (key.isEmpty()) return null
        return live.filter { DocumentTitles.matchKey(it.title) == key }
            .sortedWith(compareBy<Notebook> { it.infiniteCanvas }.thenByDescending { it.updatedAt })
            .firstOrNull()
    }
}

internal data class DocRecord(
    val id: String,
    val name: String,
    val pages: Int,
    val kind: String,
    val refId: String,
    val updatedAt: Long,
    val rowOrder: Long,
    val contentHash: String = "",
    val textHash: String = "",
)

internal data class LegacyDedupPlan(
    val deleteIds: List<String>,
    val remapToKeeper: Map<String, String>,
    val transferRefId: Map<String, String>,
    val transferContentHash: Map<String, String>,
)

/**
 * Pure-Kotlin deduplication planner for learning.db file sources.
 * Guarantees user data safety: never drops distinct content, never deletes Studio/chat-referenced docs,
 * and always prefers keeping rows linked to live notebooks or active references.
 */
internal object LearningDeduplicator {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun textFingerprint(passages: List<Pair<String, String>>): String {
        if (passages.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        for ((location, body) in passages) {
            val locBytes = location.trim().toByteArray(Charsets.UTF_8)
            val bodyBytes = body.trim().toByteArray(Charsets.UTF_8)
            digest.update("${locBytes.size}:".toByteArray(Charsets.UTF_8))
            digest.update(locBytes)
            digest.update("\u001F${bodyBytes.size}:".toByteArray(Charsets.UTF_8))
            digest.update(bodyBytes)
            digest.update('\u001E'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun planLegacyMerge(
        docs: List<DocRecord>,
        spaceReferencedIds: Set<String> = emptySet(),
        protectedDocIds: Set<String> = emptySet(),
        liveNotebookIds: Set<String> = emptySet(),
    ): LegacyDedupPlan {
        fun hasLiveNotebook(doc: DocRecord): Boolean =
            doc.refId.isNotBlank() && (liveNotebookIds.isEmpty() || doc.refId in liveNotebookIds)

        val groups = docs.filter { it.kind == "file" && it.pages > 0 && it.textHash.isNotBlank() }
            .groupBy { doc -> Triple(DocumentTitles.matchKey(doc.name), doc.pages, doc.textHash) }
            .filterKeys { it.first.isNotEmpty() }

        val deleteIds = mutableListOf<String>()
        val remapToKeeper = linkedMapOf<String, String>()
        val transferRefId = linkedMapOf<String, String>()
        val transferContentHash = linkedMapOf<String, String>()

        for ((_, group) in groups) {
            if (group.size <= 1) continue
            val sorted = group.sortedWith(
                compareByDescending<DocRecord> { hasLiveNotebook(it) }
                    .thenByDescending { it.id in protectedDocIds }
                    .thenByDescending { it.id in spaceReferencedIds }
                    .thenByDescending { it.contentHash.isNotBlank() }
                    .thenByDescending { it.updatedAt }
                    .thenByDescending { it.rowOrder }
            )
            val keeper = sorted.first()
            var keeperRef = keeper.refId.takeIf { hasLiveNotebook(keeper) } ?: keeper.refId
            var keeperHash = keeper.contentHash

            for (dup in sorted.drop(1)) {
                if (dup.id in protectedDocIds) continue
                if (dup.refId.isNotBlank() && dup.refId != keeperRef && liveNotebookIds.isNotEmpty() && dup.refId in liveNotebookIds) {
                    continue
                }
                if (keeperRef.isBlank() && dup.refId.isNotBlank()) {
                    keeperRef = dup.refId
                    transferRefId[keeper.id] = dup.refId
                }
                if (keeperHash.isBlank() && dup.contentHash.isNotBlank()) {
                    keeperHash = dup.contentHash
                    transferContentHash[keeper.id] = dup.contentHash
                }
                deleteIds += dup.id
                remapToKeeper[dup.id] = keeper.id
            }
        }
        return LegacyDedupPlan(deleteIds, remapToKeeper, transferRefId, transferContentHash)
    }
}
