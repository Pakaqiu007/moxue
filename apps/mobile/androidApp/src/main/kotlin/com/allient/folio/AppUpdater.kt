package com.allient.folio

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No cookies, credentials, analytics or model client. All redirects are checked before connecting. */
internal class AppUpdater(private val context: Context) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(6, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    private suspend fun <T> fetch(url: String, seconds: Long, read: (Response) -> T): T = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", "Moxue/${BuildConfig.VERSION_NAME}")
            .header("Accept-Encoding", "identity").build()
        val call = client.newCall(request)
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { call.cancel() }
            try {
                result.resume(call.execute().use(read))
            } catch (e: Exception) {
                result.resumeWithException(e)
            }
        }
    }

    suspend fun latest(): UpdateRelease = try {
        fetch(UpdatePolicy.API, 6) { response ->
            check(response.code == 200)
            val source = requireNotNull(response.body).source()
            check(!source.request(512L * 1024 + 1))
            UpdatePolicy.parse(source.readUtf8())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fetch(UpdatePolicy.LATEST, 6) { response ->
            check(response.isRedirect)
            UpdatePolicy.redirect(requireNotNull(response.header("Location")))
        }
    }

    @Suppress("DEPRECATION")
    private val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun PackageInfo.signers() =
        (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)?.toSet().orEmpty()

    @Suppress("DEPRECATION")
    suspend fun download(release: UpdateRelease, progress: (Long, Long?) -> Unit): File = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = try {
            pm.getPackageInfo(UpdatePolicy.PACKAGE, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            if (!UpdatePolicy.isDev(context.packageName)) throw e
            null
        }
        val dir = File(context.cacheDir, "updates")
        check(dir.isDirectory || dir.mkdirs())
        dir.listFiles()?.filter { it.isFile && it.extension == "apk" }?.forEach { it.delete() }
        val target = File(dir, "Moxue-v${release.version}.apk")
        val part = File.createTempFile("download-", ".apk", dir)
        try {
            for (source in UpdatePolicy.sources(release, !installed?.signers().isNullOrEmpty())) {
                coroutineContext.ensureActive()
                progress(0, release.bytes)
                try {
                    var url = source
                    for (hop in 0..4) {
                        val location = fetch(url, if (source == release.url) 600 else 120) { response ->
                            if (response.isRedirect) return@fetch requireNotNull(response.header("Location"))
                            check(response.code == 200)
                            val digest = MessageDigest.getInstance("SHA-256")
                            val body = requireNotNull(response.body)
                            val size = body.contentLength().takeIf { it >= 0 }
                            check(size == null || size in 1..UpdatePolicy.MAX_BYTES && (release.bytes == null || size == release.bytes))
                            val total = release.bytes ?: size
                            var count = 0L
                            var reported = 0L
                            part.outputStream().use { output ->
                                val input = body.byteStream()
                                val buffer = ByteArray(65536)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buffer)
                                    if (n == -1) break
                                    count += n
                                    check(count <= (total ?: UpdatePolicy.MAX_BYTES))
                                    output.write(buffer, 0, n)
                                    digest.update(buffer, 0, n)
                                    if (count - reported >= 256 * 1024) {
                                        progress(count, total)
                                        reported = count
                                    }
                                }
                            }
                            check(total == null || total == count)
                            progress(count, count)
                            val hash = digest.digest().joinToString("") { "%02x".format(it) }
                            check(release.sha256 == null || release.sha256 == hash)
                            val info = requireNotNull(pm.getPackageArchiveInfo(part.path, flags))
                            check(UpdatePolicy.validFile(release, count, hash, info.packageName, info.versionName,
                                info.signers().isNotEmpty(), installed == null || info.signers() == installed.signers(),
                                installed == null || PackageInfoCompat.getLongVersionCode(info) > PackageInfoCompat.getLongVersionCode(installed)))
                            null
                        }
                        if (location == null) {
                            coroutineContext.ensureActive()
                            check(part.renameTo(target))
                            return@withContext target
                        }
                        val next = URI(url).resolve(location)
                        check(UpdatePolicy.allowedRedirect(source, next))
                        url = next.toASCIIString()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Invalid responses, partial downloads and bad archives all try the next source.
                }
            }
            throw IOException("No verified release")
        } finally {
            part.delete()
        }
    }
}
