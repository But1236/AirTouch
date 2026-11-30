package com.airtouch.app.input.keyboard.t9

import kotlin.math.min

/**
 * 九键拼音引擎（本地轻量词库版）。
 *
 * 纯 Kotlin、不依赖 Android（只依赖 [T9Syllables] 的音节表与 [PinyinDictionary] 的汉字/词组），
 * 因此可以脱离设备单独推理。界面**不参与任何候选计算** —— 键盘只把数字串交进来，拿候选和
 * 音节列表回去显示。
 *
 * ## 三份数据各管什么
 * | 数据 | 回答的问题 | 例 |
 * |---|---|---|
 * | [T9Syllables]（424 个音节常量） | 这串数字**能读成哪些音节**、怎么切成音节 | `9826` → yuan/xuan/zuan；`64426` → `ni'hao` |
 * | `pinyin_syllables.txt`（音节 → 汉字） | 这个**音节**下有哪些高频汉字 | `xuan` → 宣/悬/旋/玄/选… |
 * | `pinyin_dict.txt`（数字键 → 汉字/词组） | 这串数字上挂着哪些汉字、有哪些现成词组 | `64426` → 你好 |
 *
 * 为什么音节级汉字表是必需的：`pinyin_dict.txt` 的键是**数字**，同一个数字键上有好几个音节
 * （`9826` = yuan∪xuan∪zuan），只按数字查根本分不出「原」属于 yuan 而「宣」属于 xuan；而左栏一旦
 * 锁定某个音节，顶部候选就必须只给这个音节的字。
 *
 * ## 候选是怎么排出来的（[candidates]）
 * 1. **整词**：`64426` 直接命中词表的「你好」，一个候选就是完整的一个词；`64426` + `62` → 「你好吗」同理；
 * 2. **按音节切分组合**：把数字串切成若干音节（[segmentations]，可能有多种切法），每个音节取其
 *    高频汉字拼成候选。单个音节的切法摊开该音节的前 [COMBO_CHARS] 个字（`9426` → 先/找/现…，等于
 *    旧引擎"整串当音节"的行为，但现在按音节分组，点左栏就能收窄）；两个以上音节时，前面的音节取
 *    最高频字、**最后两个音节各取前 [COMBO_CHARS] 个字做组合**，于是 `64'426` 既有「你好」也有
 *    「泥嚎」这类备选；
 * 3. **锁定前缀**：左栏点了音节就把该音节钉死（[candidates] 的 `locked` 参数），前缀只用锁定的音节，
 *    剩下的数字继续按 2 组合 —— 这就是「点音节 → 立刻刷新顶部汉字列表」的实现；
 * 4. **兜底**：永远补一个「原样数字」候选，用户不会因为切不出音节而卡住。
 *
 * ## 排序用的「频率」
 * 词库里的汉字已经按字频降序，音节表也是按"带这个音节的汉字个数"降序，所以这里统一用**下标**当频率
 * 代理（越靠前越常用），不需要额外的频率表。
 */
object T9PinyinEngine {

    /** 一个候选项 */
    data class Candidate(val text: String, val kind: Kind)

    /** 候选的来源（仅用于调试/统计，界面一视同仁） */
    enum class Kind {
        /** 词表里的整词（`#words` 命中），且数字串已拼完整 */
        WORD,

        /** 由音节汉字拼出来的字/组合，且数字串已拼完整 */
        CHAR,

        /**
         * **尾音节还没拼完**时给的候选：`644` 里的 `4` 是 hao/han/ha… 的开头，
         * 既可能是词（`ni` + `ha*` → 你好），也可能是猜的字（你 + 哈/和…）。
         */
        PARTIAL,

        /** 上屏之后给出的联想词 */
        PREDICT,

        /** 原样输出数字串，兜底用 */
        RAW,
    }

    /** 一次最多给几个候选（顶部候选栏横向滚动，24 个够滑两屏） */
    const val DEFAULT_LIMIT = 24

    /** 最长接受多少个数字键：够打六个音节，再长说明用户在乱按 */
    const val MAX_DIGITS = 24

    /** 单个音节的数字最长 6 位（`zhuang` = 948264） */
    private const val MAX_SYLLABLE_DIGITS = 6

