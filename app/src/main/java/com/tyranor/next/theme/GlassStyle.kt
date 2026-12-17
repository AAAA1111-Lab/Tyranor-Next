package com.tyranor.next.theme

import android.animation.ValueAnimator
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * 应用根背景统一组件：
 * - 复古玻璃：黑灰三档竖向渐变 + 白色顶部光晕 + 主题色对角环境光；
 * - 白雾玻璃：64dp 模糊图片底图 + 16% 白纱 + 38% 压暗 + 主题色环境光 + 轻暗角；
 * - 流光玻璃：64dp 模糊图片底图 + 72% 深暖压暗膜 + 轻暗角 + 页面背景浮动光晕（卡片为低透明度白色薄膜 + 上下缘发丝高光）；
 * - 默认风格：纯色底 + 可选背景粒子（由 [DefaultPageBackgroundLayer] 绘制）。
 * 所有顶层组合（MainActivity / AppScreenScaffold）必须经本组件包裹，否则透明页面背景会露出
 * 窗口底色。内部保留 Surface 以维持 contentColor 语义。
 */
@Composable
fun GlassBackground(
    modifier: Modifier = Modifier,
    retroGlassBackgroundModifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.fillMaxSize()) {
            val retroGlass = AppThemeColors.isGlass
            val milkGlass = AppThemeColors.isMilkGlass
            val flowGlass = AppThemeColors.isFlowGlass
            if (AppThemeColors.hasDarkBackdrop) {
                val backdrop = if (retroGlass) {
                    retroGlassBackgroundModifier.glassPageBackground(AppThemeColors.primary)
                } else {
                    Modifier
                }
                Box(Modifier.fillMaxSize().then(backdrop)) {
                    if (milkGlass) MilkGlassPageBackgroundLayer()
                    if (flowGlass) FlowGlassPageBackgroundLayer()
                    CustomBackgroundImageLayer()
                }
            } else {
                DefaultPageBackgroundLayer()
            }
            Box(Modifier.fillMaxSize()) {
                content()
            }
        }
    }
}

/**
 * 白雾玻璃外观的共享底图：模糊图片 + 16% 白纱 + 38% 压暗 + 主题色低透明度环境光。
 *
 * 当前底图是明亮彩色壁纸，需要压暗到参考图的深色调，但不能过暗；压暗后再叠白纱/
 * 环境光，保留蓝紫粉的低频色场。页面使用 64dp 实时模糊，浮层用 40dp。
 *
 * [blurRadius] 允许页面与浮层使用不同强度的实时高斯模糊；图片资源本身也做了轻度
 * 预模糊，API < 31 不支持 [blur] 时仍能保持柔和底图。
 */
@Composable
private fun MilkGlassBackdrop(
    modifier: Modifier = Modifier,
    blurRadius: Dp,
) {
    val accent = AppThemeColors.primary
    Box(modifier) {
        Image(
            painter = painterResource(R.drawable.bg_milk_glass),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .blur(radius = blurRadius, edgeTreatment = BlurredEdgeTreatment.Rectangle),
        )
        // 先提亮再整体压暗：既保留彩色壁纸的色相，又把明度落到参考图的深色区间。
        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.16f)))
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val glow = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.42f),
                    radius = size.width * 0.85f,
                )
                onDrawBehind { drawRect(glow) }
            },
        )
    }
}

/**
 * 白雾玻璃外观的页面背景：共享底图 + 顶部/底部极轻暗角。
 *
 * 亮度关系对齐参考图：彩色底图中性区约 L160，16% 白纱 + 38% 压暗后约 L109；页面条目
 * 叠 [MilkSurface]（70% 白）后落在 L≈211，深色正文对比度约 9:1。
 */
@Composable
private fun MilkGlassPageBackgroundLayer() {
    Box(Modifier.fillMaxSize()) {
        MilkGlassBackdrop(Modifier.fillMaxSize(), blurRadius = 64.dp)
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val vignette = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.10f),
                    0.55f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.18f),
                )
                onDrawBehind { drawRect(vignette) }
            },
        )
    }
}

