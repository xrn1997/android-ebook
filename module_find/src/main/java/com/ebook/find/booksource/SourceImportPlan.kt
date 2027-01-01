package com.ebook.find.booksource

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.ScriptSourceRule
import com.ebook.api.entity.SourceDefinition
import com.ebook.api.entity.SourceFormat
import com.ebook.api.entity.SourceFormatDetector
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceCodec
import com.ebook.common.analyze.source.SourceImportCondition
import com.ebook.common.analyze.source.SourceImportConflict
import com.ebook.common.analyze.source.SourceImportTarget
import com.ebook.common.analyze.source.SourceStorageJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** 每条只保留所属格式的载荷。目标快照决定覆盖提示，也是确认写入的前提。 */
data class ImportPreviewItem(
    val format: SourceFormat,
    val nativeRule: BookSourceRule? = null,
    val scriptRule: ScriptSourceRule? = null,
    val scriptRawJson: String = "",
    val scriptWarnings: List<ScriptWarning> = emptyList(),
    val validation: ValidationResult,
    val target: SourceImportTarget? = null,
    val overwriteFormat: SourceFormat? = target?.format,
) {
    val willOverwrite: Boolean get() = overwriteFormat != null
    val isValid: Boolean get() = validation is ValidationResult.Valid

    val displayName: String
        get() = when (format) {
            SourceFormat.NATIVE -> nativeRule?.name.orEmpty()
            SourceFormat.SCRIPT -> scriptRule?.bookSourceName.orEmpty()
        }

    /** 展示地址（取法同 [displayName]，也是「将覆盖」判定的输入） */
    val displayUrl: String
        get() = when (format) {
            SourceFormat.NATIVE -> nativeRule?.url.orEmpty()
            SourceFormat.SCRIPT -> scriptRule?.bookSourceUrl.orEmpty()
        }
}

