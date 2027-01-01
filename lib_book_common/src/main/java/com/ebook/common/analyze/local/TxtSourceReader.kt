package com.ebook.common.analyze.local

import com.ebook.common.store.BookStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.mozilla.universalchardet.UniversalDetector
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.Charset
import javax.inject.Inject

class TxtSourceReader @Inject constructor(
    private val store: BookStore,
    private val splitter: ChapterSplitter = ChapterSplitter(),
) : SourceReader {

    override fun buildChapters(source: BookSourceFile, sink: ChapterSink) =
        split(source, sink, legacy = false)

    /** 旧版将文件头 BOM 作为正文，可能多切出一章。仅用于核对旧目录。 */
    fun legacyChapters(source: BookSourceFile, sink: ChapterSink) =
        split(source, sink, legacy = true)

    private fun split(source: BookSourceFile, sink: ChapterSink, legacy: Boolean): Flow<ChapterEntry> = flow {
        // 显式 decoder 默认报告非法字节。直接传 Charset 会用替代字符静默改写正文。
        val decoder = try {
            Charset.forName(source.charset).newDecoder()
        } catch (e: IllegalArgumentException) {
            throw IOException("不支持的字符集：${source.charset}", e)
        }
        InputStreamReader(source.file.inputStream(), decoder).buffered().use { reader ->
            reader.mark(1)
            val hasBom = reader.read() == '\uFEFF'.code
            if (legacy && !hasBom) return@flow
            if (legacy || !hasBom) reader.reset()
            splitter.split(reader.lineSequence()).collect { chapter ->
                val ref = sink.write(chapter.index, chapter.paragraphs)
                emit(ChapterEntry(chapter.index, chapter.title, ref))
            }
        }
    }

    override suspend fun readChapter(entry: ChapterEntry, location: BookLocation): ChapterContent =
        ChapterContent(entry.title, store.readParagraphs(location, entry.index, entry.contentRef))

    override fun probeCharset(file: File): String {
        val detector = UniversalDetector(null)
        val buffer = ByteArray(4096)
        file.inputStream().use { input ->
            var remaining = 512 * 1024
            while (remaining > 0 && !detector.isDone) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count < 0) break
                detector.handleData(buffer, 0, count)
                remaining -= count
            }
        }
        detector.dataEnd()
        return detector.detectedCharset ?: Charsets.UTF_8.name()
    }
}
