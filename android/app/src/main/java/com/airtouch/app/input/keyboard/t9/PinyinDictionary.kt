package com.airtouch.app.input.keyboard.t9

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.IOException
import java.io.Reader
import java.util.concurrent.Executors

/**
 * 内置拼音词库（九键中文输入的基础）。
 *
 * ## 为什么非要一份词库
 * 九键的每一次按键都对应 3~4 个字母（`5` = jkl），所以「用户到底打的是哪个拼音」在按键层面是
 * **不可知**的 —— 只有词库能把 `5426` 还原成 `jian`/`lian`/`jiao` 再落到汉字。电脑端的输入法
 * 帮不上忙：九键这种键位本来就不是它认得的输入方式，而中文也没法用虚拟键码表达（见协议 §2.7）。
 *
 * ## 资源格式
 * `assets/pinyin_dict.txt`，按行、制表符分隔，由 `tools/build-pinyin-dict.mjs` 生成：
 * ```
 * #chars
 * 64<TAB>你尼泥呢…
 * #words
 * 64426<TAB>你好
 * ```
 * - `#chars`：键是**某个音节的九键数字**，值是这个数字下所有音节的汉字，按字频降序。
 *   注意不同音节可能落在同一个数字上（`9426` 既可能是 `xian` 也可能是 `zhao`），
 *   它们**共用一行** —— 这正是九键想要的：打 `9426` 就该同时看到「先」和「找」。
 * - `#words`：整词候选，键是各字音节数字的拼接（`你好` = `64` + `426` = `64426`），按词频降序。
 *   生成脚本按每个字的**主拼音**拼键，所以多音字词会与真实读音不一致（`银行` 落在 `9469464`，
 *   因为「行」取的是 zhǎng 的音）—— 这类词查不到，会退化成逐音节候选。这是刻意的妥协：要「修正」
 *   它就得同时改生成脚本和这里的查询规则。
 * - `#` 开头的行与空行都是注释。
 *
 * ## 第二份资源：`assets/pinyin_syllables.txt`（音节 → 汉字）
 * 上面那份的键是**数字**，同一个数字键上挤着好几个音节（`9826` = yuan ∪ xuan ∪ zuan），
 * 所以它回答不了「哪些字是 xuan 这个音节的」。九键左侧音节栏一旦锁定某个音节，顶部候选就必须
 * 只给这个音节的字 —— 这份以**音节**为键的表就是干这个的（由 `tools/gen-t9-syllables.mjs`
 * 用「汉字读音 ∩ 该数字键上的音节」归并生成，按词库里的字频降序）。
 * 文件缺失时退化成空表：候选会退回"按数字键摊开"，功能降级但不会崩。
 *
 * ## 线程
 * 解析在后台线程做（资源约几十 KB、上万个汉字，主线程上解析会卡住第一帧），完成后回主线程回调。
 * 没加载完时 [cached] 返回 null，界面据此显示「词库载入中」，而不是假装没有候选。
 */
