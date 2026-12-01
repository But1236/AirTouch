package com.airtouch.app.ui.redesign

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airtouch.app.ui.redesign.theme.AirTouchDimens
import com.airtouch.app.ui.redesign.theme.AirTouchTheme
import com.airtouch.app.ui.redesign.theme.AirTouchTokens
import com.airtouch.app.ui.redesign.theme.RedesignAction
import com.airtouch.app.ui.redesign.theme.RedesignUiState
import com.airtouch.app.ui.redesign.theme.rememberRedesignUiState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/*
 * Compose Route: "keyboard_portrait"
 * 蓝图规范：键盘区域「零拟物阴影」，纯扁平 6dp 圆角键帽；
 * Ctrl/Shift/Alt/Win 支持单击粘滞锁定（高亮强调色）；支持一键切换 5×4 九键与全键盘。
 * 键盘键帽与输入区一律用 FlatComponents 的扁平样式；只有页面级圆钮（返回 / 全屏 / 小触控板开关 /
 * 传文件 / 设置 / 删除）用拟物圆钮，和鼠标页 / 触控板页顶部那几个按钮保持同一套外观。
 */

/**
 * 用户要求：非全屏（竖屏）键盘整体高度压到 0.83 倍。只作用于本页，全屏横屏键盘不受影响。
 * r37：这个数搬到 [AirTouchDimens.portraitKeyboardScale]，因为键盘块的总高 token
 * （[AirTouchDimens.kbDeckHeight]）也要用它换算，两边共用一个来源、不再各写 0.83。
 */
private val KeyboardScale = AirTouchDimens.portraitKeyboardScale

/** 键盘左右到屏幕的空隙。原来是和页面边距一样的 20dp，用户觉得两边留白太大。 */
private val KeyboardSidePad = 8.dp

