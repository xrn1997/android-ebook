package com.ebook.common.analyze.local

import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.text.TextNormalizer
import java.io.File
import kotlinx.coroutines.flow.Flow

/** 枚举名写入 book_shelf.book_format，网络书没有可导入的文件扩展名。 */
enum class BookFormat {
    TXT, EPUB, NETWORK;

    companion object {
        fun fromExtension(ext: String): BookFormat? =
            entries.firstOrNull { it != NETWORK && it.name.equals(ext, ignoreCase = true) }
    }
}

/**
 * 一本书内容仓库的定位值类型（spec §4）。
 *
 * reader 只认它、不认 `File` 也不认 `Uri`：§13 的 SAF 迁移将来只换这个类型的构造方式，
 * 读取路径一行不动。[bookId] 就是 `book_shelf.note_url`（本地书即内容 md5）；磁盘上的书目录名
 * 由 `BookStore` 从它派生，不是它本身——本地书的 md5 已是合法单段名故派生后原样，网络书的
 * note_url 是 URL（含分隔符）故派生成 md5 目录名，见 `BookStore.dirName`。
 *
 * @property sourceUrl 该书的**书源归属**（`book_shelf.tag`，值即书源 URL）。多书源共存（见 ADR-0016）后
 * 「用哪个 parser 抓正文」是书级属性而非全局属性，故与 [bookId]、[format] 同处一个书级定位值类型——
 * 放这里 `ChapterReader.readChapter` 的签名就不用动，也不会有 reader 漏拿归属。
 * 本地书没有书源，一律传 `BookShelfEntity.LOCAL_TAG`（`resolveSource` 对它返回 `SourceBinding.Local`，
 * 且本地书按 [format] 路由到 TXT/EPUB reader，根本走不到取 parser 那一步）。
 *
 * **这个字段刻意没有默认值**：给了默认值就等于允许「新构造点忘记传归属」，而漏传的后果是
 * 静默的——正文会退回默认书源去抓（本地书则永远抓不到），错的还是数据而非编译。让编译器逐个
 * 点名 10 处构造点才是想要的迁移方式（本仓迁移约定「不要为向后兼容留半套机制」）。
 */
data class BookLocation(
    val bookId: String,
    val format: BookFormat,
    val sourceUrl: String,
    /** 试读没有已持久化的目录，不能按序号认领旧版网络缓存。 */
    val allowLegacyCache: Boolean = true,
)

/** 待导入的源文件：路径 + 已探测出的编码（探测一次即固化，见 spec §7） */
data class BookSourceFile(val file: File, val charset: String)

/**
 * 章节索引行，与 `chapter_list` 一一对应。
 * [contentRef] 是"正文在哪"：本地书为 `books/<bookId>/c00042.txt` 相对路径，
 * 网络书（M1b）为章节 URL（spec §4 §5 决定 3）。
 */
data class ChapterEntry(
    val index: Int,
    val title: String,
    val contentRef: String,
    /** 网络章跳过已有副本，抓取成功才替换。 */
    val forceRefresh: Boolean = false,
)

/**
 * 一章的内容。
 *
 * [paragraphs] 从 reader 出来时是**章文件里的原文**（存储层不清洗，spec §4）；
 * 规范化由读取管线在入缓存之前做一次（`BookRepository.loadChapter` → `TextNormalizer`），
 * 所以下游（分页渲染等）拿到的始终是「规范化后的纯段落」，不含缩进等表现层字符。
 * 段评锚点尚未落地，其口径以 `docs/specs/local-book-import-design.md` §9.1 的设计记录为准：
 * 它同样建立在上述规范化结果之上，掺进表现层会让锚点随渲染规则漂移。
 * [displayText] 才是给分页与渲染共用的文本（spec §8）。
 */
data class ChapterContent(val title: String, val paragraphs: List<String>) {

    val displayText: String get() = TextNormalizer.toDisplayText(paragraphs)
}

/** 切章时逐章落盘，返回提交后可用的正文引用。 */
interface ChapterSink {
    /** 写一章正文，返回该章的 content_ref */
    suspend fun write(index: Int, paragraphs: List<String>): String
}

/** 本地书从原件提取元数据、封面和章节。阅读时和网络书共用 [ChapterReader]。 */
interface SourceReader : ChapterReader {
    fun readMetadata(file: File): ParsedBookMeta = ParsedBookMeta.fromFile(file.name)

    /**
     * 扫一遍源文件，切分章节并逐章写入 [sink]，冷流收集时才推进。
     * 返回的 [Flow] 元素与写入顺序一致。
     */
    fun buildChapters(source: BookSourceFile, sink: ChapterSink): Flow<ChapterEntry>

    /** 探测源文件编码。TXT 需要猜，容器格式自带声明，故默认 UTF-8 */
    fun probeCharset(file: File): String = "UTF-8"

    /** 封面只写入尚未提交的暂存目录。 */
    fun extractCover(source: BookSourceFile, targetDir: File) {}
}
