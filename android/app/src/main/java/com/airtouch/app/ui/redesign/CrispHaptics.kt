package com.airtouch.app.ui.redesign

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.airtouch.app.ui.redesign.integration.RedesignPrefs

/*
 * ============================================================================
 * CrispHaptics —— 全 App 唯一的触感入口（r42 起取代旧的 Haptics.kt）
 * ============================================================================
 *
 * 为什么全部重做：
 *  - 旧实现只会 `VibrationEffect.createOneShot(毫秒, 振幅)`。固定毫秒数在 X 轴线性马达上是**最差**的
 *    驱动方式：马达需要先起振，短脉冲（15/25/40/60ms）在用户机器上实测"计数在涨、跳过没涨、完全没感觉"，
 *    最后只能靠 80ms 的长振（几乎就是旧 test()）来兜。长振又"闷"，永远做不出机械微动开关那种清脆感。
 *  - Android 11（API 30）起，系统按**马达自身的谐振特性**驱动一组触觉原语
 *    （`VibrationEffect.Composition` + `PRIMITIVE_CLICK / TICK / THUD / LOW_TICK / QUICK_RISE / QUICK_FALL`）：
 *    原语自带合适波形与时长，不需要、也不应该由 App 指定毫秒 —— 这才是清脆质感的来源。
 *  - 低版本（或马达不支持原语）**平滑降级**到 `View.performHapticFeedback(HapticFeedbackConstants.*)`：
 *    系统自带的语义触感（KEYBOARD_TAP / CLOCK_TICK / CONTEXT_CLICK / CONFIRM / REJECT）。
 *
 * 设计约束：
 *  - 调用点只声明**语义**（[HapticCue]），永远不写毫秒、不挑原语、不判断系统版本；
 *  - 全部触感都从 `pointerInput` 手势里直接调度（项目里没有用 Material 的 clickable/Button/Switch，
 *    也没有 Compose 的 `LocalHapticFeedback`），所以不存在"自定义震动 + Material 默认震动"叠两下；
 *  - 开关值每次调用现读 `RedesignPrefs.haptic`（被 pointerInput 长期捕获的实例不会停在旧值）。
 */

private const val CRISP_TAG = "CrispHaptics"

/** 设置页页脚显示的构建标记（本机无 adb，靠它确认手机上装的是这一版）。触感本身停在 r42 那套。 */
const val HAPTIC_BUILD_TAG = "r48-haptics-r42"

/**
 * 滚动刻度的时间闸门：双指快速甩动时"每个滚轮增量一次"会变成连发，用时间下限兜住。
 */
private const val ScrollTickMinGapMs = 30L

/**
 * 语义触感。组件只声明"这是什么动作"，通道由 [CrispHaptics] 决定。
 *
 * 强度（0.35f ~ 0.9f）按"物理动作的力度"排序：轻刻度 0.35 → 明显咔哒 0.85 → 闷响 0.9。
 */
enum class HapticCue {
    /** 普通按键：键帽、圆钮、一般 UI 按钮 */
    KEY_TAP,

    /** 键帽上滑越过阈值（18.dp） */
    KEY_SWIPE_UP,

    /** 空格滑行移光标：每移一格一次 */
    CURSOR_SCRUB,

    /** 粘滞修饰键锁定 / 解锁（也用于新拟物开关的开 / 关） */
    MODIFIER_LOCK,
    MODIFIER_UNLOCK,

    /** 实体鼠标键：按下 / 抬起（非对称，模拟微动开关） */
    MOUSE_DOWN,
    MOUSE_UP,

    /** 虚拟单击（触控板点按）：一次完整的按下 + 抬起，合成一条波形 */
    MOUSE_CLICK,

    /** 进入拖拽锁定（按住不动进拖拽 / 双击拖拽）—— 最重的一下闷响 */
    DRAG_LOCK,

    /** 滚轮刻度：**每 1 个单位滚轮增量**一次（严禁每帧触发） */
    SCROLL_TICK,

    /** 单轴滑块跨越刻度 */
    SLIDER_TICK,