/**
 * 白雾玻璃弹窗/抽屉的面板底：同一张模糊页面底图 + 50% 白纱。
 *
 * 面板不铺浅色实底：用户要求浮层背景沿用页面背景。这里用同一张页面底图铺满面板，
 * 既保留页面背景的纹理，又遮住底层卡片/导航文字（直接半透明会让它们重影）。
 * 面板条目叠 [MilkItemOnPanel]（45% 白）；面板本身已有 50% 白纱，最终亮度约 L215，
 * 与页面 70% 条目（L≈211）对齐；面板与条目都使用深色正文。
 */
@Composable
fun MilkGlassPanelBackground(
    modifier: Modifier = Modifier,
    veilColor: Color = Color.White.copy(alpha = 0.50f),
) {
    Box(modifier) {
        MilkGlassBackdrop(Modifier.fillMaxSize(), blurRadius = 40.dp)
        Box(Modifier.fillMaxSize().background(veilColor))
    }
}

/**
 * 流光玻璃外观的共享底图：图片资源重度模糊 + 深暖压暗膜。
 *
 * 参考截图的材质是「重度模糊底图 + 深色压暗 + 低透明度白色薄膜卡片」：
 * 底图只保留低频色场，压暗膜把它压到深色区间（白字对比度足够），
 * 随后由卡片的 13% 白膜透出底图色彩。页面用 64dp 模糊，浮层用 40dp。
 * 注意：`Modifier.blur` 在 Android 12 以下不生效，此时直接显示未模糊的原图（底图不预模糊）。
 */
@Composable
private fun FlowGlassBackdrop(
    modifier: Modifier = Modifier,
    blurRadius: Dp,
    scrim: Color = FlowBackdropScrim,
) {
    Box(modifier) {
        Image(
            painter = painterResource(R.drawable.bg_flow_glass),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .blur(radius = blurRadius, edgeTreatment = BlurredEdgeTreatment.Rectangle),
        )
        Box(Modifier.fillMaxSize().background(scrim))
    }
}

/**
 * 流光玻璃外观的页面背景：共享底图 + 顶部/底部极轻暗角 + 缓慢浮动变化的光晕。
 *
 * 仅页面根部背景绘制浮动光晕（3 团：主题色、暖红、冷白），约 30fps 在绘制阶段读取时间
 * 驱动缓慢漂移与明暗起伏，只失效绘制、不触发重组；系统关闭动画时静止。弹窗/抽屉的
 * [FlowGlassPanelBackground] 不参与动画，保持静态底图。
 */
@Composable
private fun FlowGlassPageBackgroundLayer() {
    val accent = AppThemeColors.primary
    var glowSeconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        if (!ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        var startNanos = 0L
        var lastUpdateNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (startNanos == 0L) startNanos = now
                if (lastUpdateNanos == 0L || now - lastUpdateNanos >= FlowGlowFrameIntervalNanos) {
                    lastUpdateNanos = now
                    glowSeconds = (now - startNanos) / 1_000_000_000f
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        FlowGlassBackdrop(Modifier.fillMaxSize(), blurRadius = 64.dp)
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val vignette = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.12f),
                    0.45f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.20f),
                )
                onDrawBehind {
                    // 在绘制期读取时间状态：只失效绘制，不触发重组。
                    drawFlowGlassGlow(timeSeconds = glowSeconds, accent = accent)
                    drawRect(vignette)
                }
            },
        )
    }
}

/** 流光玻璃页面背景光晕的刷新间隔（约 30fps，与默认主题粒子一致）。 */
private const val FlowGlowFrameIntervalNanos = 33_000_000L

/**
 * 三团缓慢漂移、明暗起伏的柔和径向光晕，只画在页面背景层：
 * - 主题色（右上，主光，跟随「色调轮盘」换色）；
 * - 暖红（左下，呼应底图红叶）；
 * - 冷白（中部，呼应底图天空亮斑）。
 * 相位由累计秒数推导，位置、半径与透明度连续变化，无跳变；周期约 6–10 秒，几秒内可见明显位移与明暗变化。
 */