class PinyinDictionary(
    private val charsByDigits: Map<String, String>,
    private val wordsByDigits: Map<String, List<String>>,
    /** 音节 → 该音节的高频汉字（按字频降序）；没有这份资源时为空表 */
    private val charsBySyllable: Map<String, String> = emptyMap(),
) {

    /**
     * **联想索引**：前缀（1 个字 / 2 个字）→ 以它开头的词。
     *
     * 词库本身是「按数字键查词」，没法回答「打了『你』之后下一句能接什么」；联想要的是**按汉字前缀**
     * 查找，所以这里在建表时顺手倒排一份。只有在构造时算一次（解析本来就在后台线程），运行时零成本。
     *
     * 顺序：同一前缀下保持词库里的相对顺序（词库是按词频排的，所以靠前的就是常用词）。
     */
    private val wordsByPrefix: Map<String, List<String>> = run {
        val acc = HashMap<String, MutableList<String>>()
        for (list in wordsByDigits.values) {
            for (word in list) {
                if (word.length < 2) continue          // 单字不是"词"，做联想没有意义
                val head1 = word.substring(0, 1)
                acc.getOrPut(head1) { ArrayList() }.add(word)
                if (word.length >= 3) {
                    val head2 = word.substring(0, 2)
                    acc.getOrPut(head2) { ArrayList() }.add(word)
                }
            }
        }
        acc
    }

    /** 某个数字序列上的候选汉字（按字频降序）。没有对应汉字返回空串 */
    fun charsFor(digits: String): String = charsByDigits[digits].orEmpty()

    /**
     * 某个**音节**的高频汉字（按字频降序），如 `xuan` → 选/悬/宣/玄/旋…
     *
     * 与 [charsFor] 的区别：那个按数字键查，会把同键其它音节的字一起给你（`9826` 上的 yuan 和 zuan）；
     * 这个按音节查，是"锁定音节"之后顶部候选唯一正确的来源。资源缺失时返回空串，
     * 引擎会退回 [charsFor]（[com.airtouch.app.input.keyboard.t9.T9PinyinEngine.charsOf] 里处理）。
     */
    fun charsForSyllable(syllable: String): String = charsBySyllable[syllable].orEmpty()

    /** 有汉字表的音节个数（诊断/测试用） */
    val syllableCount: Int get() = charsBySyllable.size

    /** 某个数字序列对应的整词候选（按词频降序） */
    fun wordsFor(digits: String): List<String> = wordsByDigits[digits].orEmpty()

    /** 这个数字序列能不能自成一个音节（拼音切分时用） */
    fun isSyllable(digits: String): Boolean = charsByDigits.containsKey(digits)

    /**
     * **联想**：以 [text] 的结尾为上下文的常用词，用来在「上屏一个字/词之后」继续给候选。
     *
     * 先用**两个字**的上下文找（更准，例如「你好」→ 你好吗），找不到再用**最后一个字**
     * （「你」→ 你好/你们/你的…）。返回的列表里不会出现和上下文完全相同的那个词。
     *
     * @param limit 最多返回几个
     */
    fun predictions(text: String, limit: Int): List<String> {
        if (text.isEmpty() || limit <= 0) return emptyList()
        val out = ArrayList<String>(limit)
        if (text.length >= 2) {
            for (word in wordsByPrefix[text.substring(text.length - 2)].orEmpty()) {
                if (word == text) continue
                out.add(word)
                if (out.size >= limit) return out
            }
        }
        for (word in wordsByPrefix[text.substring(text.length - 1)].orEmpty()) {
            if (word == text || out.contains(word)) continue
            out.add(word)
            if (out.size >= limit) break
        }
        return out
    }

    /** 词库里一共有多少词条（诊断/测试用） */
    val wordCount: Int get() = wordsByDigits.values.sumOf { it.size }

    /** 词库是否成功读到了内容。空词库只可能是「资源损坏/没打进包」，界面要如实提示 */
    val isEmpty: Boolean get() = charsByDigits.isEmpty()

    companion object {
        const val ASSET_NAME = "pinyin_dict.txt"

        /** 音节 → 汉字（`xuan<TAB>选悬宣玄…`，段头 `#syllables`） */
        const val ASSET_SYLLABLES = "pinyin_syllables.txt"

        private const val SECTION_CHARS = "#chars"
        private const val SECTION_WORDS = "#words"

        private const val SECTION_NONE = 0
        private const val SECTION_CHARS_ID = 1
        private const val SECTION_WORDS_ID = 2

        @Volatile
        private var instance: PinyinDictionary? = null

        private val loader = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pinyin-dict-load").apply { isDaemon = true }
        }
        private val mainHandler = Handler(Looper.getMainLooper())

        /** 已经加载好的词库；还在加载中返回 null */
        fun cached(): PinyinDictionary? = instance

        /**
         * 后台加载一次并缓存在进程里，完成后在主线程回调 [onLoaded]。
         *
         * 重复调用只会解析一次：词库是不可变数据，进程内共享即可。
         */
        fun loadAsync(context: Context, onLoaded: (PinyinDictionary) -> Unit) {
            instance?.let {
                onLoaded(it)
                return
            }
            val appContext = context.applicationContext
            loader.execute {
                val dictionary = try {
                    appContext.assets.open(ASSET_NAME).bufferedReader().use { parse(it) }
                } catch (e: IOException) {
                    // 读不到就退化成空词库：九键仍然能打英文/标点，只是没有中文候选，
                    // 比让整个键盘崩掉要好。
                    PinyinDictionary(emptyMap(), emptyMap())
                }
                // 音节汉字表是**可选**资源：单独读、单独失败，坏了也不影响上面那份主词库
                val syllables = try {
                    appContext.assets.open(ASSET_SYLLABLES).bufferedReader().use { parseSyllables(it) }
                } catch (e: IOException) {
                    emptyMap()
                }
                val loaded = PinyinDictionary(
                    charsByDigits = dictionary.charsByDigits,
                    wordsByDigits = dictionary.wordsByDigits,
                    charsBySyllable = syllables,
                )
                instance = loaded
                mainHandler.post { onLoaded(loaded) }
            }
        }

        /** 解析词库文本。纯函数、不碰 Android，便于单独验证 */
        fun parse(reader: Reader): PinyinDictionary {
            val chars = HashMap<String, String>()
            val words = HashMap<String, MutableList<String>>()
            var section = SECTION_NONE
            val lines = if (reader is BufferedReader) reader else reader.buffered()

            while (true) {
                val raw = lines.readLine() ?: break
                val text = raw.trim()
                if (text.isEmpty()) continue

                if (text.startsWith("#")) {
                    section = when {
                        text.startsWith(SECTION_CHARS) -> SECTION_CHARS_ID
                        text.startsWith(SECTION_WORDS) -> SECTION_WORDS_ID
                        else -> section
                    }
                    continue
                }

                val tab = text.indexOf('\t')
                if (tab <= 0) continue
                val key = text.substring(0, tab).trim()
                val value = text.substring(tab + 1).trim()
                if (key.isEmpty() || value.isEmpty()) continue

                when (section) {
                    SECTION_CHARS_ID -> chars[key] = value
                    SECTION_WORDS_ID -> words.getOrPut(key) { ArrayList() }
                        .addAll(value.split(' ').filter { it.isNotEmpty() })
                }
            }
            return PinyinDictionary(chars, words)
        }

        /**
         * 解析「音节 → 汉字」表（`pinyin_syllables.txt`）。
         *
         * 格式极简：`#syllables` 段头 + 每行 `音节<TAB>汉字…`；`#` 开头与空行都是注释。
         * 这是可选资源，坏了只是候选精度下降，不抛异常给上层。
         */
        fun parseSyllables(reader: Reader): Map<String, String> {
            val out = HashMap<String, String>()
            val lines = if (reader is BufferedReader) reader else reader.buffered()
            while (true) {
                val raw = lines.readLine() ?: break
                val text = raw.trim()
                if (text.isEmpty() || text.startsWith("#")) continue
                val tab = text.indexOf('\t')
                if (tab <= 0) continue
                val key = text.substring(0, tab).trim()
                val value = text.substring(tab + 1).trim()
                if (key.isEmpty() || value.isEmpty()) continue
                out[key] = value
            }
            return out
        }
    }
}