    /** 左侧音节栏最多列几个音节（正常一屏也就 3~8 个，防极端情况刷屏） */
    private const val SYLLABLE_LIMIT = 32

    /**
     * 左栏在"尾音节还没拼完"时最多列几个音节。
     *
     * 这时要列的是**所有以这半截数字开头的音节**（`4` → ha/hai/han/hang/hao/he/hei/hen/… 几十个），
     * 比整音节的情况多得多，所以单独给一个更宽的上限（栏本身是 LazyColumn，能滚）。
     */
    private const val PREFIX_SYLLABLE_LIMIT = 64

    /**
     * "尾音节还没拼完"时，最多拿几个候选音节去拼词 / 猜字。
     *
     * 这些音节是按字频排过序的，取前 8 个已经能覆盖绝大多数后续输入；取多了只是让候选栏变脏。
     */
    private const val PARTIAL_SYLLABLES = 8

    /** 多音节组合时，最后两个音节各取前多少个字（上限 6×6=36，够填满候选栏） */
    private const val COMBO_CHARS = 6

    /** 一次最多保留几种切分（按"音节数少 + 音节常用"排序） */
    private const val MAX_SEGMENTATIONS = 6

    /**
     * 同一个数字键上有多个音节时，每个位置最多展开几个音节。
     *
     * `9826` 一个键上就有 yuan/xuan/zuan 三个，只取一个会让「宣」这种常用字看不见；取 8 是为了
     * 覆盖最挤的数字键（`94` = yi/xi/zi、`426` = han/gan/hao/gao…）—— 抽掉任何一个都可能让
     * 「你好」这种组合失去成立的机会。
     */
    private const val MAX_SAME_KEY = 8

    /**
     * 每个位置至少保留多少种切法（内部剪枝用，独立于调用方要的 [MAX_SEGMENTATIONS]）。
     *
     * 剪得太狠会把好组合剪掉：`64426` 的右半段 `426` 如果只留 3 个单音节切法，
     * `hao` 一旦排在 `han/gan/gao` 后面就没了，「ni'hao → 你好」也就无从谈起。
     */
    private const val MEMO_KEEP = 12

    /**
     * 切分时每多一个音节扣的分。
     *
     * 必须 **> 1**（单个音节的最高分是 1）：否则「yu + a + o」这种碎切法会靠音节数量反超
     * `9826` 本该有的单音节读法「yuan」。同时必须 **< [WORD_BONUS]**，否则词表里的
     * 「你好」压不过「米 + 汉」。
     */
    private const val SYLLABLE_PENALTY = 1.2

    /** 相邻两个音节合起来正好命中词表时的加分，必须大于 [SYLLABLE_PENALTY]（`你好` 靠它胜出） */
    private const val WORD_BONUS = 2.5

    /** 音节字表跟数字键字表对不上时的兜底字频下标 */
    private const val SYLLABLE_FALLBACK_INDEX = 20

    // ------------------------------------------------------------------
    // ① 数字串 → 合法音节（左侧过滤栏）
    // ------------------------------------------------------------------

    /**
     * 当前数字串能读成的**全部合法音节**，按常用度排序。
     *
     * - 整串就是一个音节时，只给整串的音节：`9826` → yuan / xuan / zuan；
     * - **尾音节还没拼完**时（`644` 里的最后那个 `4` 只能是 h/i/g 的开头），给**所有以这半截数字
     *   开头的音节**：`4` → ha/hai/han/hang/hao/he/hei/hen/… 这就是"输到一半也能选音节"；
     * - 否则给**最长的那个能当音节的前缀**：`64426` → ni / mi（`64`）；
     * - 一个都匹配不上（例如 `7777`）返回空。
     *
     * 排序（字频）由调用方 [syllableScore] 负责，这里只保证音节齐全（返回的是音节表自带的常用度序）。
     */
    fun syllablesFor(digits: String): List<String> {
        if (digits.isEmpty()) return emptyList()
        val whole = T9Syllables.at(digits)
        if (whole.isNotEmpty()) return whole.take(SYLLABLE_LIMIT)

        val tail = partialTail(digits)
        if (tail.isNotEmpty()) return prefixMatches(tail).take(PREFIX_SYLLABLE_LIMIT)

        for (len in min(digits.length - 1, MAX_SYLLABLE_DIGITS) downTo 1) {
            val hit = T9Syllables.at(digits.substring(0, len))
            if (hit.isNotEmpty()) return hit.take(SYLLABLE_LIMIT)
        }
        return emptyList()
    }

