package com.airtouch.app.input.keyboard.t9

/**
 * 九键拼音的**组合状态机**：只管「用户按了哪几个数字、锁定了哪些音节、现在有哪些候选、选中之后要发出
 * 什么文本」，不管界面，也不管发送通道（由 `RedesignController` 接上 Unicode 注入）。
 *
 * 一轮组合的生命周期：
 * ```
 * 按 6 → digits="6"      候选「…」            左栏：6 上没有整音节（m/n/o 不能单独成音节）
 * 按 4 → digits="64"     候选「你/尼/泥…」     左栏：ni（点它就锁定）
 * 按 4 → digits="644"
 * 按 2 → digits="6442"   候选「你哈…」         左栏：ni（锁定后剩下的 42 继续过滤）
 * 按 6 → digits="64426"  候选「你好/你号…」    左栏：ni
 * 点左栏 ni → locked=[ni]，左栏变成 426 上的音节（hao/gan/han…），顶部变成「你+这些字」
 * 点左栏 hao → locked=[ni,hao]，顶部给出「你好」并接着联想
 * 按 ⌫ → 退掉一位数字；退到锁定音节里就把那个锁定一起撤掉
 * 点候选 / 按空格 → commit() 返回文本、清空组合，并给出联想候选
 * ```
 *
 * 组合清空之后，`⌫` 与`空格` 才回到「发按键帧给电脑」的默认含义 —— 这个切换点由界面依据
 * [composing] 判断（`FlatKeyboardScreen` 的九键 Deck）。
 */
class T9Composer {

    private var dictionary: PinyinDictionary? = null
    private var digits: String = ""

    /** 用户从左栏点选、已经钉死的音节（顺序即点选顺序） */
    private var locked: List<String> = emptyList()

    private var candidates: List<T9PinyinEngine.Candidate> = emptyList()

    /** 词库是否已经加载完。还没加载完时组合仍然可以输入，只是没有候选 */
    val isReady: Boolean get() = dictionary != null

    /** 词库加载失败（资源缺失/损坏）：界面要如实告诉用户「中文候选不可用」 */
    val isDictionaryBroken: Boolean get() = dictionary?.isEmpty == true

    /** 是否正在组合拼音（有数字没上屏） */
    val composing: Boolean get() = digits.isNotEmpty()

    /** 是否有候选可显示。上屏之后联想候选还在，所以候选条的显示条件是 `composing || hasCandidates` */
    val hasCandidates: Boolean get() = candidates.isNotEmpty()

    /** 当前组合串（锁定音节用拼音字母、没锁定的部分也尽量显示音节，如 `ni'hao`）；没有组合时为空 */
    val composition: String get() = T9PinyinEngine.compositionLabel(digits, locked, dictionary)

    fun candidates(): List<T9PinyinEngine.Candidate> = candidates

    /** 已锁定的音节（界面可用来高亮左栏） */
    fun lockedSyllables(): List<String> = locked

    /** 还没被锁定覆盖的数字（= 正在打的那一截），左栏过滤用它 */
    fun pendingDigits(): String = T9PinyinEngine.remainingDigits(digits, locked)

    /**
     * 左栏要显示的音节列表，按"这个音节的字有多常用"排序。
     *
     * 排序交给引擎的 [T9PinyinEngine.syllableScore]（用真实字频，而不是音节级排名）：
     * `64` 上有 ni 和 mi，键里「你」比「米」靠前，所以左栏第一项就是 ni。
     * 没在组合（或数字拼不出音节）时返回空 —— 此时左栏显示常用符号（由界面负责，见
     * `FlatKeyboardScreen` 的 `T9LeftRail`）。
     */
    fun syllables(): List<String> {
        if (digits.isEmpty()) return emptyList()
        val list = T9PinyinEngine.syllablesFor(pendingDigits())
        val dict = dictionary ?: return list
        return list.sortedByDescending { T9PinyinEngine.syllableScore(dict, it) }
    }

    /** 词库（后台加载完成后由控制器注入）；重复注入不会打断正在进行的组合 */
    fun attach(dictionary: PinyinDictionary) {
        this.dictionary = dictionary
        refresh()
    }

    /**
     * 按下一个数字键。
     *
     * @return 组合是否发生了变化（界面据此刷新候选条）
     */
    fun onDigit(digit: Int): Boolean {
        if (digit < 0 || digit > 9) return false
        // 超过长度上限就忽略：再长下去既没有候选，也只是在浪费一次解析
        if (digits.length >= T9PinyinEngine.MAX_DIGITS) return false
        digits += digit.toString()
        refresh()
        return true
    }