@Composable
fun FlatKeyboardScreen(
    modifier: Modifier = Modifier,
    state: RedesignUiState = RedesignUiState(),
    onAction: (RedesignAction) -> Unit = redesignLogAction,
) {
    val colors = AirTouchTokens.colors
    var screenshotToast by remember { mutableStateOf(false) }
    // 小触控板（r31 任务 5）：默认显示，和全屏（横屏）键盘页的 touchpadVisible = true 保持一致；
    // 由「传文件」左边的圆钮开关；位置可拖动。
    // 用 rememberSaveable：进设置页再返回时路由会重建组合，普通 remember 会把小触控板的
    // 显示状态与拖动位置丢掉（r33：设置页返回已改成回到来时的页面，这个丢失就变得很显眼了）。
    var miniTouchpadVisible by rememberSaveable { mutableStateOf(true) }
    // 拖动偏移。**NaN = 用户还没拖过**，此时显示在最右（右侧留白 = 键盘 Deck 的水平留白），
    // 真实数值要等 BoxWithConstraints 量出可用宽度才知道，所以用 NaN 当「未初始化」哨兵。
    var touchpadDragX by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    LaunchedEffect(screenshotToast) {
        if (screenshotToast) {
            delay(3600)
            screenshotToast = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // 页面底色与鼠标页 / 触控板页 / 设置页 / 首页保持一致（也都是 bgCanvas，
            // RedesignScreenHost 背后铺的也是 bgCanvas）。这里原来是 bgBase，比别的页面浅一档，
            // 加上下面按钮行又用了 bgCanvas，就成了「半屏界面颜色深浅不一」。
            .background(colors.bgCanvas),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---- 上半部分：纯扁平留白区 ----
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // 系统输入法一弹出，这一块会被压缩：内容改成可滚动，宁可滚动也不把
                    // 下面「小触控板 + 按钮排 + 键盘」挤出屏幕（那三块已经移到这个可压缩区之外）。
                    .verticalScroll(rememberScrollState())
                    .padding(AirTouchDimens.phonePadding),
                verticalArrangement = Arrangement.spacedBy(AirTouchDimens.blockGap),
            ) {
                // 顶部：状态胶囊 + 设置（与鼠标页/触控板页同一行布局）。
                // 必须显式传 state.latencyMs：ConnectionPill 的默认值是 -1，不传会显示「-- ms」。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConnectionPill(connected = state.connected, latencyMs = state.latencyMs)
                    TactileCircleIconButton(
                        onClick = { onAction(RedesignAction.Click("打开设置")) },
                        size = AirTouchDimens.iconButtonSize,
                    ) {
                        GearIcon(modifier = Modifier.size(AirTouchDimens.iconSize), tint = colors.textPrimary)
                    }
                }

                // （原来这里有一行装饰性英文标签 `PURE FLAT MODE`：没有任何功能，用户看不懂，已按
                //   「这啥啊删掉吧」删掉。延迟信息由上面那行胶囊负责，不需要再挂一行字。）
                // 最近发送按键 + 系统输入法输入区：**拼成一个圆角矩形**（外面一圈共用描边，
                // 中间一条 hairline 分隔，两块之间不留缝），下面那块高度约两个字符高。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.kbBg)
                        .border(
                            width = 1.dp,
                            color = colors.kbKeyBorder,
                            shape = RoundedCornerShape(16.dp),
                        ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Text("最近发送按键", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.textMuted)
                        Spacer(Modifier.size(4.dp))
                        Text(
                            keyLogText(state.lastKeyLog),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(colors.kbKeyBorder),
                    )
                    // 同一个圆角矩形里的下半块：点一下就地调起系统输入法（不弹窗、不跳页）
                    SystemImeInputBar(
                        onText = { onAction(RedesignAction.PressKey(it)) },
                        // 系统输入法里按退格：以前这里被 onValueChange 吞掉，电脑上的字删不掉（r31 任务 6）
                        onBackspace = { onAction(RedesignAction.PressKey("Backspace")) },
                    )
                }

            }

            // ---- 小触控板：**固定在按钮行正上方**（4:3，与全屏横屏键盘页同一块）----
            // 放在 weight(1f) 那个可压缩区**之外**：系统输入法把上半区撑高/压缩时，
            // 这块和下面的按钮排都不会被挤走或盖住（用户要求它们始终可见可点）。
            if (miniTouchpadVisible) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        // 左右留白 = 键盘 Deck 的水平留白（KeyboardSidePad），
                        // 所以「停最右」时触控板右边缘与键盘右边缘严格对齐
                        .padding(horizontal = KeyboardSidePad),
                    contentAlignment = Alignment.Center,
                ) {
                    val density = LocalDensity.current
                    val padH = 132.dp
                    val padW = padH * 4f / 3f
                    val areaWpx = with(density) { maxWidth.toPx() }
                    val padWpx = with(density) { padW.toPx() }
                    // 拖动范围：整块触控板不能越过键盘左右留白
                    val maxDragPx = ((areaWpx - padWpx) / 2f).coerceAtLeast(0f)
                    // 用户没拖过 → 停在最右（+maxDragPx）；拖过 → 用用户的位置，
                    // 并且每次布局都夹一遍（换屏/旋转后旧值可能超界）
                    val dragX = (if (touchpadDragX.isNaN()) maxDragPx else touchpadDragX)
                        .coerceIn(-maxDragPx, maxDragPx)
                    Box(
                        modifier = Modifier.offset { IntOffset(dragX.roundToInt(), 0) },
                    ) {
                        MiniTouchpadBubble(
                            modifier = Modifier
                                .width(padW)
                                .height(padH),
                            onAction = onAction,
                            zeroLatency = state.touchZeroLatency,
                            sensitivity = state.sensitivity,
                            onDrag = { dx ->
                                val base = if (touchpadDragX.isNaN()) maxDragPx else touchpadDragX
                                touchpadDragX = (base + dx).coerceIn(-maxDragPx, maxDragPx)
                            },
                        )
                    }
                }
            }

        // ---- 键盘正上方：从左到右依次是 返回 / 传文件 / 小触控板开关 / 全屏 四个拟态圆钮 ----
        // 整排再往下挪约 0.4 个按钮高度：上半留白加大、下半留白归零（整行只高 0.4h−rowGap，
        // 不会盖住下面的键盘 Deck）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.bgCanvas)
                .padding(
                    start = KeyboardSidePad,
                    end = KeyboardSidePad,
                    top = AirTouchDimens.rowGap + AirTouchDimens.iconButtonSize * 0.4f,
                    bottom = 0.dp,
                ),
            horizontalArrangement = Arrangement.spacedBy(AirTouchDimens.rowGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TactileCircleIconButton(
                    onClick = { onAction(RedesignAction.Click("返回主页")) },
                    size = AirTouchDimens.iconButtonSize,
                ) {
                    BackArrowIcon(modifier = Modifier.size(AirTouchDimens.iconSize))
                }
            }
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TactileCircleIconButton(
                    onClick = { onAction(RedesignAction.OpenFilePicker) },
                    size = AirTouchDimens.iconButtonSize,
                ) {
                    FolderIcon(modifier = Modifier.size(AirTouchDimens.iconSize))
                }
            }
            // ---- 小触控板开关（样式/尺寸与本页其它圆钮一致）----
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TactileCircleIconButton(
                    onClick = { miniTouchpadVisible = !miniTouchpadVisible },
                    size = AirTouchDimens.iconButtonSize,
                    accentLit = miniTouchpadVisible,
                ) {
                    HandPointerIcon(modifier = Modifier.size(AirTouchDimens.iconSize))
                }
            }
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TactileCircleIconButton(
                    onClick = { onAction(RedesignAction.Click("展开全屏横屏键盘")) },
                    size = AirTouchDimens.iconButtonSize,
                ) {
                    FullscreenIcon(modifier = Modifier.size(AirTouchDimens.iconSize))
                }
            }
        }

            // ---- 纯扁平键盘 Deck ----
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.kbBg)
                    .padding(
                        start = KeyboardSidePad,
                        end = KeyboardSidePad,
                        top = 8.dp,
                        bottom = AirTouchDimens.blockGap,
                    ),
                verticalArrangement = Arrangement.spacedBy(AirTouchDimens.keyGap),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.kbKeyBorder),
                )
                // 九键一旦有输入缓冲（或上屏后还留着联想），**顶部这一栏**就换成一整条汉字候选栏
                // （高度是工具条的 1.2 倍，见 T9CandidatePanel），工具条整条让位给候选 —— 这就是
                // 「候选移到顶部」这条规范。
                if (state.t9Mode && (state.t9Composition.isNotEmpty() || state.t9Candidates.isNotEmpty())) {
                    T9CandidatePanel(state = state, onAction = onAction)
                } else {
                    KeyboardToolbar(
                        t9Mode = state.t9Mode,
                        shiftLocked = "Shift" in state.stickyModifiers,
                        onToggleT9 = { onAction(RedesignAction.SetT9(!state.t9Mode)) },
                        onAction = onAction,
                        onScreenshot = {
                            onAction(RedesignAction.Screenshot)
                            screenshotToast = true
                        },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.kbKeyBorder),
                )

                if (state.t9Mode) {
                    T9KeyboardDeck(state = state, onAction = onAction)
                } else {
                    QwertyKeyboardDeck(state = state, onAction = onAction)
                }
            }
        }

        // 截屏回传浮层 Toast（不影响键盘布局）
        AnimatedVisibility(
            visible = screenshotToast,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 48.dp, start = 16.dp, end = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.bgBase)
                    .border(1.5.dp, colors.accent, RoundedCornerShape(16.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 48.dp, height = 36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        // 原来是手写的 Color(0xFF1E293B) / Color.White：深浅不随主题走，
                        // 换成和键盘键帽同一套 token（浅色主题浅灰底 + 深色字，深色主题反过来）
                        .background(colors.kbKeyFn),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("PC.PNG", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.textPrimary)
                }
                Spacer(Modifier.size(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("已发送 PrintScreen 按键", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                    Text("当前协议无截屏回传帧，回传预览需扩展协议", fontSize = 10.sp, color = colors.textSecondary)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.accent)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("OK", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.accentText)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 工具条：Shift | 切换9键 | 十字摇杆 | Del | 截图
// ---------------------------------------------------------------------------

@Composable
private fun KeyboardToolbar(
    t9Mode: Boolean,
    shiftLocked: Boolean,
    onToggleT9: () -> Unit,
    onAction: (RedesignAction) -> Unit,
    onScreenshot: () -> Unit,
) {
    // 工具行压到原来的 0.6 倍高；工具键 weight(1f) 等宽。
    // r37 任务 3：九键模式下补的那个 Ctrl 已删（九键最左列虽然被 68dp 音节栏占掉，
    // 但工具栏不需要 Ctrl —— 删掉这一栏按键均匀排布，其余按键一个不动）。
    // 用户要求（r48）：这一格原来是最左边的 Esc，改成 **Shift**（手机上 Esc 基本用不到，
    // 而半屏键盘打大写字母全靠 ⇧）。实现与横屏工具行的 Shift 完全一致：粘滞修饰键 + 高亮＝已锁定。
    val toolH = AirTouchDimens.portraitKeyHeight * 0.6f * KeyboardScale
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(toolH),
        horizontalArrangement = Arrangement.spacedBy(AirTouchDimens.rowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlatKeycap(
            label = "⇧",
            onClick = { onAction(RedesignAction.ToggleSticky("Shift")) },
            modifier = Modifier
                .weight(1f)
                .height(toolH),
            variant = FlatKeyVariant.FUNCTION,
            stickyLocked = shiftLocked,
            fontSize = 10.sp,
        )
        FlatKeycap(
            label = if (t9Mode) "切全键盘" else "切换9键",
            onClick = onToggleT9,
            modifier = Modifier
                .weight(1f)
                .height(toolH),
            variant = FlatKeyVariant.FUNCTION,
            stickyLocked = t9Mode,
            fontSize = 10.sp,
        )
        // 一字形滑动回弹摇杆（中间的小圆球滑块）
        LinearSwipeJoystick(
            onDirection = { onAction(RedesignAction.PressKey(it)) },
            modifier = Modifier
                .weight(1f)
                .height(toolH),
        )
        FlatKeycap(
            label = "Del",
            onClick = { onAction(RedesignAction.PressKey("Delete")) },
            modifier = Modifier
                .weight(1f)
                .height(toolH),
            variant = FlatKeyVariant.FUNCTION,
            fontSize = 10.sp,
            // 退格类按键（r37 任务 4 / 5）：长按连删；上滑清空输入。
            // 上滑走清空哨兵 → 键面不写提示、也不显示角标；震动只在按下那一下。
            swipeUpKeys = listOf(ClearInputSwipeKey),
            onSwipeUpKey = { onAction(swipeUpAction(it)) },
            repeatOnHold = true,
        )
        FlatKeycap(
            label = "截图",
            onClick = onScreenshot,
            modifier = Modifier
                .weight(1f)
                .height(toolH),
            variant = FlatKeyVariant.FUNCTION,
            fontSize = 10.sp,
        )
    }
}

// ---------------------------------------------------------------------------
// QWERTY 全键盘
// ---------------------------------------------------------------------------

private fun key(
    label: String,
    key: String = label,
    weight: Float = 1f,
    variant: FlatKeyVariant = FlatKeyVariant.NORMAL,
    mod: String? = null,
    sub: String? = null,
    fontSize: TextUnit = 12.sp,
    t9: Int? = null,
    /** 退格类按键：长按连删（r37 任务 4） */
    repeat: Boolean = false,
    /** 退格类按键：上滑＝清空输入（r37 任务 5） */
    clearSwipe: Boolean = false,
    /**
     * 上滑输入的内容。半屏全键的 Q–P 显式给 1–0（与横屏第 2 行一致）：
     * 用户批准的规范要求键面右上角标能显示 1–0，而 `defaultSwipeUpKeys` 对字母键推导出的是
     * `Shift+X`（大写），角标会与主标签重复、等于没提示。只在这里显式给，不动默认推导。
     */
    swipe: List<String> = emptyList(),
) = FlatKeySpec(
    label = label,
    key = key,
    weight = weight,
    variant = variant,
    modifierName = mod,
    subLabel = sub,
    fontSize = fontSize,
    t9Digit = t9,
    repeatOnHold = repeat,
    clearOnSwipeUp = clearSwipe,
    swipeUpKeys = swipe,
)

@Composable
private fun QwertyKeyboardDeck(state: RedesignUiState, onAction: (RedesignAction) -> Unit) {
    val locked: (String) -> Boolean = { it in state.stickyModifiers }
    Column(
        // r37 任务 1：键盘块锁死 [AirTouchDimens.kbDeckHeight]（九键 / 全键两种模式共用同一个总高），
        // 5 行改用 weight(1f) 均分（行间距仍是 AirTouchDimens.keyGap）——
        // 全键原来就是较高的那个，所以行高一点没变；切模式时键盘块上边缘不再跳。
        modifier = Modifier.height(AirTouchDimens.kbDeckHeight),
        verticalArrangement = Arrangement.spacedBy(AirTouchDimens.keyGap),
    ) {
        FlatKeyRow(
            specs = listOf(
                key("~"), key("1"), key("2"), key("3"), key("4"), key("5"),
                key("6"), key("7"), key("8"), key("9"), key("0"),
                // 退格：长按连删（按下即删一次、400ms 后每 60ms 一次）、上滑清空输入
                key("⌫", variant = FlatKeyVariant.FUNCTION, repeat = true, clearSwipe = true),
            ),
            modifier = Modifier.weight(1f),
            onAction = onAction,
            stickyLocked = locked,
        )
        FlatKeyRow(
            specs = listOf(
                key("Tab", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                // Q–P 上滑＝1–0（用户批准的规范；与横屏第 2 行完全一致 → 键面角标显示 1–0）
                key("Q", swipe = listOf("1")), key("W", swipe = listOf("2")),
                key("E", swipe = listOf("3")), key("R", swipe = listOf("4")),
                key("T", swipe = listOf("5")), key("Y", swipe = listOf("6")),
                key("U", swipe = listOf("7")), key("I", swipe = listOf("8")),
                key("O", swipe = listOf("9")), key("P", swipe = listOf("0")),
            ),
            modifier = Modifier.weight(1f),
            onAction = onAction,
            stickyLocked = locked,
        )
        FlatKeyRow(
            specs = listOf(
                key("Caps", mod = "Caps", variant = FlatKeyVariant.FUNCTION, fontSize = 9.sp),
                key("A"), key("S"), key("D"), key("F"), key("G"), key("H"),
                key("J"), key("K"), key("L"),
                key("↵", key = "Enter", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
            ),
            modifier = Modifier.weight(1f),
            onAction = onAction,
            stickyLocked = locked,
        )
        FlatKeyRow(
            specs = listOf(
                key("⇧", mod = "Shift", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                key("Z"), key("X"), key("C"), key("V"), key("B"), key("N"), key("M"), key("."),
                key("⇧", mod = "Shift", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
            ),
            modifier = Modifier.weight(1f),
            onAction = onAction,
            stickyLocked = locked,
        )
        FlatKeyRow(
            specs = listOf(
                key("Ctrl", mod = "Ctrl", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                key("Win", mod = "Win", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                key("Alt", mod = "Alt", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                key("Space", weight = 5f, fontSize = 11.sp),
                key("Alt", mod = "Alt", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
                key("Ctrl", mod = "Ctrl", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp),
            ),
            modifier = Modifier.weight(1f),
            onAction = onAction,
            stickyLocked = locked,
        )
    }
}

// ---------------------------------------------------------------------------
// 9 键：左侧音节过滤栏（68dp）+ 4×4 九宫格
//
// 布局改动说明：原来是 5 列，最左列放「，。？Ctrl」。按规范这一列整列改成**拼音音节过滤栏**，
// 于是九宫格收成 4 列（1..9 与右侧功能键原样保留，只是每行左移一格），左列的 12 个常用符号
// 由音节栏在"没按键"时显示（规范里的 12 个符号）。
// r37 任务 3：那个没格子的 Ctrl 原来补在工具条上，现在**整个删掉** —— 工具栏只剩
// Esc / 切换键 / 摇杆 / Del / 截图 5 个键，weight(1f) 均匀排布。
// ---------------------------------------------------------------------------

/**
 * 没按键时左栏显示的常用符号（规范原文 `，。？！、：；""''（）`）。
 * 原文写"12 个"，但按字符数其实是 13 个（引号成对）—— 这里以**明确列出的字符**为准。
 */
private val T9RailSymbols = listOf(
    "，", "。", "？", "！", "、", "：", "；", "“", "”", "‘", "’", "（", "）",
)

/** 「123 / 拼音」切换键：`key` 用一个不可能和 vkFor 撞车的哨兵值，onClick 里拦下来 */
private const val T9NumberKey = "T9数字键"

@Composable
private fun T9KeyboardDeck(state: RedesignUiState, onAction: (RedesignAction) -> Unit) {
    val locked: (String) -> Boolean = { it in state.stickyModifiers }
    // r37 任务 1：九键 deck 也锁 [AirTouchDimens.kbDeckHeight]（与全键同一个总高），于是整块被**拉高**
    // 8.32dp（194.28 → 202.6），不会有内容被裁。
    //  - 九宫格：FixedGrid 自己按 maxHeight 均分 4 行（行间距仍是 keyGap），自动铺满新高度；
    //  - 左栏：LazyColumn 的格子必须显式给高，用**同一个算式**算出来，格子才和九宫格每一行严格对齐。
    val gap = AirTouchDimens.keyGap
    val railCellH = (AirTouchDimens.kbDeckHeight - gap * 3) / 4
    // 组合中：⌫ / 空格 先被九键吃掉（退一位数字 / 上屏第一个候选）
    val composing = state.t9Composition.isNotEmpty()
    val numbers = state.t9NumberMode

    // r38 任务 1：**五列等宽**。九键一共五列 = 左音节栏 1 列 + 九宫格 4 列，4 个列间隙；
    // 列宽按实际可用宽度现算，左栏不再写死 68dp（那会比九宫格的格子宽出一截，五列看着不齐）。
    // 九宫格那 4 列由 FixedGrid 按自己的宽度均分，宽度正好等于 4×colW + 3×gap，于是两边严格等宽；
    // 列间隙统一用 [AirTouchDimens.keyGap]（5dp），不会出现某两列之间更宽的缝。
    // 360dp 屏：KeyboardSidePad 各 8dp → 可用 344dp，(344 − 5×4) / 5 = 64.8dp 一列。
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(AirTouchDimens.kbDeckHeight),
    ) {
        val colW = (maxWidth - gap * 4) / 5
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            // ① 左栏：写拼音时是音节过滤栏，没按键时是常用符号（见 T9LeftRail）
            T9LeftRail(
                state = state,
                onAction = onAction,
                cellHeight = railCellH,
                modifier = Modifier
                    .width(colW)
                    .fillMaxHeight(),
            )
        // ② 主体九宫格：4 列 × 4 行，和规范"主体九宫格与右侧按键保持不变"一致
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            FixedGrid(
                columns = 4,
                rows = 4,
                modifier = Modifier.fillMaxSize(),
                hSpacing = gap,
                vSpacing = gap,
            ) {
                val cells = listOf(
                    // row 0
                    T9Cell(0, 0, key("1", key = "1", sub = if (numbers) null else "@")),
                    T9Cell(1, 0, key("2", sub = if (numbers) null else "ABC", t9 = 2)),
                    T9Cell(2, 0, key("3", sub = if (numbers) null else "DEF", t9 = 3)),
                    // 退格：长按连删；上滑清空输入（组合中只清本地缓冲，否则清电脑输入框）
                    T9Cell(
                        3, 0,
                        key(
                            "⌫",
                            variant = FlatKeyVariant.FUNCTION,
                            fontSize = 14.sp,
                            repeat = true,
                            clearSwipe = true,
                        ),
                    ),
                    // row 1
                    T9Cell(0, 1, key("4", sub = if (numbers) null else "GHI", t9 = 4)),
                    T9Cell(1, 1, key("5", sub = if (numbers) null else "JKL", t9 = 5)),
                    T9Cell(2, 1, key("6", sub = if (numbers) null else "MNO", t9 = 6)),
                    T9Cell(3, 1, key("复制", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp)),
                    // row 2
                    T9Cell(0, 2, key("7", sub = if (numbers) null else "PQRS", t9 = 7)),
                    T9Cell(1, 2, key("8", sub = if (numbers) null else "TUV", t9 = 8)),
                    T9Cell(2, 2, key("9", sub = if (numbers) null else "WXYZ", t9 = 9)),
                    // 用户要求：九键的 Shift 位改成「粘贴」（这个布局本来就不打大写字母，Shift 用处不大）
                    T9Cell(3, 2, key("粘贴", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp)),
                    // row 3
                    T9Cell(0, 3, key(if (numbers) "拼音" else "123", key = T9NumberKey, variant = FlatKeyVariant.FUNCTION)),
                    T9Cell(1, 3, key("空格", key = "Space")),
                    T9Cell(2, 3, key("Alt", mod = "Alt", variant = FlatKeyVariant.FUNCTION, fontSize = 10.sp)),
                    T9Cell(3, 3, key("回车", key = "Enter", variant = FlatKeyVariant.ACCENT)),
                )
                cells.forEach { cell ->
                    val spec = cell.spec
                    // 键帽上滑（r35 任务 3）：九键数字键上滑依次发该键上的字母（b、c、a 循环），
                    // 不经过拼音也能直接打字；退格键则是「清空输入」。实际内容由
                    // effectiveSwipeUpKeys 统一决定（清空哨兵 > 显式 > 自动推导）。
                    val swipe = effectiveSwipeUpKeys(spec)
                    FlatKeycap(
                        label = spec.label,
                        subLabel = spec.subLabel,
                        variant = spec.variant,
                        fontSize = spec.fontSize,
                        stickyLocked = spec.modifierName?.let(locked) ?: false,
                        onClick = {
                            val digit = spec.t9Digit
                            when {
                                spec.modifierName != null ->
                                    onAction(RedesignAction.ToggleSticky(spec.modifierName))
                                // 「123 / 拼音」：切换数字输入模式（原来这里把 "123" 当文本打到电脑上，
                                // 根因是 key 默认取标签、vkFor("123") 返回 null → 掉进 Unicode 注入）
                                spec.key == T9NumberKey ->
                                    onAction(RedesignAction.T9ToggleNumberMode)
                                // 数字模式：9 个键发**真实数字键**（vkFor 里单字符数字 → Vk.digit）
                                digit != null && numbers ->
                                    onAction(RedesignAction.PressKey(digit.toString()))
                                // 拼音模式：交给拼音状态机，绝不直接发按键帧
                                digit != null -> onAction(RedesignAction.T9Digit(digit))
                                // 组合中（或上屏后还留着联想）才被九键吃掉：退一位数字 / 上屏第一个候选
                                spec.key == "⌫" && (composing || state.t9Candidates.isNotEmpty()) ->
                                    onAction(RedesignAction.T9Backspace)
                                spec.key == "Space" && composing -> onAction(RedesignAction.T9Commit(0))
                                // 「复制 / 粘贴」直接落到 PressKey → 控制器发一整套 Ctrl+C / Ctrl+V
                                else -> onAction(RedesignAction.PressKey(spec.key))
                            }
                        },
                        repeatOnHold = spec.repeatOnHold,
                        modifier = Modifier.gridCell(cell.col, cell.row),
                        swipeUpKeys = swipe,
                        onSwipeUpKey = { onAction(swipeUpAction(it)) },
                        // 九键**不显示角标**：数字键本来就有 abc 小字、退格键上滑是清空（键面不写提示），
                        // 这里不推导角标（swipeCornerLabel 对这两种键也一律返回 null，双重保险）。
                    )
                    }
                }
            }
        }
    }
}

/**
 * 九键**左栏**（规范第 2 条）：垂直滚动的音节过滤栏。
 *
 * - 正在打拼音时：列出当前数字串能读成的**全部合法音节**（`9826` → yuan/xuan/zuan，
 *   `426` → han/gan/hao/gao），按常用度排序，点一下就把该音节**锁定**成确定前缀
 *   （`RedesignAction.T9Syllable` → 控制器 `T9Composer.onSyllable` → 顶部候选立刻按它刷新）；
 * - 没有按键时：显示 [T9RailSymbols] 里的常用符号，点一下直接上屏（走 Unicode 文本注入）。
 *
 * 用 LazyColumn 而不是 Column：单个数码键上的音节加前缀音节能到十来个，符号也有 13 个，
 * 固定高度下必须能滚。
 */
@Composable
private fun T9LeftRail(
    state: RedesignUiState,
    onAction: (RedesignAction) -> Unit,
    cellHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val gap = AirTouchDimens.keyGap
    val syllables = state.t9Syllables

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (syllables.isEmpty()) {
            items(T9RailSymbols) { symbol ->
                RailCell(
                    text = symbol,
                    highlight = false,
                    cellHeight = cellHeight,
                    onClick = { onAction(RedesignAction.PressKey(symbol)) },
                )
            }
        } else {
            itemsIndexed(syllables) { index, syllable ->
                RailCell(
                    text = syllable,
                    // 第一项 = 引擎认为最常用的读法，用强调色标出来；已锁定的也保持强调色
                    highlight = index == 0 || syllable in state.t9LockedSyllables,
                    cellHeight = cellHeight,
                    onClick = { onAction(RedesignAction.T9Syllable(syllable)) },
                )
            }
        }
    }
}

/**
 * 音节栏 / 符号栏里的一格。
 *
 * 高度由 [T9KeyboardDeck] 传进来（r37 任务 1）：九键 deck 被拉到与全键相同的总高后，
 * 格子必须用**和九宫格同一个算式**（`(kbDeckHeight − 3×keyGap) / 4`）算高，
 * 才能和九宫格每一行严格对齐；仍然是一屏 4 格、更多的靠滚动。
 */
@Composable
private fun RailCell(text: String, highlight: Boolean, cellHeight: Dp, onClick: () -> Unit) {
    val colors = AirTouchTokens.colors
    // 这是全项目唯一一处 Material `clickable`：它本身不带震动，但手势由它调度，
    // 所以触感也要从这里发（否则这一列点了没反馈）。不要改成 pointerInput + clickable 双份 —— 会叠两下。
    val crisp = rememberCrispHaptics()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(cellHeight)
            .clip(RoundedCornerShape(AirTouchDimens.radiusKey))
            .background(colors.kbKeyFn)
            .clickable {
                crisp.keyTap()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal,
            color = if (highlight) colors.accent else colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 九键**顶部候选栏**（规范第 1 条）：整条取代工具条，高度是工具条的 **1.2 倍**。
 *
 * - 内容是横向滚动的 `LazyRow` 汉字/词组候选，**第一项用强调色**，其余普通文字色；
 * - 候选之间只有空隙，**没有分隔线、没有按钮容器/卡片**；
 * - 最右侧固定一个 `⌄`，点开多行候选面板（面板里点任意候选即上屏并收起）；
 * - 按空格键上屏第一项（在九键 Deck 里处理：`T9Commit(0)`）。
 *
 * 左侧那个小字是**当前组合串**（`ni'hao` / `ni'426`）。规范没要求，但九键看不到自己在打什么是
 * 真的没法用（词库键是数字，用户需要这行字确认），所以用最小字号 + 次要色放在最左边，不参与候选序号。
 */
@Composable
private fun T9CandidatePanel(
    state: RedesignUiState,
    onAction: (RedesignAction) -> Unit,
) {
    val colors = AirTouchTokens.colors
    val gap = AirTouchDimens.keyGap
    val toolH = AirTouchDimens.portraitKeyHeight * 0.6f * KeyboardScale
    val barH = toolH * 1.2f
    val candidates = state.t9Candidates

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(barH)
                // 规范：候选之间只要空隙，不要分隔线、不要按钮容器/卡片 —— 所以这一栏不画底色、
                // 不画描边，候选就是浮在键盘底色上的一行字；只有展开的多行面板才有容器。
                .padding(horizontal = gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.t9Composition.isNotEmpty()) {
                Text(
                    text = state.t9Composition,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = colors.textMuted,
                    maxLines = 1,
                )
                Spacer(Modifier.width(gap))
            }
            LazyRow(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                // 只有空隙，没有分隔线/卡片
                horizontalArrangement = Arrangement.spacedBy(gap * 2),
            ) {
                itemsIndexed(candidates) { index, text ->
                    Text(
                        text = text,
                        fontSize = if (index == 0) 17.sp else 15.sp,
                        fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Normal,
                        color = if (index == 0) colors.accent else colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier
                            .clickable { onAction(RedesignAction.T9Commit(index)) }
                            .padding(vertical = 4.dp),
                    )
                }
            }
            // 最右侧固定的展开箭头
            Text(
                text = if (state.t9Expanded) "⌃" else "⌄",
                fontSize = 16.sp,
                color = colors.textSecondary,
                modifier = Modifier
                    .clickable { onAction(RedesignAction.T9ToggleExpanded) }
                    .padding(start = gap, top = 6.dp, bottom = 6.dp),
            )
        }

        // 展开的多行候选面板：每行 6 个，最多 3 行（再多的靠顶栏横滑找）
        if (state.t9Expanded && candidates.isNotEmpty()) {
            val perRow = 6
            val shown = candidates.take(perRow * 3)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = gap)
                    .clip(RoundedCornerShape(AirTouchDimens.radiusKey))
                    .background(colors.kbKeyFn)
                    .padding(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                shown.chunked(perRow).forEachIndexed { rowIndex, rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        rowItems.forEachIndexed { colIndex, text ->
                            val index = rowIndex * perRow + colIndex
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        onAction(RedesignAction.T9Commit(index))
                                        onAction(RedesignAction.T9ToggleExpanded)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = text,
                                    fontSize = 15.sp,
                                    color = if (index == 0) colors.accent else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        // 该行不满时补空位，保证每格等宽
                        repeat(perRow - rowItems.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private data class T9Cell(val col: Int, val row: Int, val spec: FlatKeySpec)

/**
 * 系统输入法输入区：**紧贴在「实时键值发送监视器」下方、中间不留空隙**（两块拼成一个圆角块）。
 *
 * 点一下就地调起系统输入法（不开弹窗、不跳页面），中文 / 标点 / 长文本由系统输入法组好字之后，
 * 只把**新提交的字符**按协议 §2.7 的 Unicode 文本帧注入电脑。
 * 关键：`composition` 非空表示输入法正在组词（拼音字母还没选字），这时一个字符都不能发，
 * 否则电脑上会把拼音字母一个个打出来。
 *
 * 退格（r31 任务 6）：这里曾经只转发「末尾追加」，注释还写着「删除一律忽略」—— 结果是手机输入法里
 * 按退格只能删掉本地那行字，**电脑上的字永远删不掉**。现在末尾删除会按删掉的字符数补发 Backspace。
 *
 * 高度（本轮）：输入框锁死一行（`singleLine` + `heightIn(min = 32.dp, max = 40.dp)`），
 * 超出部分由 Compose 自己跟着光标横向滚动 —— 以前没有上限，输入法里敲换行或长文本会把框撑高，
 * 把下面的按钮排和小触控板挤走甚至盖住。
 *
 * 删除：这里**没有**单独的删除按钮（用户明确说不用加那个 `⌫` 圆钮），退格完全交给系统输入法自己 ——
 * `onValueChange` 里「末尾删除」会按删掉的字符数补发 Backspace（见上）。
 *
 * 外观（本轮）：与上面「最近发送按键」那块卡片**同一套视觉** —— 同 16dp 圆角、同 `kbBg` 底色、
 * 同 `kbKeyBorder` 描边、同 14dp 内边距；唯一的差别是**高度**：这里锁死单行 32–40dp，永远长不高。
 */
@Composable
private fun SystemImeInputBar(
    onText: (String) -> Unit,
    onBackspace: () -> Unit,
) {
    val colors = AirTouchTokens.colors
    // 框里的内容 = 零宽哨兵 + 用户输入。**光标必须停在哨兵之后**（初始 selection = 1）：
    // 停在 0（哨兵之前）时输入法把字插到哨兵前面，文本变成 "h\u200B"，哨兵不在开头 →
    // 旧代码当成"哨兵被删"补发一次退格，于是**每按一个键电脑上收到的都是退格**（"打不出英文"）。
    var value by remember { mutableStateOf(TextFieldValue(SENTINEL, TextRange(SENTINEL.length))) }
    // 我们**认为**电脑上已经由这个框打出来的文本。所有比较都以它为准，而不是上一帧的框内容 ——
    // 组词区里的拼音从来没发出去过，中文上屏时因此不会凭空给电脑补一堆退格。
    var sent by remember { mutableStateOf("") }
    BasicTextField(
        value = value,
        onValueChange = { v ->
            val rawNew = v.text
            val fresh = rawNew.replace(SENTINEL, "")
            // 哨兵被输入法整段替换掉了：补回来，并且**保留光标与组词区**（一起后移一位）。
            // 旧代码直接 `TextFieldValue(SENTINEL + fresh)`：光标被扔回 0、组词区被清空，
            // 输入法下一次提交就插错位置，然后被误判成退格 —— 英文/带联想的输入法全军覆没。
            value = if (rawNew.startsWith(SENTINEL)) {
                v
            } else {
                TextFieldValue(
                    text = SENTINEL + fresh,
                    selection = v.selection.shiftedBy(SENTINEL.length, SENTINEL.length + fresh.length),
                    composition = v.composition?.shiftedBy(
                        SENTINEL.length,
                        SENTINEL.length + fresh.length,
                    ),
                )
            }
            // 把框里的内容**镜像**到电脑上：算出与 sent 的公共前缀，多出来的尾巴先退格、再打字。
            // 追加、替换（英文候选词纠错、拼音上屏成汉字）、中间插字、整段删除全都自洽；
            // 拼音组词期间电脑上会先出现拼音，上屏时被自动改正 —— 最终状态总是对的。
            val common = commonPrefixLength(sent, fresh)
            val deletes = sent.length - common
            repeat(deletes.coerceAtMost(MaxImeBackspaces)) { onBackspace() }
            if (fresh.length > common) onText(fresh.substring(common))
            // 空框按退格：真实文本没变化（镜像也没东西可删），但用户确实想删电脑上的字 —— 补一次。
            if (deletes == 0 && fresh.isEmpty() && !rawNew.startsWith(SENTINEL)) onBackspace()
            sent = fresh
            // 小框写满了就清一下：它只是本机回显，电脑上的字不动，所以 sent 同步清零。
            // 组词期间不清（会把输入法的组词区打断），等上屏那一下再清。
            if (imeBoxUnits(fresh) >= ImeBoxClearUnits && v.composition == null) {
                value = TextFieldValue(SENTINEL, TextRange(SENTINEL.length))
                sent = ""
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            // 外层的圆角矩形 + 描边由调用处统一画（和「最近发送按键」拼成同一个圆角矩形），
            // 这里只管尺寸：内容 24dp + 上下各 6dp = 总高 36dp（用户要求再矮一档），上下限都锁死 —— 永不伸长。
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .heightIn(min = 24.dp, max = 24.dp),
        singleLine = true,
        textStyle = TextStyle(color = colors.textPrimary, fontSize = 12.sp),
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { inner ->
            Box {
                if (value.text.replace(SENTINEL, "").isEmpty()) {
                    Text(
                        text = "点这里调出系统输入法（中文 / 粘贴文本）→ 直接发送到电脑",
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
}

/** [SystemImeInputBar] 的零宽哨兵：用户看不见，只为了让"空框按退格"也能产生一次文本变化。 */
private const val SENTINEL = "\u200B"

/**
 * 小框里的"占位单位"：ASCII 记 1、汉字/全角记 2（正是半角与全角的宽度比），
 * 攒到 [ImeBoxClearUnits] 就自动清空 —— 半角框装 44 个英文字符、或 22 个汉字。
 */
private fun imeBoxUnits(text: String): Int {
    var units = 0
    for (c in text) units += if (c.code < 0x2E80) 1 else 2
    return units
}

/** 小框攒到这么多"单位"（≙ 22 个汉字 / 44 个英文字符）就清空，见 [imeBoxUnits]。 */
private const val ImeBoxClearUnits = 44

/** 一次编辑最多补多少次退格（防"全选 + 删除"在极端情况下狂发帧）。 */
private const val MaxImeBackspaces = 64

/**
 * 两个字符串的公共前缀长度。
 *
 * 按 UTF-16 码元逐个比：只在**相同码元**上推进，所以不会切在一个代理对中间。
 */
private fun commonPrefixLength(a: String, b: String): Int {
    val limit = minOf(a.length, b.length)
    var i = 0
    while (i < limit && a[i] == b[i]) i++
    return i
}

/** 把 [TextRange] 整体后移 [delta] 并夹进 `[0, max]`：补哨兵后光标与组词区都要跟着挪。 */
private fun TextRange.shiftedBy(delta: Int, max: Int): TextRange =
    TextRange((start + delta).coerceIn(0, max), (end + delta).coerceIn(0, max))

/**
 * 「最近发送按键」那一行的显示文本：把 `RedesignContract` 拼进 [RedesignUiState.lastKeyLog] 的
 * 「已发送: 」前缀截掉（用户要求只显示按键本身）。兼容半角/全角冒号。
 * 想从根上去掉的话，改 `RedesignContract.kt:196` 的 `"已发送: $combo"`。
 */
private fun keyLogText(raw: String): String =
    raw.removePrefix("已发送: ").removePrefix("已发送：")

@Preview(name = "05 · 竖屏键盘 (Light)", showBackground = true, widthDp = 360, heightDp = 760)
@Composable
private fun FlatKeyboardScreenPreview() {
    val (state, onAction) = rememberRedesignUiState()
    AirTouchTheme(darkTheme = state.darkTheme, accent = state.accent) {
        FlatKeyboardScreen(state = state, onAction = onAction)
    }
}
