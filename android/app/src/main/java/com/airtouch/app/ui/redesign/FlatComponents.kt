package com.airtouch.app.ui.redesign

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airtouch.app.ui.redesign.theme.AirTouchDimens
import com.airtouch.app.ui.redesign.theme.AirTouchTokens
import com.airtouch.app.ui.redesign.theme.RedesignAction
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * ============================================================================
 * 纯扁平设计（Flat Design）键盘组件库
 * 适用：竖屏键盘 / 横屏全屏键盘 —— 与 TactileComponents.kt 严格隔离。
 * 规范（蓝图 .flat-key）：
 *  - 零阴影、零渐变、6dp 统一圆角（--radius-key: 6px）；
 *  - 仅 1dp 低对比描边；按下 = kb-key-pressed + scale(0.95)；
 *  - Ctrl / Shift / Alt / Win 单击粘滞锁定，锁定态整块填全局强调色；
 *  - 功能键用 kb-key-fn 底色 + text-secondary。
 * ============================================================================
 */

enum class FlatKeyVariant { NORMAL, FUNCTION, ACCENT }

/**
 * 键帽**上滑**的触发阈值（r42）：固定 18.dp。
 * 原来用 `viewConfiguration.touchSlop`（各机型 8~24dp 不等），同一套手感在不同手机上不一致。
 */
private val FlatKeySwipeUpThreshold = 18.dp

/** 一键位描述；[modifierName] 非空时该键为粘滞修饰键。 */
data class FlatKeySpec(
    val label: String,
    val key: String = label,
    val weight: Float = 1f,
    val variant: FlatKeyVariant = FlatKeyVariant.NORMAL,
    val modifierName: String? = null,
    val subLabel: String? = null,
    val fontSize: TextUnit = 12.sp,
    /**
     * 九键数字键：非空 = 这个键属于九键拼音输入，值就是它对应的数字。
     *
     * 它**不产生任何协议帧** —— 数字只是拼音的输入码（`5` = jkl 三个字母），按键时交给
     * `RedesignAction.T9Digit`。若当成普通键发出去，九键立刻退化成数字小键盘。
     */
    val t9Digit: Int? = null,
    /**
     * 键帽**上滑**依次发送的内容（空 = 该键不支持上滑）。多于一个时循环，见 [FlatKeycap]。
     * 留空则由 [defaultSwipeUpKeys] 自动推导。
     */
    val swipeUpKeys: List<String> = emptyList(),
    /**
     * **退格类按键**专用（r37 任务 4）：按住时按下立刻触发一次、按住满 [KeyRepeatDelayMs] 后
     * 每 [KeyRepeatIntervalMs] 触发一次（松手 / 滑出 / 上滑立即停）。其余键保持原来的「松手才触发」。
     */
    val repeatOnHold: Boolean = false,
    /**
     * **退格类按键**专用（r37 任务 5）：上滑 = 清空输入（[RedesignAction.ClearInput]）。
     * 走的是 [FlatKeycap] 已有的上滑手势，键面**不写任何提示、也不显示角标**。
     */
    val clearOnSwipeUp: Boolean = false,
)

/**
 * 键帽「上滑」内容的默认推导：
 *  - **九键数字键**（[FlatKeySpec.t9Digit] 非空）→ 该键上的字母循环，**从第二个字母开始**
 *    （2=abc → b、c、a、b…）：这样不经过拼音也能直接敲字母（用户要求）；
 *  - **QWERTY 字母键**（单个 A–Z / a–z）→ 大写，形式 `Shift+X`（控制器展开成按住 Shift 再按 X）；
 *  - **QWERTY 数字键** → 上档符号，形式 `Shift+1` → `!`（键盘布局按美式算）；
 *  - 其它键（空格 / 退格 / 功能键 / 标点）→ 空，上滑无效果。
 */
internal fun defaultSwipeUpKeys(spec: FlatKeySpec): List<String> {
    spec.t9Digit?.let { d ->
        val letters = T9_SWIPE_LETTERS[d].orEmpty()
        if (letters.isNotEmpty()) {
            // drop(1) + first()：第一次上滑发 b，再滑发 c，之后回到 a 循环。
            // 用大写字母**但不加 Shift** —— `vkFor("B")` 就是 VK_B，不带修饰键按下去得到的是小写 b，
            // 和 QWERTY 键帽按 "Q" 得到 q 是同一个道理。
            return (letters.drop(1) + letters.first()).map { it.uppercaseChar().toString() }
        }
    }
    if (spec.modifierName != null) return emptyList()
    val k = spec.key
    if (k.length != 1) return emptyList()
    val c = k[0]
    return when {
        c in 'A'..'Z' -> listOf("Shift+$c")
        c in 'a'..'z' -> listOf("Shift+${c.uppercaseChar()}")
        c in '1'..'9' -> listOf("Shift+$c")
        c == '0' -> listOf("Shift+0")
        else -> emptyList()
    }
}