    /**
     * 「尾音节还没拼完」时，正在拼的那半截数字（没有则空串）。`644` → `4`，`64426` → ``（拼完了）。
     *
     * 判定顺序：
     * 1. 整串能**完整**切成音节（`64426` = ni+hao、`6442` = ni+ha）→ 没有半截，返回空串。
     *    —— 这一步很关键：否则 `64426` 会被当成"`6442` 之后还在拼 `6`"，候选里就会混进一堆噪音。
     * 2. 否则从右往左找**最长的"能完整成音节"的前缀** A，剩下的 B 就是正在拼的那一截
     *    （`644` → A=`64`(ni)、B=`4`；`4` → A=``、B=`4`），要求 B 确实能续成音节
     *    （[prefixMatches] 非空），否则返回空串（例如 `7777`，只能走"原样数字"兜底）。
     *
     * 前缀靠 [prefixMatches] 的索引，整体是 O(数字位数 × 常数)，按键实时够用。
     */
    fun partialTail(digits: String): String {
        if (digits.isEmpty()) return ""
        // ① 整串已经能拼完 → 不存在"半截"
        if (segmentations(digits, 1, null).isNotEmpty()) return ""

        // ② 从右往左找最长的可完整切分前缀；B 最多一个音节那么长（6 位数字）
        for (len in digits.length - 1 downTo 0) {
            val rest = digits.substring(len)
            if (rest.length > MAX_SYLLABLE_DIGITS) continue
            if (prefixMatches(rest).isEmpty()) continue
            val head = digits.take(len)
            if (head.isNotEmpty() && segmentations(head, 1, null).isEmpty()) continue
            return rest
        }
        return ""
    }

    /**
     * **词预测**用的尾串：比 [partialTail] 更激进 —— 已经拼完整、但最后一个音节还能接着往下拼时也算。
     *
     * `6442`（= ni + ha）里的 `ha` 只是 `hao/han/hai` 的开头，用户十有八九还想接着按，
     * 于是这里把尾串取成 `42`，[partialWords] 就能用 `ni` + `ha*` 命中「你好」；
     * 而 `64426` 已经拼完（ni+hao），尾串取最后一个音节的数字 `426`，只会命中它自己（去重后无副作用）。
     *
     * 完全拼不出音节时退回 [partialTail]（`644` → `4`；`7777` → 空）。
     */
    fun extendTail(digits: String): String {
        if (digits.isEmpty()) return ""
        val best = segmentations(digits, 1, null).firstOrNull()
        if (best != null && best.isNotEmpty()) {
            return T9Syllables.DIGITS[best.last()].orEmpty()
        }
        return partialTail(digits)
    }

    /**
     * 所有**数字串以 [digits] 开头**的音节（`4` → ha/hai/han/hang/hao/he/gai/gan/…）。
     *
     * 这是"输到一半也要有候选"的基础：`644` 的尾串 `4` 不是完整音节，但它能续成 hao，
     * 于是 `ni` + `ha*` 就能命中词表里的「你好」。
     *
     * 索引在第一次用到时一次性建好（每个音节的每个数字前缀都登记一次，424 × ≤6 ≈ 2500 条），
     * 之后查表是 O(1) —— 不做全表扫描，按键实时性不受音节数量影响。
     */
    fun prefixMatches(digits: String): List<String> {
        if (digits.isEmpty()) return emptyList()
        return prefixIndex[digits].orEmpty()
    }

    /** 音节 → 「以某个数字前缀开头」的反查表，按 [T9Syllables.BY_RANK] 的常用度序登记 */
    private val prefixIndex: Map<String, List<String>> by lazy {
        val map = HashMap<String, MutableList<String>>(4096)
        for (syllable in T9Syllables.BY_RANK) {
            val d = T9Syllables.DIGITS[syllable].orEmpty()
            if (d.isEmpty()) continue
            for (len in 1..d.length) {
                map.getOrPut(d.substring(0, len)) { ArrayList(6) }.add(syllable)
            }
        }
        map
    }

    // ------------------------------------------------------------------
    // ② 数字串 → 音节切分
    // ------------------------------------------------------------------