    /** 滑块松手回弹归零 */
    SLIDER_SPRING_BACK,

    /** 复位：陀螺仪姿态归零 / 一键释放卡键 */
    RESET_SNAP,

    /** 机械镜头盖开 / 合 */
    LENS_OPEN,
    LENS_CLOSE,

    /** 连接成功 / 被拒绝（服务端错误、连接失败） */
    CONNECT_SUCCESS,
    ERROR_REJECT,

    /** 明确不要触感（便于组件用一个统一参数表达"这一下不震"） */
    NONE,
}

/** 一条原语步骤：原语 id + 浮点强度。 */
private data class CrispStep(val primitive: Int, val scale: Float)

/**
 * 触感播放器。**开关关闭或没有马达时所有方法都是空操作**，调用点不需要自己判断。
 *
 * 用 [rememberCrispHaptics] 拿实例。
 */
class CrispHaptics internal constructor(
    private val vibrator: Vibrator?,
    /** 降级通道要用的 View（`performHapticFeedback` 只能从 View 发）。 */
    private val view: View?,
    /** 只读偏好：开关值每次调用现读。 */
    private val prefs: RedesignPrefs,
    /** 兜底用：构造时 [vibrator] 为 null 时再取一次马达。 */
    private val appContext: Context? = null,
) {
    /** 用户开关的**当前**值：每次调用从 `SharedPreferences` 现读（不走 Compose 状态）。 */
    val enabled: Boolean get() = runCatching { prefs.haptic }.getOrDefault(true)

    /** 真正的马达句柄；构造时那个为 null 才会重新取一次。 */
    private val motor: Vibrator? by lazy(LazyThreadSafetyMode.NONE) {
        vibrator ?: appContext?.let { obtainVibrator(it) }
    }

    /** 本机是否真有振动马达。 */
    val hasMotor: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { motor?.hasVibrator() == true }.getOrDefault(false)
    }

    /**
     * 这台机器是否支持全部用到的原语（只看系统能力，不含诊断开关）。马达必须**支持全部**，
     * 否则 `addPrimitive` 在部分 ROM 上会静默失效 —— 那就整体降级，别混着用。
     */
    private val primitivesSupported: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            false
        } else {
            runCatching { motor?.areAllPrimitivesSupported(*allPrimitives) == true }.getOrDefault(false)
        }
    }

    /**
     * 实际走的通道：true = Android 11+ 触觉原语；false = 降级到 `HapticFeedbackConstants`。
     */
    val compositionSupported: Boolean
        get() = primitivesSupported

    /** 有马达且开关开着：false 时 [play] 什么都不做。 */
    val available: Boolean get() = enabled && hasMotor

    private var lastScrollTickMs = 0L

    /** 用到的原语集合（实例级：数值来自 const，不触发 `VibrationEffect$Composition` 类加载）。 */
    private val allPrimitives = intArrayOf(
        P_CLICK, P_TICK, P_THUD, P_LOW_TICK, P_QUICK_RISE, P_QUICK_FALL,
    )

    // -----------------------------------------------------------------------
    // 语义方法（调用点只用这些）
    // -----------------------------------------------------------------------

    /** 普通按键（键帽 / 圆钮 / UI 按钮）。 */
    fun keyTap() = play(HapticCue.KEY_TAP)

    /** 键帽上滑越过阈值。 */
    fun keySwipeUp() = play(HapticCue.KEY_SWIPE_UP)

    /** 空格滑行移光标：每移一格调一次。 */
    fun cursorScrub() = play(HapticCue.CURSOR_SCRUB)

    /** 粘滞修饰键 / 开关：锁定（开）或解锁（关）。 */
    fun modifierToggle(locked: Boolean) =
        play(if (locked) HapticCue.MODIFIER_LOCK else HapticCue.MODIFIER_UNLOCK)

    /** 实体鼠标键按下（也用于触控板页的物理左/右键）。 */
    fun mouseDown() = play(HapticCue.MOUSE_DOWN)

    /** 实体鼠标键抬起：更轻的一下，和按下构成非对称手感。 */
    fun mouseUp() = play(HapticCue.MOUSE_UP)

    /**
     * 虚拟单击：触控板点按 / 滚轮中键。
     *
     * 为什么不是 `mouseDown(); mouseUp()` 两次调用：两次 `vibrate()` 之间会互相打断，
     * 后一条直接把前一条掐掉，只剩轻的那一下。合成**一条**波形才是"咔哒 + 回弹"。
     */
    fun mouseClick() = play(HapticCue.MOUSE_CLICK)

    /** 进入拖拽锁定。 */
    fun dragLock() = play(HapticCue.DRAG_LOCK)

    /**
     * 滚轮刻度。**必须绑定步进**：调用点只在"确实发出了 N 个单位滚轮增量"时调用，
     * 不要放进每帧回调。甩得特别快时用时间闸门兜住连发（[ScrollTickMinGapMs]）。
     */
    fun scrollTick(units: Int = 1) {
        if (units == 0) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastScrollTickMs < ScrollTickMinGapMs) {
            return
        }
        lastScrollTickMs = now
        play(HapticCue.SCROLL_TICK)
    }

    /** 单轴滑块跨越刻度。 */
    fun sliderTick() = play(HapticCue.SLIDER_TICK)

    /** 滑块松手回弹归零。 */
    fun sliderSpringBack() = play(HapticCue.SLIDER_SPRING_BACK)

    /** 复位（陀螺仪归零 / 一键释放卡键）。 */
    fun resetSnap() = play(HapticCue.RESET_SNAP)

    /** 机械镜头盖：开 / 合。 */
    fun lensCover(isOpening: Boolean) =
        play(if (isOpening) HapticCue.LENS_OPEN else HapticCue.LENS_CLOSE)

    /** 连接成功。 */
    fun connectSuccess() = play(HapticCue.CONNECT_SUCCESS)

    /** 被拒绝（服务端错误 / 连接失败）。 */
    fun errorReject() = play(HapticCue.ERROR_REJECT)

    // -----------------------------------------------------------------------
    // 播放
    // -----------------------------------------------------------------------

    fun play(cue: HapticCue) {
        if (cue == HapticCue.NONE) return
        if (!hasMotor) {
            Log.w(CRISP_TAG, "${cue.name} 跳过：hasMotor=false")
            return
        }
        if (!enabled) {
            Log.w(CRISP_TAG, "${cue.name} 跳过：开关关闭")
            return
        }
        if (compositionSupported) playComposition(cue) else playConstant(cue)
    }

    /** Android 11+ 原语通道。 */
    private fun playComposition(cue: HapticCue) {
        val steps = stepsFor(cue)
        if (steps.isEmpty()) return
        val m = motor ?: return
        try {
            val composition = VibrationEffect.startComposition()
            for (step in steps) composition.addPrimitive(usablePrimitive(step.primitive), step.scale)
            m.vibrate(composition.compose())
            Log.d(CRISP_TAG, "原语 ${cue.name} steps=${steps.joinToString { "${it.primitive}@${it.scale}" }}")
        } catch (t: Throwable) {
            // 马达被占用 / 系统振动总开关关闭：静默失败，但一定留日志
            Log.e(CRISP_TAG, "原语 ${cue.name} 抛异常", t)
        }
    }

    /** 低版本 / 马达不支持原语时的降级通道：系统语义触感。 */
    private fun playConstant(cue: HapticCue) {
        val v = view ?: return
        val constant = constantFor(cue)
        try {
            // FLAG_IGNORE_GLOBAL_SETTING：系统的「触摸时振动」总开关不该悄悄吃掉 App 内已经打开的开关
            // （旧实现被这个坑了好几轮）。App 自己的设置项才是唯一的事实来源。
            // 该 flag 在 API 33 被标记 deprecated（推荐改用 VibratorManager/VibrationAttributes 那条路），
            // 但这里正是"降级通道"，用它才对得上历史行为，所以显式压制。
            @Suppress("DEPRECATION")
            v.performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
            Log.d(CRISP_TAG, "降级 ${cue.name} constant=$constant")
        } catch (t: Throwable) {
            Log.e(CRISP_TAG, "降级 ${cue.name} 抛异常", t)
        }
    }

    // -----------------------------------------------------------------------
    // cue → 参数表（这里也是**唯一**写强度的地方，调用点永不写数值）
    // -----------------------------------------------------------------------

    private fun stepsFor(cue: HapticCue): List<CrispStep> = when (cue) {
        HapticCue.KEY_TAP -> listOf(CrispStep(P_CLICK, 0.75f))
        HapticCue.KEY_SWIPE_UP -> listOf(CrispStep(P_LOW_TICK, 0.7f))
        HapticCue.CURSOR_SCRUB -> listOf(CrispStep(P_LOW_TICK, 0.4f))
        HapticCue.MODIFIER_LOCK -> listOf(CrispStep(P_CLICK, 0.8f))
        HapticCue.MODIFIER_UNLOCK -> listOf(CrispStep(P_TICK, 0.4f))
        HapticCue.MOUSE_DOWN -> listOf(CrispStep(P_CLICK, 0.85f))
        HapticCue.MOUSE_UP -> listOf(CrispStep(P_TICK, 0.45f))
        HapticCue.MOUSE_CLICK -> listOf(
            CrispStep(P_CLICK, 0.85f),
            CrispStep(P_TICK, 0.45f),
        )
        HapticCue.DRAG_LOCK -> listOf(CrispStep(P_THUD, 0.9f))
        HapticCue.SCROLL_TICK -> listOf(CrispStep(P_LOW_TICK, 0.5f))
        HapticCue.SLIDER_TICK -> listOf(CrispStep(P_LOW_TICK, 0.35f))
        HapticCue.SLIDER_SPRING_BACK -> listOf(
            CrispStep(P_QUICK_FALL, 0.6f),
            CrispStep(P_THUD, 0.7f),
        )
        HapticCue.RESET_SNAP -> listOf(
            CrispStep(P_QUICK_FALL, 0.7f),
            CrispStep(P_CLICK, 0.8f),
        )
        HapticCue.LENS_OPEN -> listOf(
            CrispStep(P_QUICK_RISE, 0.6f),
            CrispStep(P_CLICK, 0.8f),
        )
        HapticCue.LENS_CLOSE -> listOf(
            CrispStep(P_QUICK_FALL, 0.6f),
            CrispStep(P_THUD, 0.85f),
        )
        HapticCue.CONNECT_SUCCESS -> listOf(CrispStep(P_CLICK, 0.9f))
        HapticCue.ERROR_REJECT -> listOf(CrispStep(P_THUD, 0.9f))
        HapticCue.NONE -> emptyList()
    }

    /**
     * 单个原语不受支持时换成最接近的一个，保证发出去的每一段都是这台机器认识的 ——
     * 混着发不支持的 id 在部分 ROM 上会让整条 composition 静默失效。
     */
    private fun usablePrimitive(primitive: Int): Int {
        if (supports(primitive)) return primitive
        return when (primitive) {
            P_THUD -> P_CLICK
            P_QUICK_RISE, P_QUICK_FALL, P_SPIN -> P_TICK
            P_LOW_TICK -> P_TICK
            else -> P_CLICK
        }
    }

    private fun supports(primitive: Int): Boolean = runCatching {
        motor?.arePrimitivesSupported(primitive)?.firstOrNull() == true
    }.getOrDefault(false)

    /** cue → `HapticFeedbackConstants`（降级通道）。 */
    private fun constantFor(cue: HapticCue): Int = when (cue) {
        HapticCue.KEY_TAP -> HapticFeedbackConstants.KEYBOARD_TAP
        HapticCue.KEY_SWIPE_UP,
        HapticCue.CURSOR_SCRUB,
        HapticCue.SCROLL_TICK,
        HapticCue.SLIDER_TICK,
        HapticCue.MODIFIER_UNLOCK,
        HapticCue.MOUSE_UP,
        -> HapticFeedbackConstants.CLOCK_TICK

        HapticCue.MODIFIER_LOCK,
        HapticCue.MOUSE_DOWN,
        HapticCue.MOUSE_CLICK,
        HapticCue.RESET_SNAP,
        HapticCue.LENS_OPEN,
        -> HapticFeedbackConstants.CONTEXT_CLICK

        HapticCue.DRAG_LOCK,
        HapticCue.SLIDER_SPRING_BACK,
        HapticCue.LENS_CLOSE,
        -> HapticFeedbackConstants.LONG_PRESS

        // CONFIRM / REJECT 是 API 30 才有的常量：低版本用最接近的语义顶上
        HapticCue.CONNECT_SUCCESS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }

        HapticCue.ERROR_REJECT ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }

        HapticCue.NONE -> HapticFeedbackConstants.NO_HAPTICS
    }

    private companion object {
        /**
         * 用到的全部原语。名字刻意**不**与 `VibrationEffect.Composition` 的字段同名 ——
         * 同名时 Kotlin 会把这个 `const val` 的初始化式当成自引用（"must be initialized"）。
         *
         * 这些常量在 android.jar 里是编译期常量（`PRIMITIVE_CLICK = 1` …），kotlinc 会把数值直接内联，
         * 所以 API 26 上也不会去碰 `VibrationEffect$Composition` 这个类（碰了就是 NoSuchFieldError）。
         */
        const val P_CLICK = VibrationEffect.Composition.PRIMITIVE_CLICK
        const val P_TICK = VibrationEffect.Composition.PRIMITIVE_TICK
        const val P_THUD = VibrationEffect.Composition.PRIMITIVE_THUD
        const val P_LOW_TICK = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        const val P_QUICK_RISE = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
        const val P_QUICK_FALL = VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
        const val P_SPIN = VibrationEffect.Composition.PRIMITIVE_SPIN
    }
}