/** 九键每个数字键上的字母（小写）。 */
private val T9_SWIPE_LETTERS: Map<Int, String> = mapOf(
    2 to "abc", 3 to "def", 4 to "ghi", 5 to "jkl",
    6 to "mno", 7 to "pqrs", 8 to "tuv", 9 to "wxyz",
)

// ---------------------------------------------------------------------------
// r37 任务 2 / 4 / 5：角标推导、长按连删、退格上滑清空 —— 三个共用的小工具
// ---------------------------------------------------------------------------

/**
 * 上滑「清空输入」哨兵（r37 任务 5）。
 *
 * 键帽的上滑内容是它时，上滑**不发送任何按键**，而是发 [RedesignAction.ClearInput]：
 * 控制器据此决定「只清本地拼音缓冲（一个按键都不往电脑发）」还是「清电脑焦点输入框
 * （`Ctrl+A` → `Delete`）」。放在 [FlatKeySpec.swipeUpKeys] 里，是为了复用 [FlatKeycap] 已经有的
 * 那套上滑手势（纵向越过 touchSlop 触发），不用再写第二套手势；它同时是「退格键上滑不显示角标」
 * 的判据（见 [swipeCornerLabel]）。
 */
internal const val ClearInputSwipeKey = "__airtouch_clear_input__"

/** 「退格类按键」长按连删：按下立刻删一次，按住满这个时间后开始重复（r37 任务 4）。 */
private const val KeyRepeatDelayMs = 400L

/** 「退格类按键」长按连删的重复间隔。 */
private const val KeyRepeatIntervalMs = 60L

/**
 * 键位 spec → **实际生效**的上滑内容：
 *  ① 退格类按键的「清空输入」（[FlatKeySpec.clearOnSwipeUp]）优先；
 *  ② 显式写的 [FlatKeySpec.swipeUpKeys]；
 *  ③ [autoSwipeUp] 为真时由 [defaultSwipeUpKeys] 自动推导。
 */
internal fun effectiveSwipeUpKeys(spec: FlatKeySpec, autoSwipeUp: Boolean = true): List<String> = when {
    spec.clearOnSwipeUp -> listOf(ClearInputSwipeKey)
    spec.swipeUpKeys.isNotEmpty() -> spec.swipeUpKeys
    autoSwipeUp -> defaultSwipeUpKeys(spec)
    else -> emptyList()
}

/** 上滑项 → 动作：清空哨兵走 [RedesignAction.ClearInput]，其余一律当普通按键发。 */
internal fun swipeUpAction(swipeKey: String): RedesignAction =
    if (swipeKey == ClearInputSwipeKey) RedesignAction.ClearInput else RedesignAction.PressKey(swipeKey)

/** 美式键盘上 `Shift+<基础键>` 真正敲出来的字符（角标要显示的是**能打出来的那个字**）。 */
private val ShiftedSymbols: Map<String, String> = mapOf(
    "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
    "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")",
    "-" to "_", "=" to "+", "[" to "{", "]" to "}", "\\" to "|",
    ";" to ":", "'" to "\"", "," to "<", "." to ">", "/" to "?", "`" to "~",
)

/**
 * 上滑项 → 键面角标文字（r37 任务 2）。
 *  - `Shift+X` 显示它**真正敲出来的字符**（`Shift+1` → `!`、`Shift+Q` → `Q`），而不是开头那个 `S`；
 *  - 直接给出的上滑项（`F11` / `PrtSc` / `[` / `` ` `` …）原样显示。
 */
private fun swipeCornerText(swipeKey: String): String {
    // 控制器把 `Shift+X` 展开成「按住 Shift 再按 X」，所以上滑一个字母键真正打出来的是大写字母，
    // 上滑一个数字键真正打出来的是它的上档符号 —— 角标必须显示这个结果。
    val base = swipeKey.removePrefix("Shift+")
    if (base.length == swipeKey.length) return swipeKey
    return ShiftedSymbols[base] ?: base.uppercase()
}