    /**
     * 把数字串切成音节的**全部可行切法**（最多 [max] 种），按得分从高到低排序。
     *
     * 例如 `64426` → 「ni hao」（首选，因为词表里有「你好」）→「mi han」→ …；
     * `9826` → yuan / xuan / zuan 三种单音节切法排在「yu bo」这类两音节切法前面。
     * 切不出来返回空列表（此时引擎会退化成"按数字键摊开汉字 + 原样数字"）。
     *
     * 实现：从右往左的记忆化搜索，`solve(i)` = 数字串第 i 位之后那一段的若干最优切法。
     * 非末尾音节只取同键上**最常用**的那个（否则同键音节互相组合会指数爆炸），末尾音节取前
     * [MAX_SAME_KEY] 个，这样单个音节的各种读法都能在候选里出现。
     *
     * @param dictionary 给了就用它当"语料"打分（见 [syllableScore] 与 [WORD_BONUS]），
     *   不给就退化成按音节本身的常用度打分 —— 只在没有词库时才会走到。
     */
    fun segmentations(
        digits: String,
        max: Int = MAX_SEGMENTATIONS,
        dictionary: PinyinDictionary? = null,
    ): List<List<String>> {
        if (digits.isEmpty() || max <= 0) return emptyList()
        val n = digits.length
        val memo = arrayOfNulls<List<Pair<Double, List<String>>>>(n + 1)

        fun solve(i: Int): List<Pair<Double, List<String>>> {
            if (i == n) return listOf(0.0 to emptyList())
            memo[i]?.let { return it }

            val acc = ArrayList<Pair<Double, List<String>>>()
            for (len in 1..MAX_SYLLABLE_DIGITS) {
                val end = i + len
                if (end > n) break
                val syllables = T9Syllables.at(digits.substring(i, end))
                if (syllables.isEmpty()) continue
                val rest = solve(end)
                if (rest.isEmpty()) continue
                // 同一个数字键上的多个音节都要试（`64` = ni / mi / ng）：只试最常用的那个，
                // 就会出现"ni'hao"永远轮不到的局面 —— 词表里的「你好」就是靠 head 里的 ni 才被发现的。
                // 有词库时按真实字频排（你 > 米），没有词库时用音节表自带的常用度序。
                val ordered = if (dictionary == null) {
                    syllables
                } else {
                    syllables.sortedByDescending { syllableScore(dictionary, it) }
                }
                val heads = if (end == n) {
                    ordered.take(MAX_SAME_KEY)
                } else {
                    ordered.take(if (dictionary == null) 1 else MAX_SAME_KEY)
                }
                for (head in heads) {
                    val headScore = syllableScore(dictionary, head) - SYLLABLE_PENALTY
                    val headDigits = T9Syllables.DIGITS[head].orEmpty()
                    for ((tailScore, tail) in rest) {
                        var score = headScore + tailScore
                        // 相邻两个音节合起来正好是一个词（`ni`+`hao` → 你好、「yu`+`bo」不是词）
                        // → 强加分。这是"你好"能压过"米汉"的唯一可靠依据：音节级常用度分不出它们。
                        if (dictionary != null && tail.isNotEmpty()) {
                            val pair = headDigits + T9Syllables.DIGITS[tail[0]].orEmpty()
                            if (dictionary.wordsFor(pair).isNotEmpty()) score += WORD_BONUS
                        }
                        val seq = ArrayList<String>(tail.size + 1)
                        seq.add(head)
                        seq.addAll(tail)
                        acc.add(score to seq)
                    }
                }
            }

            val keep = maxOf(max, MEMO_KEEP)
            val best = acc.sortedByDescending { it.first }.take(keep)
            memo[i] = best
            return best
        }

        return solve(0).take(max).map { it.second }
    }

