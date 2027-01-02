package com.allient.folio

import com.google.gson.JsonParser
import java.net.URI

internal data class UpdateRelease(
    val version: String, val notes: String, val url: String,
    val bytes: Long? = null, val sha256: String? = null
)

/** Pure rules shared by the Android client and JVM fixtures. Never source metadata from a mirror. */
internal object UpdatePolicy {
    const val PACKAGE = "org.moxue.notes"
    const val API = "https://api.github.com/repos/Pakaqiu007/moxue/releases/latest"
    const val LATEST = "https://github.com/Pakaqiu007/moxue/releases/latest"
    private const val RELEASES = "https://github.com/Pakaqiu007/moxue/releases"
    const val MAX_BYTES = 512L * 1024 * 1024
    private val mirrors = listOf("https://gh-proxy.com/", "https://mirror.ghproxy.com/")
    private val versionPattern = Regex("""[vV]?((?:0|[1-9]\d{0,8})(?:\.(?:0|[1-9]\d{0,8})){2})""")
    private val assetPattern = Regex("""[a-zA-Z0-9][a-zA-Z0-9._-]*\.apk""")
    private val digestPattern = Regex("sha256:[0-9a-f]{64}")

    fun version(tag: String) = versionPattern.matchEntire(tag)?.groupValues?.get(1)
    fun isDev(id: String) = id == "$PACKAGE.dev"
    fun due(now: Long, last: Long) = last == 0L || now < last || now - last >= 12 * 60 * 60 * 1000L

    fun offer(target: String, current: String, ignored: String?, manual: Boolean): Boolean {
        val next = requireNotNull(version(target))
        val installed = requireNotNull(version(current.removeSuffix("-dev")))
        if (!manual && next == ignored) return false
        val numbers = next.split('.').zip(installed.split('.'))
        return numbers.firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a.toInt() > b.toInt() } ?: false
    }

    fun redirect(location: String): UpdateRelease {
        val tag = URI(LATEST).resolve(location).toASCIIString().removePrefix("$RELEASES/tag/")
        val version = requireNotNull(version(tag))
        return UpdateRelease(version, "", "$RELEASES/download/$tag/Moxue.apk")
    }

    fun parse(json: String): UpdateRelease {
        val root = JsonParser.parseString(json).asJsonObject
        require(root["draft"]?.asBoolean != true && root["prerelease"]?.asBoolean != true)
        val tag = root["tag_name"].asString
        val version = requireNotNull(version(tag))
        val notes = root["body"]?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            .lineSequence().map { it.trim().trimStart('#', ' ') }.filter { it.isNotBlank() }
            .take(6).joinToString("\n").take(420)
        val candidates = root.getAsJsonArray("assets").mapNotNull { item ->
            val asset = item.asJsonObject
            val name = asset["name"]?.asString ?: return@mapNotNull null
            val url = asset["browser_download_url"]?.asString ?: return@mapNotNull null
            if (!assetPattern.matches(name) || url != "$RELEASES/download/$tag/$name") return@mapNotNull null
            val bytes = asset["size"]?.asLong
            val digest = asset["digest"]?.takeUnless { it.isJsonNull }?.asString?.lowercase()
            if (bytes != null && bytes !in 1..MAX_BYTES || digest != null && !digestPattern.matches(digest)) return@mapNotNull null
            UpdateRelease(version, notes, url, bytes, digest?.removePrefix("sha256:"))
        }
        return candidates.firstOrNull { it.url.endsWith("/Moxue.apk") } ?: candidates.first()
    }

    fun sources(release: UpdateRelease, installedSigner: Boolean): List<String> {
        val name = release.url.substringAfterLast('/')
        val tag = release.url.substringBeforeLast('/').substringAfterLast('/')
        require(assetPattern.matches(name) && version(tag) == release.version &&
            release.url == "$RELEASES/download/$tag/$name")
        // A first install from the dev channel has no trusted production signer to compare against.
        val accelerated = if (installedSigner || release.sha256 != null) mirrors.map { it + release.url } else emptyList()
        return accelerated + release.url
    }

    fun allowedRedirect(source: String, next: URI): Boolean =
        next.scheme == "https" && next.userInfo == null && next.port in listOf(-1, 443) &&
            next.host in setOf(URI(source).host, "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

    fun validFile(release: UpdateRelease, bytes: Long, digest: String, packageName: String, versionName: String?,
                  signed: Boolean, matchesInstalled: Boolean, newerCode: Boolean): Boolean =
        bytes in 1..MAX_BYTES && (release.bytes == null || bytes == release.bytes) &&
            (release.sha256 == null || digest == release.sha256) && packageName == PACKAGE &&
            versionName == release.version && signed && matchesInstalled && newerCode
}