/**
 * 自动推导「上滑会输入什么」的键面右上角标（r37 任务 2）。**不逐键手写**：
 * 键位 spec 只要有生效的上滑内容，角标就自动出来。返回 null = 这个键不显示角标。
 *
 * 不显示的情况：
 *  - 没有上滑内容（A–J / Z–N / 空格 / Tab / Enter / 退格 / 绝大多数功能键…）；
 *  - 粘滞修饰键（Ctrl / Shift / Alt / Win / Caps，上滑没有意义）；
 *  - **九键数字键**（[FlatKeySpec.t9Digit] 非空）与已经带 abc 小字的键（`subLabel` 非空）——
 *    键面本来就有一行小字，再叠角标就糊了；
 *  - 清空哨兵（退格键上滑＝清空输入，键面**不写任何提示**）；
 *  - 归一之后与键面主标签一模一样（字母键上滑只是它自己的大写，角标没有信息量）。
 */
internal fun swipeCornerLabel(spec: FlatKeySpec, effectiveSwipe: List<String>): String? {
    if (spec.modifierName != null) return null
    if (spec.t9Digit != null || spec.subLabel != null) return null
    val first = effectiveSwipe.firstOrNull() ?: return null
    if (first == ClearInputSwipeKey) return null
    val text = swipeCornerText(first)
    if (text.isEmpty()) return null
    return text.takeIf { !it.equals(spec.label, ignoreCase = true) }
}

/** 手指是否还在键面矩形内（点按的「滑出松手＝取消」与连删的「滑出立即停」共用同一判定）。 */
private fun insideKey(position: Offset, size: IntSize): Boolean =
    position.x in 0f..size.width.toFloat() && position.y in 0f..size.height.toFloat()

