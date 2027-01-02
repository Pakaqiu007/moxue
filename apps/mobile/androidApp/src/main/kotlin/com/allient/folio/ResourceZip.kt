package com.allient.folio

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal data class ResourceEntry(val entryPath: String, val size: Long) {
    val name = entryPath.substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").lowercase()
    val supported = ext in ResourceFiles.formats && ext != "zip" && size > 0
}

/** Inspect the central directory before ZipFile allocates entries. Never create links or archive paths on disk. */
internal class ResourceZip(
    private val maxEntry: Long = 64L shl 20,
    private val maxTotal: Long = 120L shl 20,
    private val maxItems: Int = 200
) {
    private fun valid(ok: Boolean) = resourceCheck(ok, "压缩包路径或格式异常，请换一份 ZIP 文件")
    private fun fits(ok: Boolean) = resourceCheck(ok, "压缩包过大，请拆分后再导入（最多 200 项，单项 64 MiB，合计 120 MiB）")

    private fun ByteArray.u16(i: Int) = (this[i].toInt() and 255) or ((this[i+1].toInt() and 255) shl 8)
    private fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i+2).toLong() shl 16)

    // ZipEntry does not expose Unix mode on Android. Reject links, devices, encrypted and multi-disk archives.
    private fun directory(file: File): Int = RandomAccessFile(file, "r").use { input ->
        val tail = ByteArray(minOf(65557L, input.length()).toInt())
        val offset = input.length() - tail.size
        input.seek(offset)
        input.readFully(tail)
        val end = (tail.size - 22 downTo 0).firstOrNull {
            tail.u32(it) == 0x06054b50L && it + 22 + tail.u16(it + 20) == tail.size
        } ?: throw ResourceProblem("未找到完整的 ZIP 目录，请重新下载")
        val count = tail.u16(end + 10)
        fits(count <= maxItems)
        val start = tail.u32(end + 16)
        valid(tail.u32(end + 4) == 0L && tail.u16(end + 8) == count && start + tail.u32(end + 12) == offset + end)
        input.seek(start)
        val header = ByteArray(46)
        var total = 0L
        repeat(count) {
            input.readFully(header)
            valid(header.u32(0) == 0x02014b50L && header.u16(8) and 1 == 0 && header.u16(10) in listOf(0, 8))
            valid((header.u16(40) and 0xf000) in listOf(0, 0x4000, 0x8000))
            val size = header.u32(24)
            total += size
            fits(size <= maxEntry && total <= maxTotal)
            valid(header.u16(28) in 1..2048 && header.u32(42) < start)
            input.seek(input.filePointer + header.u16(28) + header.u16(30) + header.u16(32))
        }
        valid(input.filePointer == offset + end)
        count
    }

    private fun open(file: File): ZipFile = try { ZipFile(file, Charsets.UTF_8) }
        catch (_: java.util.zip.ZipException) { ZipFile(file, Charset.forName("GBK")) }
        catch (_: IllegalArgumentException) { ZipFile(file, Charset.forName("GBK")) }

    private fun entries(zip: ZipFile, count: Int): List<ResourceEntry> {
        valid(zip.size() == count)
        val seen = hashSetOf<String>()
        var total = 0L
        return zip.entries().asSequence().mapNotNull { entry ->
            val path = entry.name.removeSuffix("/")
            valid(path.isNotBlank() && path.length <= 512 && seen.add(path) &&
                path.none { it.isISOControl() || it == '\\' || it == ':' || it == '\ufffd' } &&
                path.split('/').all { it.isNotBlank() && it != "." && it != ".." && it.trimEnd(' ', '.').isNotEmpty() })
            total += entry.size
            fits(entry.size in 0..maxEntry && total <= maxTotal)
            if (entry.isDirectory) null else ResourceEntry(path, entry.size)
        }.toList()
    }

    fun scan(file: File): List<ResourceEntry> {
        val count = directory(file)
        return open(file).use { entries(it, count) }
    }

    /** Stage all selected entries and verify sizes and checksums before importing any. Caller owns successful files. */
    fun extract(file: File, selected: List<String>, root: File, checkActive: () -> Unit = {}): List<Pair<ResourceEntry, File>> {
        val count = directory(file)
        val staged = mutableListOf<Pair<ResourceEntry, File>>()
        try {
            open(file).use { zip ->
                val all = entries(zip, count).associateBy { it.entryPath }
                valid(selected.isNotEmpty() && selected.size <= count && selected.distinct().size == selected.size)
                val base = root.canonicalFile
                val prefix = base.path + File.separator
                val buffer = ByteArray(32768)
                var total = 0L
                for (path in selected) {
                    checkActive()
                    val item = all[path] ?: throw ResourceProblem("请重新勾选压缩包内的文件")
                    valid(item.supported && File(base, path).canonicalPath.startsWith(prefix))
                    val out = File.createTempFile("part-", "." + item.ext, base)
                    staged += item to out
                    valid(out.canonicalFile.parentFile == base)
                    val source = zip.getEntry(path)
                    val crc = CRC32()
                    var bytes = 0L
                    zip.getInputStream(source).use { stream ->
                        out.outputStream().use { sink ->
                            while (true) {
                                checkActive()
                                val read = stream.read(buffer)
                                if (read < 0) break
                                bytes += read
                                total += read
                                fits(bytes <= item.size && bytes <= maxEntry && total <= maxTotal)
                                crc.update(buffer, 0, read)
                                sink.write(buffer, 0, read)
                            }
                        }
                    }
                    valid(bytes == item.size && crc.value == source.crc)
                }
            }
            return staged
        } catch (e: Exception) {
            staged.forEach { it.second.delete() }
            throw e
        }
    }
}