    /**
     * 一个音节的"常用度"得分（越大越常用），归一化到 (0, 1]。
     *
     * 有词库时用**真实字频**：取这个音节最高频的那个字，看它在"同一个数字键的汉字列表"里排第几
     * （第 0 位 = 这个键上最常用的字）→ `1/(1+下标)`。这比音节级排名准得多：
     * `64` 上有 ni 和 mi 两个音节，「你」在键里排得比「米」靠前，所以左栏 ni 会排在 mi 前面。
     *
     * 没有词库时退化用 [T9Syllables.rankOf]（带这个音节的汉字个数），方向也是对的。
     */
    fun syllableScore(dictionary: PinyinDictionary?, syllable: String): Double {
        if (dictionary == null) return 1.0 / (1.0 + T9Syllables.rankOf(syllable) / 40.0)
        val chars = charsOf(dictionary, syllable)
        val top = chars.firstOrNull() ?: return 1.0 / (1.0 + T9Syllables.rankOf(syllable) / 40.0)
        val index = dictionary.charsFor(T9Syllables.DIGITS[syllable].orEmpty()).indexOf(top)
        // 找不到（音节字表和数字键表对不上）时给个中间值，不要把它当成最常用
        return 1.0 / (1.0 + (if (index >= 0) index else SYLLABLE_FALLBACK_INDEX).toDouble())
    }

    // ------------------------------------------------------------------
    // ③ 候选
    // ------------------------------------------------------------------

    /**
     * 生成候选列表。
     *
     * @param digits 用户按下的完整数字串（含已锁定音节对应的数字）
     * @param locked 左栏点选、已经**钉死**的音节（顺序即用户点选顺序，其数字必须构成 [digits] 的前缀）
     * @param limit 最多返回几个（[DEFAULT_LIMIT]）；「原样数字」兜底项也占一个名额
     */
    fun candidates(
        dictionary: PinyinDictionary,
        digits: String,
        locked: List<String> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
    ): List<Candidate> {
        if (limit <= 0) return emptyList()
        if (digits.isEmpty() && locked.isEmpty()) return emptyList()

        val out = ArrayList<Candidate>(limit + 4)
        val remaining = remainingDigits(digits, locked)

        // 剩下的数字为空 = 用户已经把音节都锁定了：给出锁定结果本身，并接着联想
        if (remaining.isEmpty()) {
            val text = lockedPrefixText(dictionary, locked)
            if (text.isEmpty()) return emptyList()
            out.add(Candidate(text, Kind.CHAR))
            for (word in dictionary.predictions(text, limit - out.size)) {
                out.add(Candidate(word, Kind.PREDICT))
            }
            return out
        }

        // 1. 整词：`64426` → 你好；`6442662` → 你好吗（词表里的 2~3 字词）
        for (word in dictionary.wordsFor(digits)) {
            out.add(Candidate(word, Kind.WORD))
            if (out.size >= limit) return out.distinctBy { it.text }.take(limit)
        }

        // 2. 尾音节**还没拼完**时的词：`644`（= ni + ha*）→ 你好、`6442` → 你好。
        //    词优先于字（用户打的十有八九就是那个词），所以放在完整切分的字组合前面，
        //    但排在完整整词之后 —— 「完整音节匹配在前、前缀匹配在后」在"词"这一档内成立。
        val tail = partialTail(remaining)
        val wordTail = extendTail(remaining)
        if (wordTail.isNotEmpty()) {
            for (candidate in partialWords(dictionary, remaining, locked, wordTail, limit - out.size)) {
                out.add(candidate)
                if (out.size >= limit) return out.distinctBy { it.text }.take(limit)
            }
        }

        // 3. 按音节切分组合（含已锁定的前缀音节）
        val pools = ArrayList<List<String>>(locked.size + 4)
        for (syllable in locked) pools.add(charsOf(dictionary, syllable))
        val tails = segmentations(remaining, MAX_SEGMENTATIONS, dictionary)
        if (locked.isEmpty() && tails.isEmpty() && tail.isEmpty()) {
            // 切不出音节（例如 `7777`）：把整个数字键上的汉字摊开，这是旧引擎的兜底行为
            val whole = dictionary.charsFor(digits)
            for (ch in whole) {
                out.add(Candidate(ch.toString(), Kind.CHAR))
                if (out.size >= limit) break
            }
        } else {
            for (segmentation in tails) {
                val comboPools = ArrayList<List<String>>(pools.size + segmentation.size)
                comboPools.addAll(pools)
                for (syllable in segmentation) comboPools.add(charsOf(dictionary, syllable))
                addCombos(comboPools, out, limit)
                if (out.size >= limit) break
            }
        }

        // 4. 尾音节还是半截、而且完整切分一个都没切出来（`644`、`4`）→ 拿这一截能续成的音节猜字，
        //    保证候选栏"只要还有任何可解释的前缀就绝不空着"。
        if (tails.isEmpty() && tail.isNotEmpty() && out.size < limit) {
            partialCombos(dictionary, remaining, locked, tail, out, limit)
        }

        // 5. 兜底：原样数字（用户总能把自己按的东西发出去）
        if (out.size < limit && dictionary.wordsFor(digits).isEmpty() && !out.any { it.kind == Kind.RAW }) {
            val raw = digits
            if (out.none { it.text == raw }) out.add(Candidate(raw, Kind.RAW))
        }

        return out.distinctBy { it.text }.take(limit)
    }