/** 单个扁平键帽：零阴影、6dp 圆角；支持粘滞锁定高亮。 */
@Composable
fun FlatKeycap(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: FlatKeyVariant = FlatKeyVariant.NORMAL,
    stickyLocked: Boolean = false,
    subLabel: String? = null,
    fontSize: TextUnit = 12.sp,
    corner: Dp = AirTouchDimens.radiusKey,
    icon: (@Composable () -> Unit)? = null,
    /**
     * **上滑（按住键往上方滑出阈值）**依次发送的内容，多于一个时循环。空 = 该键不支持上滑。
     * 手势在 [FlatKeycap] 内部处理：上滑一旦触发，这一次手势就**不再**发点按。
     */
    swipeUpKeys: List<String> = emptyList(),
    /** 上滑触发时回调（参数是 [swipeUpKeys] 里轮到的那一项）。 */
    onSwipeUpKey: (String) -> Unit = {},
    /**
     * 键面**右上角**的小角标：显示「上滑会输入什么」（r37 任务 2）。
     * 由 [FlatKeyRow] / 各键盘页用 [swipeCornerLabel] 自动推导后传进来；null = 不画角标。
     * 只画一层字，**不改变键的尺寸、圆角、按下态**。
     */
    cornerLabel: String? = null,
    /**
     * **长按连删**（r37 任务 4，只有退格类按键打开）：按下立刻触发一次 [onClick]，
     * 按住满 [KeyRepeatDelayMs] 后每 [KeyRepeatIntervalMs] 触发一次，松手 / 滑出 / 上滑立即停；
     * 震动只在按下那一下响（连删期间一次都不再震）。其余键的「松手才触发」语义完全不变。
     */
    repeatOnHold: Boolean = false,
    /**
     * 按下时的语义触感：普通键 [HapticCue.KEY_TAP]，粘滞修饰键由 [FlatKeyRow] 传
     * MODIFIER_LOCK / MODIFIER_UNLOCK（开 / 关是两种手感）。
     */
    pressCue: HapticCue = HapticCue.KEY_TAP,
) {
    val colors = AirTouchTokens.colors
    // 键帽按下/上滑的触感（见 CrispHaptics.kt）
    val crisp = rememberCrispHaptics()
    var pressed by remember { mutableStateOf(false) }
    // 上滑循环游标：九键一个键上有多个字母，连续上滑要依次发 b、c、a…（跨手势保留）
    var swipeCycle by remember { mutableIntStateOf(0) }
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, label = "flatKeyScale")
    // 手势处理器**不再**跟着回调重建（r37 任务 4）：长按连删期间只要发一次按键，界面状态就变、
    // `onClick` 就是新实例，原来 `pointerInput(onClick, …)` 会把正在进行的这次按住**整个取消**
    // （连删任务被落单、键面卡在按下态）。现在 pointerInput 只认 [repeatOnHold]，
    // 回调一律走 rememberUpdatedState 取最新的一份。
    val currentOnClick by rememberUpdatedState(onClick)
    val currentSwipeUpKeys by rememberUpdatedState(swipeUpKeys)
    val currentOnSwipeUpKey by rememberUpdatedState(onSwipeUpKey)
    // 按下那一下的触感也要取最新值：粘滞键的 cue 由 stickyLocked 推导（锁定 / 解锁是两种手感），
    // 而 `pointerInput(repeatOnHold)` 的 key 不变、协程不会重启，直接读 pressCue 会一直是第一次那份。
    val currentPressCue by rememberUpdatedState(pressCue)
    val scope = rememberCoroutineScope()

    val accentKey = stickyLocked || variant == FlatKeyVariant.ACCENT
    val baseBg = when {
        accentKey -> colors.accent
        variant == FlatKeyVariant.FUNCTION -> colors.kbKeyFn
        else -> colors.kbKeyBg
    }
    val targetBg = if (pressed && !accentKey) colors.kbKeyPressed else baseBg
    val bg by animateColorAsState(targetBg, label = "flatKeyBg")

    val contentColor = when {
        accentKey -> colors.accentText
        variant == FlatKeyVariant.FUNCTION -> colors.textSecondary
        else -> colors.textPrimary
    }
    val borderColor = if (accentKey) Color.Transparent else colors.kbKeyBorder
    val shape = RoundedCornerShape(corner)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .pointerInput(repeatOnHold) {
                // 上滑阈值：固定 18.dp（原来用 viewConfiguration.touchSlop，各机型不一致）
                val swipeThreshold = FlatKeySwipeUpThreshold.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var repeatJob: Job? = null
                    try {
                        pressed = true
                        // 触感**只响按下这一下**：长按连删期间一次都不再震（r37 任务 4）
                        crisp.play(currentPressCue)
                        if (repeatOnHold) {
                            // 退格类按键：按下**立刻**删一次，再按住满 400ms 开始每 60ms 删一次
                            currentOnClick()
                            repeatJob = scope.launch {
                                delay(KeyRepeatDelayMs)
                                while (true) {
                                    currentOnClick()
                                    delay(KeyRepeatIntervalMs)
                                }
                            }
                        }
                        var riseY = 0f          // 累加的纵向位移（向上为负）
                        var swiped = false
                        var liftedInside = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            riseY += change.positionChange().y
                            val swipeKeys = currentSwipeUpKeys
                            if (!swiped && swipeKeys.isNotEmpty() && riseY <= -swipeThreshold) {
                                // 上滑上档：取循环里的下一项，然后这次手势就交给它，不再算点按
                                swiped = true
                                // 退格键上滑＝清空输入：正在连删的话立即停，别一边清一边删
                                repeatJob?.cancel()
                                currentOnSwipeUpKey(swipeKeys[swipeCycle % swipeKeys.size])
                                swipeCycle++
                                crisp.keySwipeUp()
                            }
                            // 手指滑出键面：连删立即停（「滑出松手＝取消」的判定在下面按原样做）
                            if (repeatJob?.isActive == true && !insideKey(change.position, size)) {
                                repeatJob.cancel()
                            }
                            if (swiped) change.consume()
                            if (!change.pressed) {
                                liftedInside = insideKey(change.position, size)
                                break
                            }
                        }
                        pressed = false
                        // 只有「没触发上滑」且「在键帽内抬手」才算点按（滑出去松手 = 取消，和原来一致）；
                        // 长按连删的键按下时已经发过一次，这里不再补，否则会多删一个。
                        if (!swiped && liftedInside && !repeatOnHold) currentOnClick()
                    } finally {
                        // 松手 / 上滑 / 滑出取消 / 手势被系统取消：连删立即停，键面一定要回弹
                        repeatJob?.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // 主内容保持原来的 2dp / 1dp 内容内边距与居中；内边距挪到这一层，是为了让角标
        // 能贴到键面**真正的**右上角（外层不再有 padding 影响角标位置）。
        Box(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (subLabel != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = contentColor,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = subLabel,
                        fontSize = 9.sp,
                        color = contentColor.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (icon != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    icon()
                    if (label.isNotEmpty()) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = contentColor,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                Text(
                    text = label,
                    fontSize = fontSize,
                    fontWeight = if (accentKey) FontWeight.Bold
                    else if (variant == FlatKeyVariant.FUNCTION) FontWeight.SemiBold
                    else FontWeight.Medium,
                    color = contentColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
        // 角标（r37 任务 2）：键面右上角、7.5sp Monospace textMuted、距上/右各 3dp、单行。
        // 只叠一层小字，**不改键的尺寸、圆角、描边与按下态**。
        if (cornerLabel != null) {
            Text(
                text = cornerLabel,
                fontSize = 7.5.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.textMuted,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 3.dp),
            )
        }
    }
}

/** 一行键位；[keyHeight] 为空时撑满父容器高度（横屏全键盘用）。 */
@Composable
fun FlatKeyRow(
    specs: List<FlatKeySpec>,
    onAction: (RedesignAction) -> Unit,
    modifier: Modifier = Modifier,
    keyHeight: Dp? = null,
    spacing: Dp = AirTouchDimens.keyGap,
    stickyLocked: (String) -> Boolean = { false },
    /**
     * false = **不**给「没显式指定 [FlatKeySpec.swipeUpKeys]」的键自动推导上滑内容
     * （默认 true 时由 [defaultSwipeUpKeys] 推导：字母键 → 大写、数字键 → 上档符号）。
     * 横屏全键盘的 A–J / Z–N 要求「纯字母、无角标、防误触」，就是靠这个关掉自动推导；
     * 显式写了的 swipeUpKeys 不受影响，仍然生效。
     *
     * 注意：**右上角标**（r37 任务 2）跟的是「这一行实际生效的上滑内容」，不是这个开关 ——
     * 横屏的功能行虽然 `autoSwipeUp = false`，但每个键都显式写了上滑内容（`F11`/`PrtSc`…），
     * 这些键照样要显示角标。
     */
    autoSwipeUp: Boolean = true,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        specs.forEach { spec ->
            val keyModifier = Modifier
                .weight(spec.weight)
                .then(if (keyHeight != null) Modifier.height(keyHeight) else Modifier.fillMaxHeight())
            // 实际生效的上滑内容（清空哨兵 > 显式指定 > 自动推导）。角标与上滑动作都由它推出来，
            // 所以「上滑会输入什么」和「角标显示什么」永远一致，不需要逐键手写（r37 任务 2 / 5）。
            val swipe = effectiveSwipeUpKeys(spec, autoSwipeUp)
            // 粘滞修饰键的按下触感要区分「这次是锁定还是解锁」：锁定 = 明显咔哒，解锁 = 更轻的一下
            val pressCue = spec.modifierName?.let { name ->
                if (stickyLocked(name)) HapticCue.MODIFIER_UNLOCK else HapticCue.MODIFIER_LOCK
            } ?: HapticCue.KEY_TAP
            FlatKeycap(
                label = spec.label,
                subLabel = spec.subLabel,
                variant = spec.variant,
                fontSize = spec.fontSize,
                stickyLocked = spec.modifierName?.let(stickyLocked) ?: false,
                cornerLabel = swipeCornerLabel(spec, swipe),
                repeatOnHold = spec.repeatOnHold,
                pressCue = pressCue,
                onClick = {
                    if (spec.modifierName != null) {
                        onAction(RedesignAction.ToggleSticky(spec.modifierName))
                    } else {
                        onAction(RedesignAction.PressKey(spec.key))
                    }
                },
                swipeUpKeys = swipe,
                onSwipeUpKey = { onAction(swipeUpAction(it)) },
                modifier = keyModifier,
            )
        }
    }
}

// 「鼠标 / 触控板 / 键盘」一体式滑块已统一为 TactileSegmentedControl，
// 并由 RedesignScreenHost 在三个模式页之间共享同一个实例（切页时滑块有弹簧滑动动画）。
// 扁平版分段控件已删除，避免出现「键盘页滑块和别人不一样」的情况。

/**
 * 第 5 项：夸克浏览器式「一字形滑动回弹摇杆」，取代原来的十字方向键。
 * - 横向胶囊滑轨 + 中心可拖动滑块（纯扁平，键盘页风格隔离）；
 * - **只识别水平方向**：按住左右拖过阈值触发 ← / →（支持连续步进）。纵向位移一律丢弃、
 *   小球也不跟着上下跑，松手回中 —— 以前上下拨动会发 ↑ / ↓，用户明确不要；
 * - 每次跨越一个步进用 [HapticCue.SLIDER_TICK]（轻刻度）震动，松手回中用
 *   [HapticCue.SLIDER_SPRING_BACK]（QUICK_FALL + THUD 组合波形）——见 [CrispHaptics]；
 * - 松手用 Animatable + spring 物理动画自动回弹归位。
 */
@Composable
fun LinearSwipeJoystick(
    onDirection: (String) -> Unit,
    modifier: Modifier = Modifier
        .width(88.dp)
        .height(AirTouchDimens.portraitKeyHeight),
) {
    val colors = AirTouchTokens.colors
    val crisp = rememberCrispHaptics()
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    var stepX by remember { mutableFloatStateOf(0f) }

    fun tick(dir: String) {
        onDirection(dir)
        // 单轴滑块跨越刻度：轻刻度触感，不用 click 那么重
        crisp.sliderTick()
    }

    fun springBack() {
        scope.launch {
            offsetX.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }
        // 松手回弹归零：组合波形（QUICK_FALL + THUD），和"咔"一下归位的手感对得上
        crisp.sliderSpringBack()
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(colors.kbKeyFn)
            .border(1.dp, colors.kbKeyBorder, RoundedCornerShape(50))
            .pointerInput(Unit) {
                val threshold: Float = 26.dp.toPx()
                val maxOffset: Float = 26.dp.toPx()
                detectDragGestures(
                    onDragStart = { stepX = 0f },
                    onDragEnd = { springBack() },
                    onDragCancel = { springBack() },
                    onDrag = { change, drag ->
                        change.consume()
                        stepX += drag.x
                        // 纵向分量（drag.y）直接忽略：这个摇杆只发左右
                        scope.launch {
                            offsetX.snapTo(
                                (offsetX.value + drag.x * 0.55f).coerceIn(-maxOffset, maxOffset)
                            )
                        }
                        while (stepX >= threshold) { stepX -= threshold; tick("→") }
                        while (stepX <= -threshold) { stepX += threshold; tick("←") }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("◀", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = colors.textMuted)
            Text("▶", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = colors.textMuted)
        }
        // 小圆球滑块：零文字、正圆、只占轨道高度的一小部分
        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .size(16.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.accent)
                .border(1.dp, colors.accentText.copy(alpha = 0.55f), RoundedCornerShape(50)),
        )
    }
}

// ---------------------------------------------------------------------------
// 定长网格（用于 5×4 九键、横屏数字小键盘的 rowspan / colspan）
// ---------------------------------------------------------------------------

private data class GridCell(val col: Int, val row: Int, val colSpan: Int, val rowSpan: Int)

private class GridCellModifier(
    private val col: Int,
    private val row: Int,
    private val colSpan: Int,
    private val rowSpan: Int,
) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = GridCell(col, row, colSpan, rowSpan)
}

fun Modifier.gridCell(col: Int, row: Int, colSpan: Int = 1, rowSpan: Int = 1): Modifier =
    this.then(GridCellModifier(col, row, colSpan, rowSpan))

/**
 * 固定行列网格，子项通过 [gridCell] 声明位置与跨度。
 * 用于精确复刻蓝图 `grid-cols-5` 九键与 `row-span-2` 数字键盘。
 */
@Composable
fun FixedGrid(
    columns: Int,
    rows: Int,
    modifier: Modifier = Modifier,
    hSpacing: Dp = 4.dp,
    vSpacing: Dp = 4.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val hs = hSpacing.toPx()
        val vs = vSpacing.toPx()
        val cellW = ((constraints.maxWidth - hs * (columns - 1)) / columns).coerceAtLeast(0f)
        val cellH = ((constraints.maxHeight - vs * (rows - 1)) / rows).coerceAtLeast(0f)

        val items = measurables.map { measurable ->
            val cell = measurable.parentData as? GridCell ?: GridCell(0, 0, 1, 1)
            val w = (cellW * cell.colSpan + hs * (cell.colSpan - 1)).roundToInt().coerceAtLeast(1)
            val h = (cellH * cell.rowSpan + vs * (cell.rowSpan - 1)).roundToInt().coerceAtLeast(1)
            measurable.measure(Constraints.fixed(w, h)) to cell
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            items.forEach { (placeable, cell) ->
                placeable.placeRelative(
                    x = (cellW * cell.col + hs * cell.col).roundToInt(),
                    y = (cellH * cell.row + vs * cell.row).roundToInt(),
                )
            }
        }
    }
}