/** 本地文件和同步下载共用逐条预览与提交，脚本原文不经模型重编码。 */
@Singleton
class SourceImportPlan @Inject constructor(
    private val sourceAdmin: SourceAdmin,
    private val sourceCodec: SourceCodec,
) {

    /** 解析结论：要么得到预览清单，要么整段文本读不出任何书源对象 */
    sealed interface ParseResult {
        data class Parsed(val items: List<ImportPreviewItem>) : ParseResult
        data object Unreadable : ParseResult
    }

    /** 覆盖计入成功，预览后发生变化的条目计入失败，只有真正的写入错误需要上报。 */
    data class CommitResult(
        val success: Int,
        val overwritten: Int,
        val failed: Int,
        val conflicts: Int,
        val failures: List<Throwable>,
    )

    suspend fun parse(jsonStr: String): ParseResult {
        val items = splitJsonObjects(jsonStr).map { (obj, raw) -> toPreviewItem(obj, raw, local = true) }
        return if (items.isEmpty()) ParseResult.Unreadable else ParseResult.Parsed(items)
    }

    /** 同步只接收一个对象，校验和落库都用同一份原文，避免重排字段或改写转义。 */
    internal suspend fun previewBackup(raw: String): ImportPreviewItem? {
        if (!raw.trimStart().startsWith('{')) return null
        val (obj, original) = splitJsonObjects(raw).singleOrNull() ?: return null
        return toPreviewItem(obj, original, local = false)
    }

    suspend fun commit(
        items: List<ImportPreviewItem>,
        stillOwner: () -> Boolean = { true },
    ): CommitResult {
        var success = 0
        var overwritten = 0
        var conflicts = 0
        val failures = mutableListOf<Throwable>()
        for (item in items) {
            currentCoroutineContext().ensureActive()
            if (!stillOwner()) throw CancellationException()
            if (!item.isValid) continue
            val target = requireNotNull(item.target)
            val condition = SourceImportCondition(target, stillOwner)
            val result = when (item.format) {
                SourceFormat.SCRIPT -> sourceAdmin.addScriptSource(item.scriptRawJson, condition)
                SourceFormat.NATIVE -> sourceAdmin.addSource(requireNotNull(item.nativeRule), condition)
            }
            when (val error = result.exceptionOrNull()) {
                null -> {
                    success++
                    if (target.format != null) overwritten++
                }
                is SourceImportConflict -> conflicts++
                is CancellationException -> throw error
                else -> failures += error
            }
        }
        return CommitResult(success, overwritten, items.size - success, conflicts, failures)
    }

    private fun splitJsonObjects(jsonStr: String): List<Pair<JSONObject, String>> = try {
        val text = jsonStr.trim()
        when {
            text.startsWith("[") -> {
                val array = JSONArray(text)
                val objects = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                val originals = text.objectSlices()
                if (objects.size == originals.size) objects.zip(originals)
                else objects.map { it to it.toString() }
            }

            text.startsWith("{") -> listOf(JSONObject(text) to jsonStr)

            // 既不是数组也不是对象（空文件、纯文本、HTML 错误页存成的 .json）
            else -> emptyList()
        }
    } catch (_: JSONException) {
        emptyList()
    }

    /** JSONArray 负责解析。这里只取顶层对象的原文边界，遇到非标准引号或注释沿用旧导入方式。 */
    private fun String.objectSlices(): List<String> {
        val slices = mutableListOf<String>()
        var depth = 0
        var start = 0
        var quoted = false
        var escaped = false
        for ((i, c) in withIndex()) {
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
                continue
            }
            when (c) {
                '"' -> quoted = true
                '\'', '/', '#' -> return emptyList()
                '{', '[' -> {
                    if (depth == 1 && c == '{') start = i
                    depth++
                }
                '}', ']' -> {
                    depth--
                    if (depth == 1 && c == '}') slices.add(substring(start, i + 1))
                    if (depth == 0) break
                }
            }
        }
        return slices
    }

    private suspend fun toPreviewItem(obj: JSONObject, raw: String, local: Boolean): ImportPreviewItem =
        if (SourceFormatDetector.detect(obj.keys().asSequence().toSet()) == SourceFormat.SCRIPT) {
            toScriptPreviewItem(obj, raw, local)
        } else {
            toNativePreviewItem(obj, if (local) obj.toString() else raw)
        }

    /** 解码失败时保留名称和地址，便于用户识别未通过的条目。 */
    private suspend fun toNativePreviewItem(obj: JSONObject, raw: String): ImportPreviewItem {
        val rule = sourceCodec.importFromJson(raw)
            ?: BookSourceRule(
                name = obj.optString("name"),
                url = obj.optString("url"),
            )
        return ImportPreviewItem(
            format = SourceFormat.NATIVE,
            nativeRule = rule,
            validation = BookSourceValidator.validate(rule),
            target = sourceAdmin.previewImport(SourceDefinition.Native(rule)),
        )
    }

    /** 脚本顶层字段解码失败时无法判断能力，不用默认值推断警示。 */
    private suspend fun toScriptPreviewItem(obj: JSONObject, original: String, local: Boolean): ImportPreviewItem {
        // 检查解码后的脚本标记，备份仍用原文字节校验与入库。
        val normalized = obj.toString()
        val originalRule = SourceStorageJson.parseOrNull(original)
        // 兼容旧版能导入的宽松文件。远端备份必须严格按原文校验。
        val raw = if (local && originalRule == null) normalized else original
        val decoded = originalRule ?: if (local) SourceStorageJson.parseOrNull(normalized) else null
        val script = decoded ?: ScriptSourceRule(
            bookSourceName = obj.optString("bookSourceName"),
            bookSourceUrl = obj.optString("bookSourceUrl"),
        )
        val check = BookSourceValidator.validateScript(script, normalized)
        val validation = if (decoded == null) {
            ValidationResult.Invalid(listOf(ValidationReason.SCRIPT_UNPARSABLE) + check.reasons)
        } else {
            check.result
        }
        return ImportPreviewItem(
            format = SourceFormat.SCRIPT,
            scriptRule = script,
            scriptRawJson = raw,
            scriptWarnings = if (decoded == null) emptyList() else check.warnings,
            validation = validation,
            target = sourceAdmin.previewImport(
                SourceDefinition.Script(raw, name = script.bookSourceName, url = script.bookSourceUrl),
            ),
        )
    }
}
