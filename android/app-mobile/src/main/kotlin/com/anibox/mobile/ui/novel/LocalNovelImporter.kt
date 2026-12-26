package com.anibox.mobile.ui.novel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * 本地 TXT / EPUB 电子书真实导入与章节解析器（对标 Wenku8_Flutter `local_book_importer.dart`）。
 */
object LocalNovelImporter {
    private val GB18030: Charset = Charset.forName("GB18030")
    private val CHAPTER_HEADING = Regex(
        """^\s*(第[零一二三四五六七八九十百千万两0-9]+[卷章节回部话幕篇].{0,36}|序章.*|尾声.*|后记.*|Chapter\s+\d+.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_TAG = Regex("<[^>]+>")

    private data class LocalParsedChapter(val title: String, val paragraphs: List<String>)

    suspend fun importDocument(context: Context, uri: Uri): Result<ArchiveNovel> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val displayName = queryDisplayName(appCtx, uri) ?: "未命名书籍.txt"
            val ext = displayName.substringAfterLast('.', "txt").lowercase()
            require(ext == "txt" || ext == "epub") { "仅支持导入 .txt 或 .epub 格式电子书" }

            val dir = File(appCtx.filesDir, "local_novels").apply { mkdirs() }
            val bookId = 900_000 + (abs((displayName + System.currentTimeMillis()).hashCode()) % 90_000)
            val destFile = File(dir, "$bookId.$ext")
            appCtx.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("无法读取所选文件")

            val title = displayName.substringBeforeLast('.').ifBlank { "本地书籍" }
            val chapters = if (ext == "epub") parseEpubChapters(destFile) else parseTxtChapters(destFile)
            require(chapters.isNotEmpty()) { "文件内容为空，未能解析出可读章节" }

            val novel = ArchiveNovel(
                id = bookId,
                title = title,
                author = "本地导入",
                genre = ext.uppercase(),
                summary = chapters.first().paragraphs.take(3).joinToString("\n").take(240),
                coverUrl = null,
                colors = NovelLibraryStore.paletteForId(bookId),
                isComplete = true,
                sourceId = "local",
                sourceLabel = "本地 ${ext.uppercase()}",
                isLocal = true,
                localPath = destFile.absolutePath,
                chapterCount = chapters.size,
                addedAt = System.currentTimeMillis(),
            )
            NovelLibraryStore.upsertSavedBook(appCtx, novel)
            novel
        }
    }

    suspend fun loadLocalVolumes(book: ArchiveNovel): Result<List<NovelVolume>> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(book.localPath.orEmpty())
            require(file.exists()) { "本地书籍文件不存在" }
            val parsed = if (file.extension.equals("epub", ignoreCase = true)) {
                parseEpubChapters(file)
            } else {
                parseTxtChapters(file)
            }
            val list = parsed.mapIndexed { idx, ch ->
                NovelChapter(cid = idx.toString(), title = ch.title, volumeName = "本地目录", index = idx)
            }
            listOf(NovelVolume(name = "本地目录", chapters = list))
        }
    }

    suspend fun loadLocalChapterContent(
        book: ArchiveNovel,
        chapter: NovelChapter,
    ): Result<NovelChapterContent> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(book.localPath.orEmpty())
            require(file.exists()) { "本地书籍文件不存在" }
            val parsed = if (file.extension.equals("epub", ignoreCase = true)) {
                parseEpubChapters(file)
            } else {
                parseTxtChapters(file)
            }
            val target = parsed.getOrNull(chapter.index) ?: parsed.first()
            NovelChapterContent(title = target.title, paragraphs = target.paragraphs)
        }
    }

    private fun parseTxtChapters(file: File): List<LocalParsedChapter> {
        val bytes = file.readBytes()
        val text = decodeSmart(bytes)
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val result = mutableListOf<LocalParsedChapter>()
        var currentTitle = "正文"
        var currentParas = mutableListOf<String>()

        fun flush() {
            if (currentParas.isNotEmpty()) {
                result.add(LocalParsedChapter(currentTitle, currentParas))
                currentParas = mutableListOf()
            }
        }

        for (raw in lines) {
            val line = raw.trim().replace("\u3000", " ")
            if (line.isEmpty()) continue
            if (line.length <= 42 && CHAPTER_HEADING.matches(line)) {
                flush()
                currentTitle = line
            } else {
                currentParas.add(line)
            }
        }
        flush()

        // 若全书无章节标题，按每 120 段自动切分，保证流畅阅读
        if (result.size == 1 && result[0].paragraphs.size > 160) {
            val all = result[0].paragraphs
            return all.chunked(120).mapIndexed { idx, chunk ->
                LocalParsedChapter("第 ${idx + 1} 节", chunk)
            }
        }
        return result
    }

    private fun parseEpubChapters(file: File): List<LocalParsedChapter> {
        val chapters = mutableListOf<LocalParsedChapter>()
        ZipFile(file).use { zip ->
            val htmlEntries = zip.entries().toList()
                .filter { !it.isDirectory && (it.name.endsWith(".xhtml", true) || it.name.endsWith(".html", true) || it.name.endsWith(".htm", true)) }
                .sortedBy { it.name }
            for ((idx, entry) in htmlEntries.withIndex()) {
                val raw = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                val titleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(raw)
                val body = raw.substringAfter("<body", raw).substringAfter(">", raw).substringBefore("</body>", raw)
                val paras = body
                    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("</p>|</div>|</h[1-6]>", RegexOption.IGNORE_CASE), "\n")
                    .replace(HTML_TAG, "")
                    .replace("&nbsp;", " ")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&amp;", "&")
                    .split("\n")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (paras.isEmpty()) continue
                val title = titleMatch?.groupValues?.get(1)?.replace(HTML_TAG, "")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: paras.first().take(28).ifBlank { "第 ${idx + 1} 章" }
                chapters.add(LocalParsedChapter(title, paras))
            }
        }
        return chapters
    }

    private fun decodeSmart(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        val replacementCount = utf8.count { it == '\uFFFD' }
        return if (replacementCount > (utf8.length / 80).coerceAtLeast(3)) {
            String(bytes, GB18030)
        } else {
            utf8
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
