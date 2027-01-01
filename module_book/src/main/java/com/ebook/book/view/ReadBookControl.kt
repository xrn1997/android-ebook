package com.ebook.book.view

import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import com.ebook.book.R
import com.ebook.common.store.ReaderPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 阅读设置的不可变快照。
 *
 * `ReadBookControl` 的属性是普通 `var`（非 Compose State），页面读它不会随写入重组。
 * 快照是把「设置」变成一个可观察值的唯一出口：页面收集 [ReadBookControl.settings]，
 * 面板改设置后正文的纸张色、字号、点击翻页开关即时生效，不需要页面再各存一份镜像。
 */
@Immutable
data class ReaderSettings(
    val textKindIndex: Int,
    val textSize: Int,
    /** 段距（dp）：由页面按当前 density 换算，不能在单例初始化时固化成 px。 */
    val textExtraDp: Float,
    val textDrawableIndex: Int,
    val textColor: Int,
    val textBackground: Int,
    val canClickTurn: Boolean,
    val canKeyTurn: Boolean,
    val turnModeIndex: Int,
)

/**
 * ReadBookControl
 * 内存缓存 + SP 持久化，避免频繁 I/O。
 */
object ReadBookControl {

    private val preferences get() = ReaderPreferences.config
    const val DEFAULT_TEXT = 2
    const val DEFAULT_BG = 1
    const val DEFAULT_TURN_MODE = 0

    /** 翻页方式档数：0 = 左右翻页，1 = 上下滚屏（顺序即设置面板的展示顺序） */
    private const val TURN_MODE_COUNT = 2

    /** 字体样式 */
    data class TextKind(val textSize: Int, val textExtraDp: Float)

    /**
     * 背景主题
     *
     * @param labelRes 主题展示名的字符串资源——配色值本身无法向读者表达"这是哪一档"，
     * 字体面板的色卡需要这个名字把「所见」与「所选」对上（见 reader/FontPanel.kt）
     */
    data class TextDrawable(val textColor: Int, val textBackground: Int, val labelRes: Int)

    /** 字体样式列表（初始化一次；段距保持 dp，由渲染层按当前 density 换算） */
    private val textKindList: List<TextKind> = listOf(
        TextKind(14, 6.5f),
        TextKind(16, 8f),
        TextKind(17, 9f),
        TextKind(20, 11f),
        TextKind(22, 13f),
        TextKind(24, 15f),
        TextKind(26, 17f),
        TextKind(30, 21f)
    )

    /** 背景主题列表（初始化一次，顺序即字体面板色卡的展示顺序） */
    private val textDrawableList: List<TextDrawable> = listOf(
        TextDrawable("#3E3D3B".toColorInt(), "#F3F3F3".toColorInt(), R.string.theme_paper),//白
        TextDrawable("#5E432E".toColorInt(), "#DCD1BC".toColorInt(), R.string.theme_sepia),//黄
        TextDrawable("#22482C".toColorInt(), "#E1F0D9".toColorInt(), R.string.theme_green),//绿
        TextDrawable("#808080".toColorInt(), "#2D2D33".toColorInt(), R.string.theme_dark)//黑
    )

    // ----------------------------
    // 内存缓存属性
    // ----------------------------
    var textKindIndex: Int
        private set
    var textDrawableIndex: Int
        private set
    var textSize: Int
        private set
    var textExtraDp: Float
        private set
    var textColor: Int
        private set
    var textBackground: Int
        private set
    var canClickTurn: Boolean
        private set
    var canKeyTurn: Boolean
        private set

    /**
     * 翻页方式索引：0 = 左右翻页，1 = 上下滚屏（顺序即设置面板的展示顺序）。
     *
     * 落 SP 的是索引而不是枚举名（与 textKindIndex/textDrawableIndex 同口径）：
     * 索引越界能回落默认，枚举名一旦改名就会让老数据解析失败。
     * 枚举只有 reader 包的 `ReaderTurnMode` 一份，由页面换算成导航判据。
     */
    var turnModeIndex: Int
        private set

    init {
        // 从 SP 初始化（只读一次）
        textKindIndex = preferences.getInt("textKindIndex", DEFAULT_TEXT)
        if (textKindIndex !in textKindList.indices) textKindIndex = DEFAULT_TEXT
        textSize = textKindList[textKindIndex].textSize
        textExtraDp = textKindList[textKindIndex].textExtraDp

        textDrawableIndex = preferences.getInt("textDrawableIndex", DEFAULT_BG)
        if (textDrawableIndex !in textDrawableList.indices) textDrawableIndex = DEFAULT_BG
        textColor = textDrawableList[textDrawableIndex].textColor
        textBackground = textDrawableList[textDrawableIndex].textBackground

        canClickTurn = preferences.getBoolean("canClickTurn", true)
        canKeyTurn = preferences.getBoolean("canKeyTurn", true)

        turnModeIndex = preferences.getInt("turnModeIndex", DEFAULT_TURN_MODE)
        // 越界回落默认：默认是左右翻页，老用户升级后行为不变，不会一觉醒来变成滚屏
        if (turnModeIndex !in 0 until TURN_MODE_COUNT) turnModeIndex = DEFAULT_TURN_MODE
    }

    // ----------------------------
    // 可观察快照
    // ----------------------------
    private val _settings = MutableStateFlow(snapshot())
    val settings: StateFlow<ReaderSettings> = _settings.asStateFlow()

    private fun snapshot() = ReaderSettings(
        textKindIndex = textKindIndex,
        textSize = textSize,
        textExtraDp = textExtraDp,
        textDrawableIndex = textDrawableIndex,
        textColor = textColor,
        textBackground = textBackground,
        canClickTurn = canClickTurn,
        canKeyTurn = canKeyTurn,
        turnModeIndex = turnModeIndex,
    )

    /** 每次写入后推一份新快照；越界被忽略时属性没变，不必推。 */
    private fun publish() {
        _settings.value = snapshot()
    }

    // ----------------------------
    // 更新方法（避免 setter 与属性名冲突）
    // ----------------------------

    fun updateTextKindIndex(index: Int) {
        if (index !in textKindList.indices) return
        textKindIndex = index
        textSize = textKindList[index].textSize
        textExtraDp = textKindList[index].textExtraDp
        preferences.edit { putInt("textKindIndex", index) }
        publish()
    }

    fun updateTextDrawableIndex(index: Int) {
        if (index !in textDrawableList.indices) return
        textDrawableIndex = index
        textColor = textDrawableList[index].textColor
        textBackground = textDrawableList[index].textBackground
        preferences.edit { putInt("textDrawableIndex", index) }
        publish()
    }

    fun setCanClickTurn(enable: Boolean) {
        canClickTurn = enable
        preferences.edit { putBoolean("canClickTurn", enable) }
        publish()
    }

    fun setCanKeyTurn(enable: Boolean) {
        canKeyTurn = enable
        preferences.edit { putBoolean("canKeyTurn", enable) }
        publish()
    }

    fun updateTurnModeIndex(index: Int) {
        if (index !in 0 until TURN_MODE_COUNT) return
        turnModeIndex = index
        preferences.edit { putInt("turnModeIndex", index) }
        publish()
    }

    // ----------------------------
    // 工具方法
    // ----------------------------
    fun getTextKindList(): List<TextKind> = textKindList
    fun getTextDrawableList(): List<TextDrawable> = textDrawableList
}
