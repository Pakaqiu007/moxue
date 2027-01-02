package com.allient.folio

import com.google.gson.JsonObject

/** Read only fully closed hint strings or error rows before an interrupted tail.
 * Never repair a verdict, a formula, an open string or a partial row. */
internal object CoachFragments {
    const val PARTIAL = "_partialCoach"
    fun recover(raw: String, action: InkAction): String? {
        if (action !in setOf(InkAction.NEXT_STEP, InkAction.HINT, InkAction.CHECK) || raw.length !in 2..32000) return null
        val s = raw.trim().removePrefix("\uFEFF").removePrefix("\u0060\u0060\u0060json").removePrefix("\u0060\u0060\u0060").trim()
        if (!s.startsWith('{')) return null
        var quoted = false
        var escape = false
        var stack = ""
        var end = -1
        var close = ""
        for ((i,c) in s.withIndex()) {
            if (escape) { escape = false; continue }
            if (quoted && c == '\\') { escape = true; continue }
            if (c == '"') quoted = !quoted
            if (quoted) continue
            when (c) {
                '{','[' -> stack += c
                '}',']' -> {
                    if (stack.lastOrNull() != (if (c == '}') '{' else '[')) return null
                    stack = stack.dropLast(1)
                    if (stack.isEmpty() && i != s.lastIndex) return null
                }
            }
            if (stack.length > 12) return null
            if (stack == "{[" && c in "\"}" || stack == "{" && c in "]}" || stack.isEmpty() && c == '}') {
                end = i+1
                close = when(stack) { "{[" -> "]}"; "{" -> "}"; else -> "" }
            }
        }
        if (end < 0) return null
        val tail = s.substring(end).trimStart()
        if (tail.isNotEmpty() && !tail.startsWith(',')) return null
        if (Regex("""("(?:status|refusal|error|errors|hints|checkVersion|evidence|coverage|steps)"\s*:)""").containsMatchIn(tail)) return null
        val root = runCatching { strictCoachObject(s.substring(0,end)+close,rich=true) }.getOrNull() ?: return null
        if (root.has("error") || root.has("refusal") || root.has("checkVersion") || root.has(PARTIAL)) return null
        val field = if (action == InkAction.CHECK) "errors" else "hints"
        val rows = root.get(field)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (rows.size() == 0) return null
        if (action == InkAction.CHECK) {
            if (!root.has("stem") || rows.any { !it.isJsonObject }) return null
            if (!root.has("summary")) root.addProperty("summary","仅显示已收到的错步")
            if (!root.has("problemType")) root.addProperty("problemType","局部核对")
        }
        root.addProperty(PARTIAL,true)
        return root.toString()
    }
}
