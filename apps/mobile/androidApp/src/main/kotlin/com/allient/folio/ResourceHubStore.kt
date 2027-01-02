package com.allient.folio

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

internal class ResourceProblem(val hint: String) : Exception()
internal fun resourceCheck(ok: Boolean, hint: String) {
    if (!ok) throw ResourceProblem(hint)
}

internal object ResourceUrls {
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val hostPort = Regex("^[\\w.-]+:\\d{1,5}(/.*)?$")
    private val safeFragment = Regex("""^/?[A-Za-z0-9._%+-]+(?:/[A-Za-z0-9._%+-]+)*$""")
    private val unsafeFragmentWord = Regex("""(?i)(token|oauth|callback|code|secret|session|passwd|password)""")

    fun parse(input: String, infer: Boolean = false): HttpUrl? {
        val value = input.trim()
        if (value.isEmpty() || value.length > 8192 || value.any { it.isISOControl() || it == '\\' }) return null
        if (scheme.find(value)?.value?.lowercase() in setOf("javascript:", "file:", "content:", "data:", "blob:", "intent:")) return null
        val full = if (infer && (!scheme.containsMatchIn(value) || hostPort.matches(value))) "https://$value" else value
        if (!full.startsWith("https://", true) && !full.startsWith("http://", true)) return null
        if (full.substringAfter("://").firstOrNull() in listOf('/', '?', '#')) return null
        return full.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    }

    fun same(a: HttpUrl, b: HttpUrl) = a.scheme == b.scheme && a.host == b.host && a.port == b.port
    fun origin(url: HttpUrl) = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().dropLast(1)
    fun normalizedKey(url: HttpUrl): String {
        val path = url.encodedPath.trimEnd('/').ifEmpty { "/" }
        return "${url.scheme.lowercase()}://${url.host.lowercase()}:${url.port}$path"
    }
    fun normalizedKey(raw: String): String = parse(raw, true)?.let(::normalizedKey) ?: raw.trim().lowercase()

    // Never persist an OAuth callback, signed query or an opaque fragment; keep safe SPA route fragments like #library or #file/123.
    fun display(url: HttpUrl): String = url.newBuilder().query(null)
        .encodedFragment(
            url.encodedFragment?.substringBefore('?')
                ?.takeIf { it.length in 1..160 && safeFragment.matches(it) && !unsafeFragmentWord.containsMatchIn(it) }
        ).build().toString()

    fun githubRaw(url: HttpUrl): HttpUrl? {
        if (!url.scheme.equals("https", true) || !url.host.equals("github.com", true)) return null
        val encoded = url.encodedPathSegments
        val decoded = url.pathSegments
        if (encoded.size < 5) return null
        val mode = encoded[2].lowercase()
        if (mode != "blob" && mode != "raw") return null
        if (encoded[0].isBlank() || encoded[1].isBlank() || encoded[3].isBlank()) return null
        val last = decoded.lastOrNull().orEmpty()
        if (ResourceFiles.ext(last) !in ResourceFiles.formats) return null
        val builder = HttpUrl.Builder()
            .scheme("https")
            .host("raw.githubusercontent.com")
            .addEncodedPathSegment(encoded[0])
            .addEncodedPathSegment(encoded[1])
            .addEncodedPathSegment(encoded[3])
        for (i in 4 until encoded.size) builder.addEncodedPathSegment(encoded[i])
        return builder.build()
    }

    fun blob(value: String, page: HttpUrl) = value.startsWith("blob:") && parse(value.drop(5))?.let { same(it, page) } == true
}

internal data class ResourceSite(
    val id: String, val name: String, val url: String, val lastUrl: String = url,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun json() = JsonObject().apply {
        addProperty("id", id)
        addProperty("name", name)
        addProperty("url", url)
        addProperty("preset", id in ResourceHubStore.PRESET_IDS)
        addProperty("lastUrl", lastUrl)
        addProperty("updatedAt", updatedAt)
    }
}

internal class ResourceHubStore(saved: String?, private val persist: (String) -> Unit) {
    internal data class PresetSpec(val id: String, val name: String, val url: String)
    companion object {
        const val PRESET = "hitwh-space"
        val PRESETS = listOf(
            PresetSpec("hitwh-space", "哈威文件空间", "https://hitwh.space/"),
            PresetSpec("qqptr-top", "哈威资料共享站", "https://www.qqptr.top/"),
            PresetSpec("hoa-moe", "HITSZ 课程攻略", "https://hoa.moe/"),
            PresetSpec("hitcs-github", "HITCS 计算机资料", "https://github.com/radiant-abyss/HITCS"),
            PresetSpec("fireworks-notes", "薪火笔记社", "https://fireworks.jwyihao.top/")
        )
        val PRESET_IDS = PRESETS.map { it.id }.toSet()
        private val PRESET_MAP = PRESETS.associateBy { it.id }
        private fun preset(id: String): ResourceSite {
            val spec = PRESET_MAP[id] ?: PRESETS.first()
            return ResourceSite(spec.id, spec.name, spec.url)
        }
    }
    private val sites = linkedMapOf<String, ResourceSite>()
    var active = PRESET
        private set