    /**
     * 尾音节还没拼完时的**整词命中**：`644` → 你好、`6442` → 你好、`6442662` 同理。
     *
     * 做法：把 [remaining] 拆成 `A`（能完整切分的前缀）+ `tail`（半截音节），然后
     * `A 的音节 + 尾串能续成的每个音节 b` 拼成完整数字键，去词表查有没有现成的词
     * （`ni` + `hao` → 键 `64426` → 你好）。数字键查表是 O(1)，prefixMatches 也是查表，
     * 所以整个前缀词检索最多几十次哈希查找。
     *
     * 词的字数必须和音节数对上（`你好` 2 字 = 1 个切分音节 + 1 个尾音节），否则说明这个词的
     * 读法和我们猜的切分不一致，宁可不给。
     *
     * **按字频排序**：同一个尾串能续成的音节有几十个，命中词表的往往不止一个
     * （`644` 既能续成 `gu` → 尼姑、也能续成 `hao` → 你好）。排序用各音节的字频分之和，
     * 「你(1.0) 好(1.0)」比「尼(0.5) 姑(0.5)」高，于是「你好」自然排前面。
     */
    private fun partialWords(
        dictionary: PinyinDictionary,
        remaining: String,
        locked: List<String>,
        tail: String,
        limit: Int,
    ): List<Candidate> {
        if (limit <= 0) return emptyList()
        val head = remaining.dropLast(tail.length)
        val heads = if (head.isEmpty()) listOf(emptyList()) else segmentations(head, MAX_SEGMENTATIONS, dictionary)
        if (heads.isEmpty()) return emptyList()

        val lockedDigits = lockedDigits(locked)
        val lockedChars = locked.size
        val scored = ArrayList<Pair<Double, Candidate>>(8)
        val seen = HashSet<String>(8)
        for (segmentation in heads) {
            val base = StringBuilder(lockedDigits)
            var score = 0.0
            for (syllable in segmentation) {
                base.append(T9Syllables.DIGITS[syllable].orEmpty())
                score += syllableScore(dictionary, syllable)
            }
            val expectedChars = lockedChars + segmentation.size + 1
            for (b in prefixMatches(tail)) {
                val full = base.toString() + T9Syllables.DIGITS[b].orEmpty()
                for (word in dictionary.wordsFor(full)) {
                    if (word.length != expectedChars) continue
                    // 光数字键相同还不够：`6448` 既能读 ni+gu（尼姑）也能读 ni+hu，按 hu 去算频率会
                    // 把「尼姑」抬到和「你好」同分。这里要求**词里的每个字都真的是对应音节的字**，
                    // 读法对不上就不给（顺便挡掉所有"键对了、音错了"的词）。
                    if (!readingMatches(dictionary, word, locked, segmentation, b)) continue
                    if (!seen.add(word)) continue
                    scored.add((score + syllableScore(dictionary, b)) to Candidate(word, Kind.PARTIAL))
                }
            }
        }
        return scored.sortedByDescending { it.first }.map { it.second }.take(limit)
    }

    /**
     * 词的字是不是**真的按我们猜的音节读**：`你好` = 你(ni) + 好(hao) ✓；`尼姑` = 尼(ni) + 姑(gu) ✓，
     * 但如果把它当成 b=`hu` 拼出来的（键都是 `6448`）就对不上，判为不匹配。
     *
     * 逐字用**音节级字表**判定，没有字表时退回该音节的数字键字表（与 [charsOf] 同口径）。
     * 全部是字符串 indexOf，没有额外分配。
     */
    private fun readingMatches(
        dictionary: PinyinDictionary,
        word: String,
        locked: List<String>,
        segmentation: List<String>,
        tailSyllable: String,
    ): Boolean {
        var i = 0
        for (syllable in locked) {
            if (i >= word.length || !syllableHasChar(dictionary, syllable, word[i])) return false
            i++
        }
        for (syllable in segmentation) {
            if (i >= word.length || !syllableHasChar(dictionary, syllable, word[i])) return false
            i++
        }
        return i < word.length && syllableHasChar(dictionary, tailSyllable, word[i])
    }