private fun DrawScope.drawFlowGlassGlow(timeSeconds: Float, accent: Color) {
    if (size.width <= 0f || size.height <= 0f) return
    val w = size.width
    val h = size.height
    val reach = maxOf(w, h)
    val t = timeSeconds

    // 主题色主光晕：右上大范围绕行 + 明显呼吸
    val accentX = w * (0.72f + 0.24f * sin(t * 0.55f + 0.6f))
    val accentY = h * (0.28f + 0.20f * cos(t * 0.47f + 1.2f))
    val accentR = reach * (0.40f + 0.07f * sin(t * 0.63f + 0.9f))
    val accentAlpha = (0.30f + 0.12f * sin(t * 0.66f + 0.3f)).coerceAtLeast(0f)
    drawFlowGlassGlowOrb(accent, accentAlpha, Offset(accentX, accentY), accentR)

    // 暖红光晕：左下大范围漂移 + 呼吸
    val warmX = w * (0.24f + 0.24f * sin(t * 0.44f + 2.6f))
    val warmY = h * (0.70f + 0.22f * cos(t * 0.51f + 0.4f))
    val warmR = reach * (0.36f + 0.06f * cos(t * 0.58f + 1.7f))
    val warmAlpha = (0.22f + 0.08f * sin(t * 0.59f + 2.1f)).coerceAtLeast(0f)
    drawFlowGlassGlowOrb(FlowGlowWarm, warmAlpha, Offset(warmX, warmY), warmR)

    // 冷白微光：中部缓行 + 呼吸
    val coolX = w * (0.50f + 0.30f * cos(t * 0.38f + 0.2f))
    val coolY = h * (0.46f + 0.28f * sin(t * 0.42f + 1.9f))
    val coolR = reach * (0.22f + 0.04f * sin(t * 0.60f + 2.3f))
    val coolAlpha = (0.12f + 0.06f * sin(t * 0.64f + 0.8f)).coerceAtLeast(0f)
    drawFlowGlassGlowOrb(FlowGlowCool, coolAlpha, Offset(coolX, coolY), coolR)
}

private fun DrawScope.drawFlowGlassGlowOrb(color: Color, alpha: Float, center: Offset, radius: Float) {
    if (alpha <= 0.001f || radius <= 0f) return
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = alpha), Color.Transparent),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}

/**
 * 流光玻璃弹窗/抽屉的面板底：同一张模糊底图 + 更深的压暗膜（默认 77%）。
 *
 * 面板条目叠 [FlowSurface]（13% 白色薄膜），与页面卡片同材质；
 * 面板本身压得更暗，保证浮层与页面拉开层次、白字在任意底图上都可读。
 * 面板保持静态，不绘制页面背景层的浮动光晕。
 */
@Composable
fun FlowGlassPanelBackground(
    modifier: Modifier = Modifier,
    veilColor: Color = FlowPanelScrim,
) {
    Box(modifier) {
        FlowGlassBackdrop(Modifier.fillMaxSize(), blurRadius = 40.dp, scrim = veilColor)
    }
}

/**
 * 玻璃外观风格的页面背景绘制层（黑灰竖向渐变 + 白色顶部光晕 + 主题色对角环境光）。
 *
 * 由根背景与藏书阁共用。主界面底栏采样时，根背景把渐变和自定义背景图一起录入采样层。
 *
 * [accent] 由调用方在组合期读取 `AppThemeColors.primary` 后传入（不在绘制期读取快照），
 * 保证「色调轮盘」换色时随重组刷新——与原实现把 accent 读在 `GlassBackground` 函数体内一致。
 * 注意：本 Modifier 不做风格判断，调用方需自行确认处于玻璃外观风格。
 */
fun Modifier.glassPageBackground(accent: Color): Modifier = this.drawWithCache {
    val baseBrush = Brush.verticalGradient(
        colorStops = arrayOf(
            0f to GlassBgTop,
            0.52f to GlassBgMid,
            1f to GlassBgBottom,
        ),
    )
    // 顶部白色环境光：圆心略高于屏幕顶端，半径约 55% 屏高，只做微弱层次
    val topGlow = Brush.radialGradient(
        colors = listOf(GlassBgGlow, Color.Transparent),
        center = Offset(size.width * 0.5f, -size.height * 0.08f),
        radius = size.height * 0.55f,
    )
    // 主题色环境光：右上（主，位于顶栏下方、卡片区内，透过玻璃可见）+ 左下（辅，补对角深度）
    val accentTopGlow = Brush.radialGradient(
        colors = listOf(accent.copy(alpha = 0.26f), Color.Transparent),
        center = Offset(size.width * 0.85f, size.height * 0.22f),
        radius = size.width * 1.05f,
    )
    val accentBottomGlow = Brush.radialGradient(
        colors = listOf(accent.copy(alpha = 0.12f), Color.Transparent),
        center = Offset(size.width * 0.10f, size.height * 0.78f),
        radius = size.width,
    )
    onDrawBehind {
        drawRect(baseBrush)
        drawRect(topGlow)
        drawRect(accentTopGlow)
        drawRect(accentBottomGlow)
    }
}