    init {
        PRESETS.forEach { sites[it.id] = ResourceSite(it.id, it.name, it.url) }
        var upgraded = false
        if (!saved.isNullOrBlank()) try {
            val root = JsonParser.parseString(saved).asJsonObject
            val savedRows = root.getAsJsonArray("sites").take(100)
            val savedIds = mutableSetOf<String>()
            val customEntries = mutableListOf<ResourceSite>()
            savedRows.forEach {
                val row = it.asJsonObject
                val id = row["id"].asString
                val isPreset = id in PRESET_IDS
                if (!isPreset && runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return@forEach
                savedIds.add(id)
                val base = if (isPreset) preset(id) else site(id, row["name"].asString, row["url"].asString)
                val merged = base.copy(
                    lastUrl = path(base, row["lastUrl"].asString) ?: base.url,
                    updatedAt = row["updatedAt"].asLong
                )
                if (isPreset) sites[id] = merged else customEntries.add(merged)
            }
            // Deduplicate newly introduced presets against existing custom sites by normalized URL so user custom sites are never overwritten or duplicated.
            val customUrlKeys = customEntries.map { ResourceUrls.normalizedKey(it.url) }.toSet()
            PRESETS.forEach { spec ->
                if (spec.id !in savedIds) {
                    if (ResourceUrls.normalizedKey(spec.url) in customUrlKeys) {
                        sites.remove(spec.id)
                    } else {
                        upgraded = true
                    }
                }
            }
            customEntries.forEach { sites[it.id] = it }
            active = root["activeSiteId"].asString.takeIf { it in sites } ?: sites.keys.firstOrNull() ?: PRESET
        } catch (_: Exception) {
            // Keep the presets and any fully validated records if the settings were interrupted.
        }
        if (upgraded) flush()
    }

    fun list() = sites.values.toList()
    fun get(id: String = active) = sites[id] ?: throw ResourceProblem("请先选择一个资源站")
    fun packet() = JsonObject().apply {
        addProperty("type", "resourceSites")
        addProperty("activeSiteId", active)
        add("sites", JsonArray().apply { sites.values.forEach { add(it.json()) } })
    }
    private fun flush() = persist(packet().toString())

    private fun site(id: String, name: String, raw: String): ResourceSite {
        val url = ResourceUrls.parse(raw, true) ?: throw ResourceProblem("请填写有效的 HTTP 或 HTTPS 网址")
        resourceCheck(name.trim().length in 1..64 && name.none { it.isISOControl() }, "请填写简短的站点名称")
        return ResourceSite(id, name.trim(), ResourceUrls.display(url))
    }

    fun save(id: String, name: String, raw: String) {
        resourceCheck(id.isBlank() || (id in sites && id !in PRESET_IDS), "请选择要修改的自定义站点")
        resourceCheck(id.isNotBlank() || sites.size < 100, "站点已满，请先移除不用的站点")
        val key = id.ifBlank { UUID.randomUUID().toString() }
        sites[key] = site(key, name, raw)
        active = key
        flush()
    }
    fun delete(id: String) {
        get(id)
        if (id in PRESET_IDS) sites[id] = preset(id) else sites.remove(id)
        if (active == id) active = sites.keys.firstOrNull() ?: PRESET
        flush()
    }
    fun select(id: String) {
        active = get(id).id
        flush()
    }
    private fun path(site: ResourceSite, raw: String): String? {
        val url = ResourceUrls.parse(raw) ?: return null
        if (!ResourceUrls.same(ResourceUrls.parse(site.url)!!, url)) return null
        if (url.pathSegments.any { it.lowercase() in setOf("login", "oauth", "callback", "sso", "authorize") }) return null
        return ResourceUrls.display(url)
    }
    fun visit(id: String, raw: String) {
        val site = get(id)
        val url = path(site, raw) ?: return
        if (site.lastUrl == url) return
        sites[id] = site.copy(lastUrl = url, updatedAt = System.currentTimeMillis())
        flush()
    }
}