/**
 * 记住一个 [CrispHaptics]。开关值不参与构造：实例里的 [CrispHaptics.enabled] 每次调用现读
 * `RedesignPrefs.haptic`，所以被 `pointerInput` 长期捕获的同一个实例不会停在旧值。
 */
@Composable
fun rememberCrispHaptics(): CrispHaptics {
    val context = LocalContext.current
    val view = LocalView.current
    return remember(context, view) {
        val appCtx = context.applicationContext
        val vibrator = obtainVibrator(appCtx)
        // 降级通道走 View.performHapticFeedback：view 自身那个开关必须是开的，否则会被静默吞掉
        runCatching { view.isHapticFeedbackEnabled = true }
        val primitives = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator != null) {
                vibrator.arePrimitivesSupported(*CrispHapticsPrimitives)
                    .mapIndexed { i, ok -> "${CrispHapticsPrimitives[i]}=$ok" }
                    .joinToString(",")
            } else {
                "n/a(API<30)"
            }
        }.getOrDefault("err")
        Log.i(
            CRISP_TAG,
            "rememberCrispHaptics build=$HAPTIC_BUILD_TAG API=${Build.VERSION.SDK_INT} " +
                "vibrator=${vibrator?.javaClass?.simpleName} hasVibrator=${vibrator?.hasVibrator()} " +
                "primitives[$primitives]",
        )
        CrispHaptics(
            vibrator = vibrator,
            view = view,
            prefs = RedesignPrefs(appCtx),
            appContext = appCtx,
        )
    }
}

/** 只给日志用：把原语 id 列表暴露给 [rememberCrispHaptics] 的探针。 */
private val CrispHapticsPrimitives = intArrayOf(
    VibrationEffect.Composition.PRIMITIVE_CLICK,
    VibrationEffect.Composition.PRIMITIVE_TICK,
    VibrationEffect.Composition.PRIMITIVE_THUD,
    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
    VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
)

/** API 31+ 走 `VibratorManager.defaultVibrator`，低版本走老的 `VIBRATOR_SERVICE`。拿不到就返回 null。 */
private fun obtainVibrator(context: Context): Vibrator? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
} catch (_: Throwable) {
    null
}