    /**
     * 锁定一个音节（左栏点选）。
     *
     * 两种接受方式：
     * 1. **完整前缀**：打 `426` (hao) 或 `42` (ha) 时点 `hao`，直接锁上（原来就有的行为）；
     * 2. **补全半截音节**：打 `644` 时最后那个 `4` 还只是 ha/han/hao… 的开头，此时左栏列出的正是
     *    这些音节；点 `hao` 等于帮用户把缺的 `26` 补上（数字串变成 `64426`），然后按 1 再试一次锁定。
     *    —— 没有这一条，左栏在"输到一半"时列出的音节就全是点了没反应的死按钮。
     *
     * @return 是否真的发生了变化（界面据此决定要不要刷新）
     */
    fun onSyllable(syllable: String): Boolean {
        val dict = dictionary ?: return false
        val pending = pendingDigits()
        val syllableDigits = T9Syllables.DIGITS[syllable].orEmpty()
        if (syllableDigits.isEmpty()) return false

        // ① 完整前缀：直接锁定
        if (pending.startsWith(syllableDigits)) {
            if (charsOf(dict, syllable).isEmpty()) return false
            locked = locked + syllable
            refresh()
            return true
        }

        // ② 点的是"还没拼完的那一截"的后续 → 补齐数字
        val tail = T9PinyinEngine.partialTail(pending)
        if (tail.isEmpty() || !syllableDigits.startsWith(tail)) return false
        val missing = syllableDigits.substring(tail.length)
        if (digits.length + missing.length > T9PinyinEngine.MAX_DIGITS) return false
        digits += missing
        // 补完之后这一截通常就完整了（`4` 补成 `426`），此时把它锁上，用户"点一下 = 选好这个音节"
        if (pendingDigits().startsWith(syllableDigits) && charsOf(dict, syllable).isNotEmpty()) {
            locked = locked + syllable
        }
        refresh()
        return true
    }

    /**
     * 退格。
     *
     * @return true = 这一下被组合吃掉了（退掉一位数字）；false = 组合是空的，
     *   调用方应该把它当成真正的退格键发给电脑
     */
    fun onBackspace(): Boolean {
        if (digits.isEmpty()) return false
        digits = digits.dropLast(1)
        // 退掉的数字可能落在某个已锁定音节里（`ni'426` 退成 `ni'42`），此时那个锁定必须一起撤掉，
        // 否则 lockedDigits 不再是 digits 的前缀，剩下的数字就永远过滤不出音节了。
        while (locked.isNotEmpty() &&
            !digits.startsWith(T9PinyinEngine.lockedDigits(locked))
        ) {
            locked = locked.dropLast(1)
        }
        if (locked.isNotEmpty() && !digits.startsWith(T9PinyinEngine.lockedDigits(locked))) {
            locked = emptyList()
        }
        refresh()
        return true
    }

    /**
     * 丢掉"上屏之后留下的联想候选"（用户接下来按的是普通键，联想该退场了）。
     * 不影响正在进行的组合。
     */
    fun dismissPredictions() {
        if (digits.isEmpty() && candidates.isNotEmpty()) candidates = emptyList()
    }

    /** 清空组合（切布局、键盘隐藏、连接断开时调用） */
    fun reset() {
        if (digits.isEmpty() && candidates.isEmpty() && locked.isEmpty()) return
        digits = ""
        locked = emptyList()
        candidates = emptyList()
    }

    /**
     * 上屏第 [index] 个候选。
     *
     * @return 要发给电脑的文本；没有可选内容时返回 null（调用方什么都不做）
     */
    fun commit(index: Int): String? {
        val text = candidates.getOrNull(index)?.text
        if (text.isNullOrEmpty()) return null
        digits = ""
        locked = emptyList()
        // 上屏之后**接着给联想**：以刚上屏内容的结尾为上下文列常用后续词（`你好` → 你好吗…；
        // 没有两字上下文就退回最后一个字，`你` → 你好/你们/你的…）。
        // 候选栏只认 [candidates]，所以联想不需要改任何界面代码就能显示出来。
        candidates = dictionary?.let { T9PinyinEngine.predictions(it, text, PREDICT_LIMIT) }.orEmpty()
        return text
    }

    /** 某个音节的高频汉字（引擎里的口径，避免这里再算一遍） */
    private fun charsOf(dict: PinyinDictionary, syllable: String): List<String> =
        T9PinyinEngine.charsOf(dict, syllable)

    private fun refresh() {
        val dict = dictionary
        candidates = if (dict == null || digits.isEmpty()) {
            emptyList()
        } else {
            T9PinyinEngine.candidates(dict, digits, locked)
        }
    }

    private companion object {
        /** 联想一次最多给几个：比拼音候选少一些，避免上屏后候选栏反而变长 */
        const val PREDICT_LIMIT = 12
    }
}