    /** 某音节（的字表）里有没有这个字 */
    private fun syllableHasChar(dictionary: PinyinDictionary, syllable: String, ch: Char): Boolean {
        val exact = dictionary.charsForSyllable(syllable)
        if (exact.isNotEmpty()) return exact.indexOf(ch) >= 0
        val digits = T9Syllables.DIGITS[syllable].orEmpty()
        return digits.isNotEmpty() && dictionary.charsFor(digits).indexOf(ch) >= 0
    }

    /**
     * 尾音节还没拼完、并且**完整切分一个都没切出来**时的兜底猜字（`644` → 你 + 哈/和/…；`4` → 哈/和/个…）。
     *
     * 前 n-1 个池来自 `A` 的切分与已锁定音节、最后一个池来自"尾串能续成的最常用几个音节"的汉字合并，
     * 于是候选栏至少是全的最常用续法。拼出完整词的情况已经在 [partialWords] 里给过了。
     */
    private fun partialCombos(
        dictionary: PinyinDictionary,
        remaining: String,
        locked: List<String>,
        tail: String,
        out: MutableList<Candidate>,
        limit: Int,
    ) {
        val head = remaining.dropLast(tail.length)
        val heads = if (head.isEmpty()) listOf(emptyList()) else segmentations(head, MAX_SEGMENTATIONS, dictionary)
        // 尾串能续成的音节按字频排序，合并它们的汉字（`4` → 哈/和/会/个/好/…）
        val pool = LinkedHashSet<String>(PARTIAL_SYLLABLES * COMBO_CHARS)
        for (b in prefixMatches(tail).sortedByDescending { syllableScore(dictionary, it) }.take(PARTIAL_SYLLABLES)) {
            pool.addAll(charsOf(dictionary, b))
            if (pool.size >= COMBO_CHARS * PARTIAL_SYLLABLES) break
        }
        if (pool.isEmpty()) return

        val basePools = ArrayList<List<String>>(locked.size + 3)
        for (syllable in locked) basePools.add(charsOf(dictionary, syllable))
        for (segmentation in heads) {
            val comboPools = ArrayList<List<String>>(basePools.size + segmentation.size + 1)
            comboPools.addAll(basePools)
            for (syllable in segmentation) comboPools.add(charsOf(dictionary, syllable))
            comboPools.add(pool.toList())
            addCombos(comboPools, out, limit, Kind.PARTIAL)
            if (out.size >= limit) return
        }
    }

    /**
     * 把若干音节的汉字池拼成候选。
     *
     * - 只有一个池（单个音节）：直接摊开前 [COMBO_CHARS] 个字；
     * - 多个池：**前 n-2 个池各取最高频字**，最后两个池各取前 [COMBO_CHARS] 个字做笛卡尔积，
     *   按下标和（= 两个字各自的常用度之和）排序。
     *
     * 下标和越小越靠前，是因为两个池都是按字频降序的：`0+0` 就是"每个音节都取最常用的字"。
     */
    private fun addCombos(
        pools: List<List<String>>,
        out: MutableList<Candidate>,
        limit: Int,
        kind: Kind = Kind.CHAR,
    ) {
        if (pools.isEmpty()) return
        if (pools.size == 1) {
            for (ch in pools[0].take(COMBO_CHARS)) {
                out.add(Candidate(ch, kind))
                if (out.size >= limit) return
            }
            return
        }

        val headCount = pools.size - 2
        val prefix = StringBuilder()
        for (i in 0 until headCount) {
            val top = pools[i].firstOrNull() ?: return
            prefix.append(top)
        }

        val left = pools[pools.size - 2].take(COMBO_CHARS)
        val right = pools[pools.size - 1].take(COMBO_CHARS)
        val combos = ArrayList<Pair<Int, String>>(left.size * right.size)
        for (i in left.indices) {
            for (j in right.indices) {
                combos.add((i + j) to prefix.toString() + left[i] + right[j])
            }
        }
        combos.sortBy { it.first }
        for ((_, text) in combos) {
            out.add(Candidate(text, kind))
            if (out.size >= limit) return
        }
    }