/**
 * 浅色档「悬浮玻璃」的边缘描边。
 *
 * 纯白/浅灰背景上，半透明玻璃表面与背景几乎同色，只剩内容透出时才看得见边界——需要一条
 * 中性色发丝线把悬浮轮廓勾出来。深色档不需要（深底本身有对比，且栏体自带高光/投影）。
 *
 * 与 [glassBorder] 的区别：后者只在玻璃外观风格下生效且用白色描边；本函数**不受外观风格限制**，
 * 用中性深色，供两档液态玻璃底栏在浅色档共用，保证同一套观感。
 */
fun Modifier.glassEdgeStroke(
    shape: Shape,
    width: Dp = GlassEdgeStrokeWidth,
    color: Color = GlassOpticalBlack.copy(alpha = GlassEdgeStrokeAlpha),
): Modifier =
    this.drawWithContent {
        drawContent()
        if (size.width <= 0f || size.height <= 0f) return@drawWithContent
        drawOutline(
            outline = shape.createOutline(size, layoutDirection, this),
            color = color,
            style = Stroke(width = width.toPx()),
        )
    }

/** 浅色档悬浮描边的统一宽度（两档底栏共用，避免各自漂移）。 */
val GlassEdgeStrokeWidth: Dp = 0.5.dp

/** 浅色档悬浮描边的统一不透明度（乘在中性黑上）。 */
const val GlassEdgeStrokeAlpha: Float = 0.10f

/**
 * 玻璃风格 0.5dp 发丝描边；默认风格与白雾玻璃原样返回。
 * - 复古玻璃：全周 [GlassBorder] 细线（颜色/显隐由 [AppThemeColors] 快照驱动，风格切换自动重组刷新）；
 * - 流光玻璃：只在上、下缘高亮的定向发丝线——竖向渐变白线，顶/底约 50% 白、两侧几乎隐去，
 *   对齐参考通知卡片「上下缘白色高光、左右无描边」的玻璃材质；
 * - 用 drawWithContent 在内容之后绘制，保证描边盖在卡片/条目背景之上。
 */
fun Modifier.glassBorder(
    shape: Shape = AppComponentShape,
    width: Dp = 0.5.dp,
    color: Color = GlassBorder,
): Modifier {
    return when {
        AppThemeColors.isFlowGlass -> {
            // 默认调用方未传颜色（GlassBorder 是复古玻璃的均匀细线色）时用流光玻璃的上/下缘高光色；
            // 显式传入的边框色（如提示胶囊的 FlowRim）按调用方取值。
            val rim = if (color == GlassBorder) FlowRim else color
            this.drawWithCache {
                if (size.width <= 0f || size.height <= 0f) {
                    onDrawWithContent { drawContent() }
                } else {
                    val outline = shape.createOutline(size, layoutDirection, this)
                    val brush = Brush.verticalGradient(
                        0f to rim,
                        0.10f to rim.copy(alpha = FlowRimSideAlpha),
                        0.90f to rim.copy(alpha = FlowRimSideAlpha),
                        1f to rim,
                    )
                    val stroke = Stroke(width = width.toPx())
                    onDrawWithContent {
                        drawContent()
                        drawOutline(outline = outline, brush = brush, style = stroke)
                    }
                }
            }
        }
        AppThemeColors.isGlass -> this.drawWithContent {
            drawContent()
            if (size.width <= 0f || size.height <= 0f) return@drawWithContent
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                color = color,
                style = Stroke(width = width.toPx()),
            )
        }
        else -> this
    }
}

/** 流光玻璃发丝描边在左右两侧残留的透明度：几乎隐去，只在上下缘形成高光线。 */
private const val FlowRimSideAlpha = 0.06f