    // ------------------------------------------------------------------
    // ④ 组合串显示 / 辅助
    // ------------------------------------------------------------------

    /**
     * 组合串的显示文案：锁定的音节用拼音字母、剩下的数字按最优切分拼成音节。
     *
     * `64426` 没锁定时 → `ni'hao`（首选切分就是「ni hao」，因为词表里有「你好」）；
     * 锁定 `ni` 后 → `ni'hao` / `ni'han`（剩下 `426` 的最优切分）；
     * 完全切不出来时原样显示数字（如 `7777`）。
     *
     * @param dictionary 有词库时用它选"最像词"的那种切分（同一串数字既可能读 ni'hao 也可能读 mi'han）
     */
    fun compositionLabel(
        digits: String,
        locked: List<String> = emptyList(),
        dictionary: PinyinDictionary? = null,
    ): String {
        if (digits.isEmpty()) return ""
        val remaining = remainingDigits(digits, locked)
        val parts = ArrayList<String>(locked.size + 4)
        parts.addAll(locked)
        if (remaining.isNotEmpty()) {
            val best = segmentations(remaining, max = 1, dictionary = dictionary).firstOrNull()
            if (best != null) {
                parts.addAll(best)
            } else {
                // 尾音节还没拼完（`644` = ni + 半个 hao）：把拼完的部分显示成拼音、剩下那半截照原样
                // 显示数字（`ni'4`）—— 不去猜"你想要 hao"，用户还没按到那一位。
                val tail = partialTail(remaining)
                val head = if (tail.isEmpty()) "" else remaining.dropLast(tail.length)
                val headBest = if (head.isEmpty()) null else segmentations(head, 1, dictionary).firstOrNull()
                if (headBest != null) parts.addAll(headBest) else if (head.isNotEmpty()) parts.add(head)
                parts.add(if (tail.isEmpty()) remaining else tail)
            }
        }
        return parts.joinToString("'")
    }

    /** [locked] 里所有音节占掉的数字（它们一定是 [digits] 的前缀） */
    fun lockedDigits(locked: List<String>): String = buildString {
        for (syllable in locked) append(T9Syllables.DIGITS[syllable].orEmpty())
    }

    /**
     * 还没被锁定音节覆盖的数字（= 用户"正在打"的那一截）。
     *
     * 左栏过滤、候选组合都只看这一截：锁了 `ni` 之后剩下 `426`，左栏就只列 426 上的音节
     * （hao/gan/han…），顶部也只给「你 + 这些字」的组合。
     */
    fun remainingDigits(digits: String, locked: List<String>): String {
        val lockedD = lockedDigits(locked)
        if (lockedD.isEmpty()) return digits
        return if (digits.startsWith(lockedD)) digits.substring(lockedD.length) else digits
    }

    /**
     * 某个音节的高频汉字：优先用音节级汉字表（`xuan` → 宣/悬/旋…，准确），
     * 表缺失时退化成"这个音节所在数字键上的全部汉字"（会把同键其它音节的字也混进来，但总比没有好）。
     */
    fun charsOf(dictionary: PinyinDictionary, syllable: String): List<String> {
        val exact = dictionary.charsForSyllable(syllable)
        val source = if (exact.isNotEmpty()) exact else dictionary.charsFor(T9Syllables.DIGITS[syllable].orEmpty())
        if (source.isEmpty()) return emptyList()
        return source.map { it.toString() }
    }

    /** 锁定音节的默认上屏文本：每个音节取最高频的那个字 */
    fun lockedPrefixText(dictionary: PinyinDictionary, locked: List<String>): String = buildString {
        for (syllable in locked) {
            val top = charsOf(dictionary, syllable).firstOrNull() ?: return@buildString
            append(top)
        }
    }

    /** 上屏之后按上下文给联想词（`你好` → 你好吗 / 你们…） */
    fun predictions(dictionary: PinyinDictionary, text: String, limit: Int): List<Candidate> =
        dictionary.predictions(text, limit).map { Candidate(it, Kind.PREDICT) }
}
