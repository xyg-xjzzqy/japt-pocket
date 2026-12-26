package com.japt.pocket.v2.core.designsystem

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 液态玻璃光学引擎（基于 NEORUAA/Glasmio Apache-2.0 的 iOS 27 QuartzCore 材质方程移植）。
 *
 * 核心管线（API 33+ AGSL 单 Pass 光学材质 + API 31-32 柔和模糊回退）：
 * 1. iOS 27 连续超椭圆 SDF（supercircle_sdf）与边界/椭圆混合法线；
 * 2. 双射线光学折射（内折射凸面透镜 + 可选 7 段光谱色散 + Regular 外边缘独立折射）；
 * 3. QuartzCore Max-Luma 亮度衰减与色度补偿 + Face 色彩矩阵（Regular Light/Dark & Clear 配方）；
 * 4. 背板自适应高光描边（NativeVibrantColorMatrix 直接作用于采样背板，非实白硬框）+ 底部高斯柔影环；
 * 5. 跟手 8 点 Gauss-Legendre 柔光按压高光（PressHighlight）。
 */

/** 当前全局界面风格：默认简约 Miuix，切换后启用液态玻璃引擎。 */
val LocalVisualStyle = staticCompositionLocalOf { VisualStyle.MIUIX }

/** 液态玻璃材质档位：默认标准 Regular，可切换为清透 Clear。 */
val LocalGlassMaterialMode = staticCompositionLocalOf { GlassMaterialMode.REGULAR }

/** 判断当前是否处于液态玻璃风格。 */
val isLiquidGlass: Boolean
    @Composable get() = LocalVisualStyle.current == VisualStyle.LIQUID_GLASS

/**
 * 页面级 Scaffold 与 TopAppBar 的容器底色：
 * 简约 Miuix 下保持原有实底；液态玻璃下透明以透出根部柔彩极光背板。
 */
@Composable
fun appScaffoldContainerColor(): Color =
    if (isLiquidGlass) Color.Transparent else MaterialTheme.colorScheme.background

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun appTopBarColors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = appScaffoldContainerColor(),
    scrolledContainerColor = appScaffoldContainerColor(),
)

/** 供浮层玻璃组件（悬浮胶囊底栏、经典玻璃底栏）实时采样的共享背板状态。 */
@Stable
class LiquidBackdropState(
    val layer: GraphicsLayer,
) {
    var hostPositionInRoot by mutableStateOf(Offset.Zero)
}

val LocalLiquidBackdropHost = compositionLocalOf<LiquidBackdropState?> { null }

/** 仅录制根部氛围画布的独立背板层：供页面内所有卡片、控件、Hero 与顶栏实时光学折射，零自采样循环。 */
val LocalLiquidAmbientBackdrop = compositionLocalOf<LiquidBackdropState?> { null }

@Composable
fun rememberLiquidBackdropState(): LiquidBackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LiquidBackdropState(layer) }
}

/**
 * 标记被浮层玻璃实时采样的页面内容宿主。
 * 无论 [enabled] 真假均保持同一条 Modifier 链结构，避免底栏显隐切换时触发整棵 NavHost 子树重建卡顿。
 */
fun Modifier.liquidBackdropSource(
    state: LiquidBackdropState,
    enabled: Boolean,
): Modifier = this
    .onGloballyPositioned { coords ->
        if (enabled) {
            state.hostPositionInRoot = coords.positionInRoot()
        }
    }
    .drawWithContent {
        if (enabled) {
            state.layer.record {
                this@drawWithContent.drawContent()
            }
            drawLayer(state.layer)
        } else {
            drawContent()
        }
    }

/**
 * Glasmio iOS 27 QuartzCore 实测材质配方（Regular Light / Regular Dark Small & Large / Clear）。
 * 数值严格对齐 Glasmio `docs/native-materials.md` 与 `NavigationMaterialRenderer.kt`。
 */
@Stable
data class GlasmioMaterialRecipe(
    val saturation: Float,
    val black: Float,
    val white: Float,
    val faceFillAlpha: Float,
    val luminanceRollOff: Float,
    val outerRefractionOpacity: Float,
    val blurScale: Float,
    val isClear: Boolean,
) {
    companion object {
        fun resolve(
            isDark: Boolean,
            mode: GlassMaterialMode,
            isLargeSurface: Boolean = false,
        ): GlasmioMaterialRecipe = when {
            mode == GlassMaterialMode.CLEAR -> GlasmioMaterialRecipe(
                saturation = 1.06f,
                black = if (isDark) 0.08f else 0.125f,
                white = 1.08f,
                faceFillAlpha = 0f,
                luminanceRollOff = if (isDark) 0.16f else 0f,
                outerRefractionOpacity = 0f,
                blurScale = 0.24f,
                isClear = true,
            )
            isDark -> GlasmioMaterialRecipe(
                saturation = 1.30f,
                black = 0.125f,
                white = 1.125f,
                faceFillAlpha = 0f,
                luminanceRollOff = if (isLargeSurface) 0.58f else 0.40f,
                outerRefractionOpacity = 0.56f,
                blurScale = 1.0f,
                isClear = false,
            )
            else -> GlasmioMaterialRecipe(
                saturation = 1.20f,
                black = 0.40f,
                white = 1.03f,
                faceFillAlpha = 0.20f,
                luminanceRollOff = 0f,
                outerRefractionOpacity = 0.56f,
                blurScale = 1.0f,
                isClear = false,
            )
        }
    }
}

/**
 * 全局缓存 AGSL RuntimeShader，避免首次进入页面或快速滑动列表时在主线程重复编译着色器。
 */
private object LiquidShaderCache {
    @Volatile
    private var materialShader: RuntimeShader? = null

    @Volatile
    private var dockSpecular: RuntimeShader? = null

    @Volatile
    private var cardSpecular: RuntimeShader? = null

    @Volatile
    private var pressGlow: RuntimeShader? = null

    fun material(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return materialShader ?: compile(GLASMIO_MATERIAL_AGSL).also { materialShader = it }
    }

    fun dockSpecular(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return dockSpecular ?: compile(SPECULAR_BORDER_AGSL).also { dockSpecular = it }
    }

    fun cardSpecular(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return cardSpecular ?: compile(SPECULAR_BORDER_AGSL).also { cardSpecular = it }
    }

    fun pressGlow(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return pressGlow ?: compile(PRESS_GLOW_AGSL).also { pressGlow = it }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun compile(source: String): RuntimeShader? =
        runCatching { RuntimeShader(source) }.getOrNull()
}

/** 液态玻璃光学参数：统一描述模糊半径、内外折射深度、色散强度与边缘高光。 */
@Stable
data class LiquidGlassSpec(
    val blurRadius: Dp,
    val refractionHeight: Dp,
    val refractionAmount: Dp,
    val depthEffect: Float,
    val chromaticAberration: Float,
    val lightTintAlpha: Float,
    val darkTintAlpha: Float,
    val specularAlphaLight: Float,
    val specularAlphaDark: Float,
    val specularBorderWidth: Dp = 1.dp,
    val outerRefractionHeight: Dp = 6.dp,
    val outerRefractionAmount: Dp = 6.dp,
    val isLargeSurface: Boolean = false,
)

object LiquidGlassPresets {
    /** 悬浮胶囊底栏：Glasmio 标准导航栏光学折射（实时模糊 + 双射线边缘折射 + 7 段色散 + 自适应亮边）。 */
    val FloatingDock = LiquidGlassSpec(
        blurRadius = 14.dp,
        refractionHeight = 18.dp,
        refractionAmount = 18.dp,
        depthEffect = 0.28f,
        chromaticAberration = 0.30f,
        lightTintAlpha = 0.36f,
        darkTintAlpha = 0.34f,
        specularAlphaLight = 0.88f,
        specularAlphaDark = 0.42f,
        specularBorderWidth = 1.05.dp,
        outerRefractionHeight = 8.dp,
        outerRefractionAmount = 9.dp,
        isLargeSurface = false,
    )

    /** 悬浮底栏内部的液态指示胶囊：更晶莹、凸面透镜放大与边缘色散更鲜明。 */
    val DockLensPill = LiquidGlassSpec(
        blurRadius = 5.dp,
        refractionHeight = 16.dp,
        refractionAmount = 22.dp,
        depthEffect = 0.40f,
        chromaticAberration = 0.42f,
        lightTintAlpha = 0.20f,
        darkTintAlpha = 0.18f,
        specularAlphaLight = 0.92f,
        specularAlphaDark = 0.48f,
        specularBorderWidth = 0.95.dp,
        outerRefractionHeight = 6.dp,
        outerRefractionAmount = 10.dp,
        isLargeSurface = false,
    )

    /** 经典贴底玻璃底栏：柔和磨砂背板 + 顶部镜面折光。 */
    val ClassicBar = LiquidGlassSpec(
        blurRadius = 16.dp,
        refractionHeight = 10.dp,
        refractionAmount = 9.dp,
        depthEffect = 0.12f,
        chromaticAberration = 0.14f,
        lightTintAlpha = 0.48f,
        darkTintAlpha = 0.46f,
        specularAlphaLight = 0.74f,
        specularAlphaDark = 0.30f,
        specularBorderWidth = 0.85.dp,
        outerRefractionHeight = 5.dp,
        outerRefractionAmount = 5.dp,
        isLargeSurface = true,
    )

    /** 首页 Hero 状态大卡与关键浮层：真实背板模糊 + Glasmio 大面配方 + 双射线边缘折射。 */
    val GlassHero = LiquidGlassSpec(
        blurRadius = 12.dp,
        refractionHeight = 16.dp,
        refractionAmount = 14.dp,
        depthEffect = 0.22f,
        chromaticAberration = 0.24f,
        lightTintAlpha = 0.40f,
        darkTintAlpha = 0.36f,
        specularAlphaLight = 0.92f,
        specularAlphaDark = 0.44f,
        specularBorderWidth = 1.1.dp,
        outerRefractionHeight = 7.dp,
        outerRefractionAmount = 7.dp,
        isLargeSurface = true,
    )

    /** 顶栏玻璃背板：实时模糊承托滚动氛围 + 底部高光细线。 */
    val GlassTopBar = LiquidGlassSpec(
        blurRadius = 14.dp,
        refractionHeight = 8.dp,
        refractionAmount = 6.dp,
        depthEffect = 0.08f,
        chromaticAberration = 0.10f,
        lightTintAlpha = 0.48f,
        darkTintAlpha = 0.44f,
        specularAlphaLight = 0.76f,
        specularAlphaDark = 0.32f,
        specularBorderWidth = 0.8.dp,
        outerRefractionHeight = 4.dp,
        outerRefractionAmount = 4.dp,
        isLargeSurface = true,
    )

    /**
     * 全站列表卡片（BentoCard / PrecisionSurface）：
     * 采样已柔和化的根部极光背板（blurRadius = 0.dp 零离屏模糊开销），通过 Glasmio 单 Pass
     * 超椭圆 SDF + 双射线折射 + QuartzCore 色彩矩阵 + 背板自适应高光边呈现真正立体的液态玻璃质感。
     */
    val GlassCard = LiquidGlassSpec(
        blurRadius = 0.dp,
        refractionHeight = 15.dp,
        refractionAmount = 13.dp,
        depthEffect = 0.18f,
        chromaticAberration = 0.22f,
        lightTintAlpha = 0.44f,
        darkTintAlpha = 0.36f,
        specularAlphaLight = 0.92f,
        specularAlphaDark = 0.42f,
        specularBorderWidth = 1.0.dp,
        outerRefractionHeight = 6.dp,
        outerRefractionAmount = 6.dp,
        isLargeSurface = false,
    )

    /** 次要按钮与胶囊控件：清透玻璃透镜体 + 明显边缘折射与高光。 */
    val GlassControl = LiquidGlassSpec(
        blurRadius = 0.dp,
        refractionHeight = 13.dp,
        refractionAmount = 14.dp,
        depthEffect = 0.24f,
        chromaticAberration = 0.26f,
        lightTintAlpha = 0.38f,
        darkTintAlpha = 0.32f,
        specularAlphaLight = 0.94f,
        specularAlphaDark = 0.46f,
        specularBorderWidth = 1.0.dp,
        outerRefractionHeight = 5.dp,
        outerRefractionAmount = 6.dp,
        isLargeSurface = false,
    )

    /** 输入框微凹磨砂玻璃槽：零外投影（永不截断），采样极光背板 + 内凹暗边 + 聚焦发光内描边。 */
    val GlassInput = LiquidGlassSpec(
        blurRadius = 0.dp,
        refractionHeight = 10.dp,
        refractionAmount = 8.dp,
        depthEffect = 0.10f,
        chromaticAberration = 0.12f,
        lightTintAlpha = 0.42f,
        darkTintAlpha = 0.32f,
        specularAlphaLight = 0.86f,
        specularAlphaDark = 0.34f,
        specularBorderWidth = 0.95.dp,
        outerRefractionHeight = 4.dp,
        outerRefractionAmount = 4.dp,
        isLargeSurface = false,
    )
}

/**
 * 液态玻璃柔彩极光背板画布：
 * 相比平淡单色底板，刻意构建多层次柔和光晕与对角极光色带，让上方每一张玻璃卡片、按钮、
 * 输入框和悬浮底栏在滚动与静止时都能通过 Glasmio 折射着色器真实弯曲并映射底层光影。
 */
@Composable
fun LiquidGlassAmbientCanvas(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val clearMode = LocalGlassMaterialMode.current == GlassMaterialMode.CLEAR
    val reduceMotion = rememberReduceMotion()
    val phase = if (!animate || reduceMotion) {
        0f
    } else {
        val infinite = rememberInfiniteTransition(label = "liquid_ambient")
        val animated by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 18_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "liquid_ambient_phase",
        )
        animated
    }

    val intensityBoost = if (clearMode) 1.18f else 1.0f
    val baseBg = scheme.background
    val primaryGlow = scheme.primary.copy(alpha = ((if (dark) 0.44f else 0.30f) * intensityBoost).coerceAtMost(0.65f))
    val cyanRibbon = Color(0xFF38BDF8).copy(alpha = ((if (dark) 0.30f else 0.24f) * intensityBoost).coerceAtMost(0.50f))
    val violetAurora = Color(0xFF8B5CF6).copy(alpha = ((if (dark) 0.34f else 0.20f) * intensityBoost).coerceAtMost(0.52f))
    val mintHighlight = scheme.tertiary.copy(alpha = ((if (dark) 0.24f else 0.18f) * intensityBoost).coerceAtMost(0.42f))
    val pearlBeam = if (dark) {
        Color(0xFF60A5FA).copy(alpha = 0.16f)
    } else {
        Color.White.copy(alpha = 0.58f)
    }

    Canvas(modifier = modifier) {
        drawRect(color = baseBg)
        val w = size.width
        val h = size.height
        val driftX = sin(phase) * w * 0.055f
        val driftY = cos(phase) * h * 0.036f

        // 1. 对角丝滑极光底带（赋予滚动列表上中下每一张卡片可见的边缘折射梯度）
        drawRect(
            brush = Brush.linearGradient(
                0.0f to primaryGlow.copy(alpha = primaryGlow.alpha * 0.45f),
                0.30f to cyanRibbon.copy(alpha = cyanRibbon.alpha * 0.42f),
                0.62f to violetAurora.copy(alpha = violetAurora.alpha * 0.48f),
                1.0f to primaryGlow.copy(alpha = primaryGlow.alpha * 0.38f),
                start = Offset(0f, driftY),
                end = Offset(w, h - driftY),
            ),
        )

        // 2. 左上主题主光斑
        val c1 = Offset(w * 0.12f + driftX, h * 0.10f + driftY)
        val r1 = maxOf(w, h) * 0.56f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primaryGlow, Color.Transparent),
                center = c1,
                radius = r1,
            ),
            radius = r1,
            center = c1,
        )

        // 3. 右上偏中冰青折射光池
        val c2 = Offset(w * 0.88f - driftX * 0.9f, h * 0.32f - driftY * 0.8f)
        val r2 = maxOf(w, h) * 0.50f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cyanRibbon, Color.Transparent),
                center = c2,
                radius = r2,
            ),
            radius = r2,
            center = c2,
        )

        // 4. 左中偏下薰衣草极光池（为中部列表卡片边缘提供冷暖色散反差）
        val c3 = Offset(w * 0.16f - driftX * 0.7f, h * 0.60f + driftY * 0.8f)
        val r3 = maxOf(w, h) * 0.52f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(violetAurora, Color.Transparent),
                center = c3,
                radius = r3,
            ),
            radius = r3,
            center = c3,
        )

        // 5. 右下清新薄荷-蓝光晕（承托悬浮底栏与底部卡片）
        val c4 = Offset(w * 0.74f + driftX * 0.6f, h * 0.86f - driftY * 0.6f)
        val r4 = maxOf(w, h) * 0.48f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(mintHighlight, Color.Transparent),
                center = c4,
                radius = r4,
            ),
            radius = r4,
            center = c4,
        )

        // 6. 中央柔白高光丝带（在卡片超椭圆边缘折射出清晰玻璃厚度感）
        val cBeam = Offset(w * 0.52f + driftX * 0.4f, h * 0.44f - driftY * 0.5f)
        val rBeam = maxOf(w, h) * 0.38f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(pearlBeam, Color.Transparent),
                center = cBeam,
                radius = rBeam,
            ),
            radius = rBeam,
            center = cBeam,
        )
    }
}

/**
 * Glasmio QuartzCore 实时背板光学液态玻璃修饰符：
 * - API 33+：真实背板采样 +（可选）高斯模糊 + 单 Pass Glasmio 超椭圆 SDF 双射线折射、7 段色散、
 *   Max-Luma 亮度保色矩阵、背板自适应镜面亮边与底部高斯柔影环；
 * - API 31-32：平滑回退至真实背板模糊 + 晶莹高光描边；
 * - 内部缓存 RenderEffect 几何键，静态卡片在滑动与重绘时零重复创建开销。
 */
fun Modifier.liquidGlassBackdrop(
    shape: Shape,
    spec: LiquidGlassSpec = LiquidGlassPresets.FloatingDock,
    tintColor: Color? = null,
    cornerRadius: Dp? = null,
    backdropSource: LiquidBackdropState? = null,
): Modifier = composed {
    val backdrop = backdropSource ?: LocalLiquidBackdropHost.current
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val materialMode = LocalGlassMaterialMode.current
    val density = LocalDensity.current
    val recipe = remember(dark, materialMode, spec.isLargeSurface) {
        GlasmioMaterialRecipe.resolve(dark, materialMode, spec.isLargeSurface)
    }

    var elementPosition by remember { mutableStateOf(Offset.Zero) }
    val glassLayer = rememberGraphicsLayer()
    val effectCache = remember { CachedGlassEffectHolder() }

    val semanticTint = remember(tintColor, dark, recipe.isClear) {
        resolveSemanticGlassTint(tintColor, dark, recipe.isClear)
    }
    val fallbackFill = tintColor?.copy(
        alpha = min(tintColor.alpha, if (dark) spec.darkTintAlpha else spec.lightTintAlpha),
    ) ?: if (dark) {
        scheme.surfaceContainerLow.copy(alpha = if (recipe.isClear) spec.darkTintAlpha * 0.55f else spec.darkTintAlpha)
    } else {
        Color.White.copy(alpha = if (recipe.isClear) spec.lightTintAlpha * 0.48f else spec.lightTintAlpha)
    }
    val borderWidthPx = with(density) { spec.specularBorderWidth.toPx() }
    val blurPx = with(density) { (spec.blurRadius * recipe.blurScale).toPx() }
    val refractionHeightPx = with(density) { spec.refractionHeight.toPx() }
    val refractionAmountPx = with(density) { spec.refractionAmount.toPx() }
    val outerHeightPx = with(density) { spec.outerRefractionHeight.toPx() }
    val outerAmountPx = with(density) { spec.outerRefractionAmount.toPx() }
    val explicitCornerPx = cornerRadius?.let { with(density) { it.toPx() } }
    val specularColor = Color.White.copy(
        alpha = if (dark) spec.specularAlphaDark else spec.specularAlphaLight,
    )
    val outerHaloColor = Color.Black.copy(alpha = if (dark) 0.24f else 0.06f)

    this
        .onGloballyPositioned { coords ->
            elementPosition = coords.positionInRoot()
        }
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (w > 1f && h > 1f) {
                val outline = shape.createOutline(size, layoutDirection, density)
                val radiusPx = resolveCornerRadiusPx(shape, size, explicitCornerPx, density)
                val cornerRadii = extractCornerRadii(outline, size, radiusPx)
                val outlinePath = outline.toClipPath()
                val canRunGlasmioAgsl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    backdrop != null &&
                    LiquidShaderCache.material() != null

                clipPath(outlinePath) {
                    if (backdrop != null) {
                        val dx = elementPosition.x - backdrop.hostPositionInRoot.x
                        val dy = elementPosition.y - backdrop.hostPositionInRoot.y
                        glassLayer.renderEffect = effectCache.obtain(
                            width = w,
                            height = h,
                            cornerRadii = cornerRadii,
                            densityPx = density.density,
                            blurPx = blurPx,
                            refractionHeightPx = refractionHeightPx,
                            refractionAmountPx = refractionAmountPx,
                            outerHeightPx = outerHeightPx,
                            outerAmountPx = outerAmountPx,
                            depthEffect = spec.depthEffect,
                            chromaticAberration = spec.chromaticAberration,
                            isDark = dark,
                            recipe = recipe,
                            semanticTint = semanticTint,
                            materialShader = LiquidShaderCache.material(),
                        )
                        glassLayer.record {
                            translate(left = -dx, top = -dy) {
                                drawLayer(backdrop.layer)
                            }
                        }
                        drawLayer(glassLayer)
                    } else {
                        drawRect(color = fallbackFill)
                    }

                    // API 33+ Glasmio AGSL 已在像素级完成背板自适应镜面边、顶部内高光与柔影环；
                    // 仅在回退路径（API 31-32 或无背板）补画传统描边，避免双层重边。
                    if (!canRunGlasmioAgsl) {
                        if (backdrop != null) {
                            drawRect(color = fallbackFill)
                        }
                        drawSpecularRim(
                            outline = outline,
                            size = size,
                            cornerRadiusPx = radiusPx,
                            borderWidthPx = borderWidthPx,
                            specularColor = specularColor,
                            outerHaloColor = outerHaloColor,
                            specularShader = LiquidShaderCache.dockSpecular(),
                            isDark = dark,
                        )
                    }
                }
            }
            drawContent()
        }
}

/**
 * 全站液态玻璃表面（用于列表卡片 `BentoCard`/`PrecisionSurface`、次要按钮、行内胶囊）：
 * - 只要页面位于 `AppNavHost`/`SecondaryPageHost` 内（具备 `LocalLiquidAmbientBackdrop`），
 *   即直接采样根部独立极光背板并运行 **Glasmio QuartzCore AGSL 光学材质着色器**，
 *   让每张卡片和控件都拥有真实的边缘折射弯曲、超椭圆高光与保色矩阵（而非普通渐变），且零自采样循环；
 * - 在预览/独立弹窗等无氛围背板环境中自动回退至晶莹高光玻璃体。
 */
fun Modifier.liquidGlassSurface(
    shape: Shape,
    containerColor: Color,
    spec: LiquidGlassSpec = LiquidGlassPresets.GlassCard,
    cornerRadius: Dp? = null,
): Modifier = composed {
    val ambient = LocalLiquidAmbientBackdrop.current
    val scheme = MaterialTheme.colorScheme
    val isNeutralSurface = containerColor == scheme.surfaceContainerLow ||
        containerColor == scheme.surface ||
        containerColor == scheme.surfaceContainer ||
        containerColor == Color.White
    val passedTint = if (isNeutralSurface) null else containerColor

    if (ambient != null) {
        this.liquidGlassBackdrop(
            shape = shape,
            spec = spec,
            tintColor = passedTint,
            cornerRadius = cornerRadius,
            backdropSource = ambient,
        )
    } else {
        this.liquidGlassStandaloneFallback(
            shape = shape,
            containerColor = containerColor,
            spec = spec,
            cornerRadius = cornerRadius,
        )
    }
}

/**
 * 液态玻璃输入框专用微凹光学槽：
 * 零外部 shadowElevation（彻底避免被父卡片或滚动容器截断），实时采样底层极光背板走 Glasmio 折射，
 * 叠加微弱内凹顶影 + 底部亮边；聚焦或错误时在轮廓内侧渲染柔和的主题/警示发光边。
 */
fun Modifier.liquidGlassInput(
    shape: Shape,
    containerColor: Color,
    focused: Boolean,
    isError: Boolean,
    accentBorderColor: Color,
    spec: LiquidGlassSpec = LiquidGlassPresets.GlassInput,
): Modifier = composed {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val density = LocalDensity.current
    val topInsetShadow = Color.Black.copy(alpha = if (dark) 0.24f else 0.06f)
    val bottomLipHighlight = Color.White.copy(alpha = if (dark) 0.12f else 0.42f)
    val borderWidthPx = with(density) { (if (focused || isError) 1.35.dp else spec.specularBorderWidth).toPx() }
    val baseGlass = this.liquidGlassSurface(
        shape = shape,
        containerColor = if (isError || focused) containerColor else scheme.surfaceContainerLow,
        spec = spec,
    )

    baseGlass.drawWithContent {
        val w = size.width
        val h = size.height
        if (w > 1f && h > 1f) {
            val outline = shape.createOutline(size, layoutDirection, density)
            val clip = outline.toClipPath()
            clipPath(clip) {
                val topDepth = min(h * 0.26f, 14.dp.toPx())
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to topInsetShadow,
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = topDepth,
                    ),
                    size = Size(w, topDepth),
                )
                val bottomGlow = min(h * 0.28f, 14.dp.toPx())
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to bottomLipHighlight,
                        startY = h - bottomGlow,
                        endY = h,
                    ),
                    topLeft = Offset(0f, h - bottomGlow),
                    size = Size(w, bottomGlow),
                )
                if (focused || isError) {
                    drawRect(color = accentBorderColor.copy(alpha = if (dark) 0.14f else 0.07f))
                    drawOutlineStroke(
                        outline = outline,
                        widthPx = borderWidthPx * 2f,
                        brush = Brush.linearGradient(
                            0f to accentBorderColor.copy(alpha = 0.94f),
                            0.5f to accentBorderColor.copy(alpha = 0.68f),
                            1f to accentBorderColor.copy(alpha = 0.90f),
                            start = Offset.Zero,
                            end = Offset(w, h),
                        ),
                    )
                }
            }
        }
        drawContent()
    }
}

/**
 * 基于独立氛围画布背板的真液态玻璃折射（专用于页面内 Hero 大卡与悬浮顶栏）：
 * 只采样底层 `LocalLiquidAmbientBackdrop`，绝不采样自身所在的页面树，零循环渲染风险。
 */
fun Modifier.liquidGlassAmbientBackdrop(
    shape: Shape,
    spec: LiquidGlassSpec = LiquidGlassPresets.GlassHero,
    tintColor: Color? = null,
    cornerRadius: Dp? = null,
): Modifier = composed {
    val ambient = LocalLiquidAmbientBackdrop.current
    if (ambient != null) {
        this.liquidGlassBackdrop(
            shape = shape,
            spec = spec,
            tintColor = tintColor,
            cornerRadius = cornerRadius,
            backdropSource = ambient,
        )
    } else {
        val scheme = MaterialTheme.colorScheme
        this.liquidGlassStandaloneFallback(
            shape = shape,
            containerColor = tintColor ?: scheme.surfaceContainerLow,
            spec = spec,
            cornerRadius = cornerRadius,
        )
    }
}

/**
 * 叠加在带背景插画/渐变的 Hero 卡片表层的液态玻璃镜面边缘与顶部内高光。
 */
fun Modifier.liquidGlassOverlayRim(
    shape: Shape,
    borderWidth: Dp = 1.15.dp,
): Modifier = composed {
    if (!isLiquidGlass) return@composed this
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val density = LocalDensity.current
    val borderWidthPx = with(density) { borderWidth.toPx() }
    val specularColor = Color.White.copy(alpha = if (dark) 0.44f else 0.72f)
    val outerHalo = Color.Black.copy(alpha = if (dark) 0.24f else 0.08f)
    val topSheen = Color.White.copy(alpha = if (dark) 0.14f else 0.26f)
    this.drawWithContent {
        drawContent()
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@drawWithContent
        val outline = shape.createOutline(size, layoutDirection, density)
        val radiusPx = resolveCornerRadiusPx(shape, size, null, density)
        val clip = outline.toClipPath()
        clipPath(clip) {
            val sheenH = min(h * 0.24f, 22.dp.toPx())
            drawRect(
                brush = Brush.verticalGradient(
                    0f to topSheen,
                    1f to Color.Transparent,
                    startY = 0f,
                    endY = sheenH,
                ),
                size = Size(w, sheenH),
            )
            drawSpecularRim(
                outline = outline,
                size = size,
                cornerRadiusPx = radiusPx,
                borderWidthPx = borderWidthPx,
                specularColor = specularColor,
                outerHaloColor = outerHalo,
                specularShader = LiquidShaderCache.cardSpecular(),
                isDark = dark,
            )
        }
    }
}

/**
 * 液态玻璃顶栏修饰符：液态玻璃风格下启用 Glasmio 氛围背板真模糊与底部高光细线，简约模式下无副作用。
 */
fun Modifier.liquidGlassTopBar(): Modifier = composed {
    if (!isLiquidGlass) return@composed this
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val ambient = LocalLiquidAmbientBackdrop.current
    val baseMod = if (ambient != null) {
        this.liquidGlassBackdrop(
            shape = androidx.compose.ui.graphics.RectangleShape,
            spec = LiquidGlassPresets.GlassTopBar,
            backdropSource = ambient,
        )
    } else {
        val topFill = if (dark) {
            scheme.surfaceContainerLow.copy(alpha = 0.54f)
        } else {
            Color.White.copy(alpha = 0.54f)
        }
        this.drawBehind {
            drawRect(
                brush = Brush.verticalGradient(
                    0f to topFill.copy(alpha = (topFill.alpha + 0.12f).coerceAtMost(0.85f)),
                    1f to topFill,
                ),
            )
        }
    }
    val bottomRim = Color.White.copy(alpha = if (dark) 0.18f else 0.78f)
    val bottomShadow = Color.Black.copy(alpha = if (dark) 0.24f else 0.06f)
    baseMod.drawBehind {
        val lineY = size.height - 0.8.dp.toPx()
        drawLine(
            color = bottomRim,
            start = Offset(0f, lineY),
            end = Offset(size.width, lineY),
            strokeWidth = 0.8.dp.toPx(),
        )
        drawLine(
            color = bottomShadow,
            start = Offset(0f, size.height - 0.3.dp.toPx()),
            end = Offset(size.width, size.height - 0.3.dp.toPx()),
            strokeWidth = 0.5.dp.toPx(),
        )
    }
}

/**
 * Glasmio PressHighlight 风格手指跟手按压高光：
 * 在 `PointerEventPass.Initial` 只读手指落点，绝不拦截点击与列表滑动；
 * Android 13+ 使用 Glasmio 8 点 Gauss-Legendre 径向柔光多项式 + 全卡轻漫射 + 防色带抖动，
 * Android 12 回退径向渐变柔光。
 */
fun Modifier.liquidPressGlow(
    interactionSource: MutableInteractionSource,
    shape: Shape = RoundedCornerShape(AppRadii.Card),
    glowColor: Color? = null,
): Modifier = composed {
    if (!isLiquidGlass || rememberReduceMotion()) return@composed this
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val clear = LocalGlassMaterialMode.current == GlassMaterialMode.CLEAR
    val density = LocalDensity.current
    val pressed by interactionSource.collectIsPressedAsState()
    var touchPoint by remember { mutableStateOf(Offset.Unspecified) }

    val glowAlpha by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = if (pressed) AppMotion.fastEffects() else AppMotion.defaultEffects(),
        label = "liquid_press_glow",
    )
    val resolvedGlowColor = glowColor ?: if (dark) {
        Color.White.copy(alpha = if (clear) 0.30f else 0.26f)
    } else {
        Color.White.copy(alpha = if (clear) 0.42f else 0.34f)
    }

    this
        .pointerInput(interactionSource) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val first = event.changes.firstOrNull()
                    if (first != null && first.pressed) {
                        touchPoint = first.position
                    }
                }
            }
        }
        .drawWithContent {
            drawContent()
            if (glowAlpha > 0.005f && size.width > 1f && size.height > 1f) {
                val center = if (touchPoint != Offset.Unspecified) {
                    touchPoint
                } else {
                    Offset(size.width * 0.5f, size.height * 0.5f)
                }
                val glowRadius = min(min(size.width, size.height) * 0.85f, 92.dp.toPx()).coerceAtLeast(48f)
                val clip = shape.toClipPath(size, layoutDirection, density)
                val shader = LiquidShaderCache.pressGlow()
                clipPath(clip) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                        applyPressGlowUniforms(
                            shader = shader,
                            touch = center,
                            glow = glowAlpha,
                            radius = glowRadius,
                            color = resolvedGlowColor,
                        )
                        drawRect(brush = ShaderBrush(shader))
                    } else {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    resolvedGlowColor.copy(alpha = resolvedGlowColor.alpha * glowAlpha),
                                    Color.Transparent,
                                ),
                                center = center,
                                radius = glowRadius,
                            ),
                            radius = glowRadius,
                            center = center,
                        )
                    }
                }
            }
        }
}

/** 无共享氛围背板时的独立晶莹玻璃回退（用于独立弹窗、预览或单元测试）。 */
private fun Modifier.liquidGlassStandaloneFallback(
    shape: Shape,
    containerColor: Color,
    spec: LiquidGlassSpec,
    cornerRadius: Dp?,
): Modifier = composed {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val clear = LocalGlassMaterialMode.current == GlassMaterialMode.CLEAR
    val density = LocalDensity.current
    val baseAlpha = if (dark) spec.darkTintAlpha else spec.lightTintAlpha
    val tintAlpha = if (clear) baseAlpha * 0.62f else baseAlpha
    val glassFill = containerColor.copy(alpha = min(containerColor.alpha, tintAlpha))
    val topLeftSheen = Color.White.copy(alpha = if (dark) 0.14f else 0.52f)
    val midClear = Color.White.copy(alpha = if (dark) 0.02f else 0.06f)
    val bottomChromatic = scheme.primary.copy(alpha = if (dark) 0.10f else 0.065f)
    val outerHaloColor = Color.Black.copy(alpha = if (dark) 0.26f else 0.065f)
    val specularColor = Color.White.copy(
        alpha = if (dark) spec.specularAlphaDark else spec.specularAlphaLight,
    )
    val borderWidthPx = with(density) { spec.specularBorderWidth.toPx() }
    val explicitCornerPx = cornerRadius?.let { with(density) { it.toPx() } }

    this.drawBehind {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@drawBehind
        val outline = shape.createOutline(size, layoutDirection, density)
        val radiusPx = resolveCornerRadiusPx(shape, size, explicitCornerPx, density)
        val clip = outline.toClipPath()
        clipPath(clip) {
            drawRect(color = glassFill)
            drawRect(
                brush = Brush.linearGradient(
                    0f to topLeftSheen,
                    0.34f to midClear,
                    0.72f to Color.Transparent,
                    1f to bottomChromatic,
                    start = Offset.Zero,
                    end = Offset(w, h),
                ),
            )
            drawSpecularRim(
                outline = outline,
                size = size,
                cornerRadiusPx = radiusPx,
                borderWidthPx = borderWidthPx,
                specularColor = specularColor,
                outerHaloColor = outerHaloColor,
                specularShader = LiquidShaderCache.cardSpecular(),
                isDark = dark,
            )
        }
    }
}

private fun resolveSemanticGlassTint(
    tintColor: Color?,
    isDark: Boolean,
    isClear: Boolean,
): Color {
    if (tintColor == null || tintColor.alpha <= 0.01f) return Color.Transparent
    // 检测是否为彩色语义底色（如错误卡 errorContainer、主色卡 primaryContainer、课程英雄卡）
    val maxC = maxOf(tintColor.red, tintColor.green, tintColor.blue)
    val minC = minOf(tintColor.red, tintColor.green, tintColor.blue)
    val chroma = maxC - minC
    val overlayAlpha = when {
        chroma >= 0.06f -> if (isClear) 0.28f else if (isDark) 0.44f else 0.42f
        else -> if (isClear) 0.04f else 0.08f
    }
    return tintColor.copy(alpha = (tintColor.alpha * overlayAlpha).coerceIn(0f, 0.72f))
}

/** 节点级 RenderEffect 几何缓存：滚动或重绘时尺寸与材质配方不变则直接复用，零主线程分配。 */
private class CachedGlassEffectHolder {
    private var lastW = -1f
    private var lastH = -1f
    private var lastR0 = -1f
    private var lastR1 = -1f
    private var lastR2 = -1f
    private var lastR3 = -1f
    private var lastBlur = -1f
    private var lastDark = false
    private var lastRecipe: GlasmioMaterialRecipe? = null
    private var lastTintArgb = 0
    private var cached: androidx.compose.ui.graphics.RenderEffect? = null

    fun obtain(
        width: Float,
        height: Float,
        cornerRadii: FloatArray,
        densityPx: Float,
        blurPx: Float,
        refractionHeightPx: Float,
        refractionAmountPx: Float,
        outerHeightPx: Float,
        outerAmountPx: Float,
        depthEffect: Float,
        chromaticAberration: Float,
        isDark: Boolean,
        recipe: GlasmioMaterialRecipe,
        semanticTint: Color,
        materialShader: RuntimeShader?,
    ): androidx.compose.ui.graphics.RenderEffect? {
        val tintArgb = semanticTint.toArgb()
        val same = cached != null &&
            abs(lastW - width) < 0.5f &&
            abs(lastH - height) < 0.5f &&
            abs(lastR0 - cornerRadii[0]) < 0.5f &&
            abs(lastR1 - cornerRadii[1]) < 0.5f &&
            abs(lastR2 - cornerRadii[2]) < 0.5f &&
            abs(lastR3 - cornerRadii[3]) < 0.5f &&
            abs(lastBlur - blurPx) < 0.25f &&
            lastDark == isDark &&
            lastRecipe == recipe &&
            lastTintArgb == tintArgb
        if (same) return cached

        val built = buildGlasmioRenderEffect(
            width = width,
            height = height,
            cornerRadii = cornerRadii,
            densityPx = densityPx,
            blurPx = blurPx,
            refractionHeightPx = refractionHeightPx,
            refractionAmountPx = refractionAmountPx,
            outerHeightPx = outerHeightPx,
            outerAmountPx = outerAmountPx,
            depthEffect = depthEffect,
            chromaticAberration = chromaticAberration,
            isDark = isDark,
            recipe = recipe,
            semanticTint = semanticTint,
            materialShader = materialShader,
        )
        lastW = width
        lastH = height
        lastR0 = cornerRadii[0]
        lastR1 = cornerRadii[1]
        lastR2 = cornerRadii[2]
        lastR3 = cornerRadii[3]
        lastBlur = blurPx
        lastDark = isDark
        lastRecipe = recipe
        lastTintArgb = tintArgb
        cached = built
        return built
    }
}

private fun buildGlasmioRenderEffect(
    width: Float,
    height: Float,
    cornerRadii: FloatArray,
    densityPx: Float,
    blurPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    outerHeightPx: Float,
    outerAmountPx: Float,
    depthEffect: Float,
    chromaticAberration: Float,
    isDark: Boolean,
    recipe: GlasmioMaterialRecipe,
    semanticTint: Color,
    materialShader: RuntimeShader?,
): androidx.compose.ui.graphics.RenderEffect? {
    val blurEffect = if (blurPx > 0.5f) {
        AndroidRenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            Shader.TileMode.CLAMP,
        )
    } else {
        null
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && materialShader != null) {
        return runCatching {
            applyGlasmioMaterialUniforms(
                shader = materialShader,
                width = width,
                height = height,
                cornerRadii = cornerRadii,
                densityPx = densityPx,
                refractionHeightPx = refractionHeightPx,
                refractionAmountPx = refractionAmountPx,
                outerHeightPx = outerHeightPx,
                outerAmountPx = outerAmountPx,
                depthEffect = depthEffect,
                chromaticAberration = chromaticAberration,
                isDark = isDark,
                recipe = recipe,
                semanticTint = semanticTint,
            )
            val opticalEffect = AndroidRenderEffect.createRuntimeShaderEffect(materialShader, "content")
            val chained = if (blurEffect != null) {
                AndroidRenderEffect.createChainEffect(opticalEffect, blurEffect)
            } else {
                opticalEffect
            }
            chained.asComposeRenderEffect()
        }.getOrElse {
            blurEffect?.asComposeRenderEffect()
        }
    }
    return blurEffect?.asComposeRenderEffect()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun applyGlasmioMaterialUniforms(
    shader: RuntimeShader,
    width: Float,
    height: Float,
    cornerRadii: FloatArray,
    densityPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    outerHeightPx: Float,
    outerAmountPx: Float,
    depthEffect: Float,
    chromaticAberration: Float,
    isDark: Boolean,
    recipe: GlasmioMaterialRecipe,
    semanticTint: Color,
) {
    val maxR = min(width, height) * 0.5f
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform(
        "cornerRadii",
        cornerRadii[0].coerceIn(0f, maxR),
        cornerRadii[1].coerceIn(0f, maxR),
        cornerRadii[2].coerceIn(0f, maxR),
        cornerRadii[3].coerceIn(0f, maxR),
    )
    shader.setFloatUniform("density", densityPx.coerceAtLeast(1f))
    shader.setFloatUniform("refractionHeight", refractionHeightPx.coerceAtLeast(0f))
    shader.setFloatUniform("refractionAmount", refractionAmountPx.coerceAtLeast(0f))
    shader.setFloatUniform("outerHeight", outerHeightPx.coerceAtLeast(0f))
    shader.setFloatUniform("outerAmount", outerAmountPx.coerceAtLeast(0f))
    shader.setFloatUniform("outerOpacity", recipe.outerRefractionOpacity)
    shader.setFloatUniform("depthEffect", depthEffect.coerceIn(0f, 1f))
    shader.setFloatUniform("chromaticAberration", chromaticAberration.coerceIn(0f, 1f))
    shader.setFloatUniform("faceParams", recipe.saturation, recipe.black, recipe.white, recipe.faceFillAlpha)
    shader.setFloatUniform("luminanceRollOff", recipe.luminanceRollOff)
    shader.setFloatUniform("isDark", if (isDark) 1f else 0f)
    shader.setFloatUniform("isClear", if (recipe.isClear) 1f else 0f)
    shader.setFloatUniform(
        "tintOverlay",
        semanticTint.red,
        semanticTint.green,
        semanticTint.blue,
        semanticTint.alpha,
    )
}

private fun DrawScope.drawSpecularRim(
    outline: Outline,
    size: Size,
    cornerRadiusPx: Float,
    borderWidthPx: Float,
    specularColor: Color,
    outerHaloColor: Color,
    specularShader: RuntimeShader?,
    isDark: Boolean,
) {
    if (size.width <= 1f || size.height <= 1f) return
    drawOutlineStroke(
        outline = outline,
        widthPx = (borderWidthPx + 0.6.dp.toPx()) * 2f,
        color = outerHaloColor,
    )

    val rimBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && specularShader != null) {
        val radii = extractCornerRadii(outline, size, cornerRadiusPx)
        applySpecularUniforms(
            shader = specularShader,
            width = size.width,
            height = size.height,
            cornerRadii = radii,
            color = specularColor,
            angleRad = -0.82f,
            falloff = if (isDark) 1.55f else 1.38f,
        )
        ShaderBrush(specularShader)
    } else {
        Brush.linearGradient(
            0f to specularColor,
            0.28f to specularColor.copy(alpha = specularColor.alpha * 0.34f),
            0.66f to specularColor.copy(alpha = specularColor.alpha * 0.16f),
            1f to specularColor.copy(alpha = specularColor.alpha * 0.58f),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
    }
    drawOutlineStroke(
        outline = outline,
        widthPx = borderWidthPx * 2f,
        brush = rimBrush,
    )
}

private fun DrawScope.drawOutlineStroke(
    outline: Outline,
    widthPx: Float,
    brush: Brush,
) {
    when (outline) {
        is Outline.Rectangle -> drawRect(
            brush = brush,
            topLeft = outline.rect.topLeft,
            size = outline.rect.size,
            style = Stroke(width = widthPx),
        )
        is Outline.Rounded -> drawPath(
            path = Path().apply { addRoundRect(outline.roundRect) },
            brush = brush,
            style = Stroke(width = widthPx),
        )
        is Outline.Generic -> drawPath(
            path = outline.path,
            brush = brush,
            style = Stroke(width = widthPx),
        )
    }
}

private fun DrawScope.drawOutlineStroke(
    outline: Outline,
    widthPx: Float,
    color: Color,
) {
    when (outline) {
        is Outline.Rectangle -> drawRect(
            color = color,
            topLeft = outline.rect.topLeft,
            size = outline.rect.size,
            style = Stroke(width = widthPx),
        )
        is Outline.Rounded -> drawPath(
            path = Path().apply { addRoundRect(outline.roundRect) },
            color = color,
            style = Stroke(width = widthPx),
        )
        is Outline.Generic -> drawPath(
            path = outline.path,
            color = color,
            style = Stroke(width = widthPx),
        )
    }
}

private fun extractCornerRadii(outline: Outline, size: Size, fallbackPx: Float): FloatArray {
    val maxR = min(size.width, size.height) * 0.5f
    return when (outline) {
        is Outline.Rounded -> {
            val rr = outline.roundRect
            floatArrayOf(
                rr.topLeftCornerRadius.x.coerceIn(0f, maxR),
                rr.topRightCornerRadius.x.coerceIn(0f, maxR),
                rr.bottomRightCornerRadius.x.coerceIn(0f, maxR),
                rr.bottomLeftCornerRadius.x.coerceIn(0f, maxR),
            )
        }
        else -> {
            val r = fallbackPx.coerceIn(0f, maxR)
            floatArrayOf(r, r, r, r)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun applySpecularUniforms(
    shader: RuntimeShader,
    width: Float,
    height: Float,
    cornerRadii: FloatArray,
    color: Color,
    angleRad: Float,
    falloff: Float,
) {
    val maxR = min(width, height) * 0.5f
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform(
        "cornerRadii",
        cornerRadii[0].coerceIn(0f, maxR),
        cornerRadii[1].coerceIn(0f, maxR),
        cornerRadii[2].coerceIn(0f, maxR),
        cornerRadii[3].coerceIn(0f, maxR),
    )
    shader.setColorUniform("color", color.toArgb())
    shader.setFloatUniform("angle", angleRad)
    shader.setFloatUniform("falloff", falloff)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun applyPressGlowUniforms(
    shader: RuntimeShader,
    touch: Offset,
    glow: Float,
    radius: Float,
    color: Color,
) {
    shader.setFloatUniform("uTouch", touch.x, touch.y)
    shader.setFloatUniform("uGlow", glow)
    shader.setFloatUniform("uGlowR", radius)
    shader.setColorUniform("uGlowColor", color.toArgb())
}

internal fun resolveCornerRadiusPx(
    shape: Shape,
    size: Size,
    explicitCornerPx: Float?,
    density: Density = Density(1f),
): Float {
    val maxR = min(size.width, size.height) * 0.5f
    if (explicitCornerPx != null) return explicitCornerPx.coerceIn(0f, maxR)
    return when (shape) {
        CircleShape -> maxR
        is RoundedCornerShape -> shape.topStart.toPx(size, density)
            .takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(0f, maxR)
            ?: (maxR * 0.5f)
        else -> 0f
    }
}

private fun Outline.toClipPath(): Path = Path().apply {
    when (this@toClipPath) {
        is Outline.Rectangle -> addRect(rect)
        is Outline.Rounded -> addRoundRect(roundRect)
        is Outline.Generic -> addPath(path)
    }
}

private fun Shape.toClipPath(
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
): Path = createOutline(size, layoutDirection, density).toClipPath()

/**
 * Glasmio iOS 27 QuartzCore 统一光学液态玻璃 AGSL 着色器（API 33+）。
 *
 * 完整移植自 NEORUAA/Glasmio（Apache-2.0）：
 * - `GlassSdf.kt`: iOS 27 `supercircle_sdf` 连续超椭圆距离场与边界/椭圆混合法线；
 * - `NativeGlassRefraction.kt` & `Lens.kt`: 双射线光学位移 `nativeGlassDisplacement` + 7 段光谱色散 `nativeGlassAberrate`；
 * - `NavigationMaterialRenderer.kt`: QuartzCore Max-Luma 亮度衰减 + 0.3 色度补偿 + Face 矩阵；
 * - `NativeGlassEdges.kt` & `NativeVibrantColorMatrix.kt`: 背板自适应定向高光边（RegularHighlight / ClearHighlight 矩阵直接作用于采样背板）+ 底部高斯环。
 */
internal const val GLASMIO_MATERIAL_AGSL = """
uniform shader content;
uniform float2 size;
uniform float4 cornerRadii;
uniform float density;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float outerHeight;
uniform float outerAmount;
uniform float outerOpacity;
uniform float depthEffect;
uniform float chromaticAberration;
uniform float4 faceParams;
uniform float luminanceRollOff;
uniform float isDark;
uniform float isClear;
uniform float4 tintOverlay;

float2 safeNormal(float2 v) {
    return v / max(length(v), 0.000001);
}

float radiusAt(float2 p) {
    return p.y < size.y * 0.5
        ? (p.x < size.x * 0.5 ? cornerRadii.x : cornerRadii.y)
        : (p.x < size.x * 0.5 ? cornerRadii.w : cornerRadii.z);
}

// Glasmio / iOS 27 AIR supercircle_sdf + boundary/oval normal blend
float3 glasmioRoundedField(float2 p, float normalMix) {
    float2 halfExtent = size * 0.5;
    float2 point = p - halfExtent;
    float radius = radiusAt(p);
    if (radius <= 0.001) {
        float2 edge = abs(point) - halfExtent;
        float2 signs = float2(point.x < 0.0 ? -1.0 : 1.0, point.y < 0.0 ? -1.0 : 1.0);
        float2 normal = signs * (edge.x > edge.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
        float2 oval = safeNormal(float2(point.x, point.y * halfExtent.x / max(halfExtent.y, 0.001)));
        return float3(max(edge.x, edge.y), safeNormal(mix(normal, oval, normalMix)));
    }
    float expandedRadius = radius * 1.5286649465560913;
    float2 curvature = clamp(2.8915570351735034 -
        1.4457785175867517 * (halfExtent * 2.0) / expandedRadius, 0.0, 1.0);
    float baseRadius = mix(expandedRadius, radius, max(curvature.x, curvature.y));
    float2 edge = abs(point) - halfExtent;
    float2 circle = edge + baseRadius;
    float interior = min(max(circle.x, circle.y), 0.0);
    float2 z = max((edge + expandedRadius) / expandedRadius, 0.0);
    float largest = max(z.x, z.y);
    float t = largest > 0.0 ? clamp(min(z.x, z.y) / largest, 0.0, 1.0) : 0.0;
    float d = length(z);
    float polynomial = ((((-0.926054 * t + 3.15601) * t - 3.64122) * t +
        1.26803) * t + 0.268531) * t * t;
    float raw = d + 1.0 - 1.0 / max(1.0 - polynomial * clamp(d, 0.0, 1.0), 0.0001);
    float alternate = 0.3458344340324402 +
        0.6541655659675598 * length(max(1.5286649465560913 * z - 0.528665, 0.0));
    float weight = clamp((z.y > z.x ? 1.0 : -1.0) * (t - 1.0) + 0.5, 0.0, 1.0);
    float corrected = mix(mix(raw, alternate, curvature.x), mix(raw, alternate, curvature.y), weight);
    float distance = interior + expandedRadius * (corrected - 1.0);

    float2 positiveNormal = safeNormal(max(circle, 0.0));
    if (positiveNormal.x + positiveNormal.y <= 0.0) {
        positiveNormal = circle.x > circle.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
    }
    float2 normal = positiveNormal * float2(point.x < 0.0 ? -1.0 : 1.0, point.y < 0.0 ? -1.0 : 1.0);
    float2 oval = safeNormal(float2(point.x, point.y * halfExtent.x / max(halfExtent.y, 0.001)));
    normal = safeNormal(mix(normal, oval, normalMix));
    return float3(distance, normal);
}

float nativeGlassDisplacement(float signedDistance, float inverseHeight, float signedAmount) {
    float u = clamp(-signedDistance * inverseHeight, 0.0, 1.0);
    return signedAmount * (1.0 - clamp(sqrt(max(0.0, u * (2.0 - u))), 0.0, 1.0));
}

float nativeGlassRefractionWeight(float signedDistance, float threshold0, float threshold1, float opacity) {
    float width = threshold1 - threshold0;
    float progress = width != 0.0 ? clamp((signedDistance - threshold0) / width, 0.0, 1.0)
        : step(threshold1, signedDistance);
    return opacity * progress;
}

half4 sampleClamped(float2 p) {
    return content.eval(clamp(p, float2(0.5), max(float2(0.5), size - float2(0.5))));
}

float3 straightRgb(half4 c) {
    return float3(c.rgb) / max(float(c.a), 0.0001);
}

half4 nativeGlassAberrate(float2 coord, float2 delta) {
    float3 acc = float3(0.0);
    float alpha = 0.0;
    for (int band = 0; band < 7; ++band) {
        float offset = (3.0 - float(band)) * (1.0 / 3.0);
        half4 sc = sampleClamped(coord + delta * offset);
        float3 s = straightRgb(sc);
        float rw = max(1.0 - float(band) * (1.0 / 3.0), 0.0) * 0.5;
        float gw = max(1.0 - abs(float(band) - 3.0) * (1.0 / 3.0), 0.0) * (1.0 / 3.0);
        float bw = max(1.0 - float(6 - band) * (1.0 / 3.0), 0.0) * 0.5;
        acc += float3(s.r * rw, s.g * gw, s.b * bw);
        alpha += float(sc.a);
    }
    alpha /= 7.0;
    return half4(acc * alpha, alpha);
}

float nativeGaussianTail(float value) {
    float x = clamp(value, -2.0, 2.0);
    float q = x * x;
    return (((0.00295448 * q - 0.03445430) * q + 0.168213) * q - 0.560546) * x + 0.5;
}

float nativeHighlightAngular(float alignment, float threshold) {
    return clamp((alignment - threshold) / max(1.0 - threshold, 0.0001), 0.0, 1.0);
}

float nativeHighlightBias(float cov, float bias) {
    return cov / max(1.0 + bias * (1.0 - cov), 0.0001);
}

// Glasmio NativeVibrantColorMatrix: RegularHighlight & ClearHighlight applied to sampled backdrop
float3 applyVibrantHighlight(float3 color, float mask, float clearFlag) {
    if (mask <= 0.0005) return color;
    float3 reg = float3(
        dot(float3(1.1202, -0.1894, -0.0190), color) + 0.1471,
        dot(float3(-0.0563, 0.9871, -0.0191), color) + 0.1471,
        dot(float3(-0.0563, -0.1893, 1.1574), color) + 0.1471
    );
    float3 clr = float3(
        dot(float3(1.3192, -0.0478, -0.0047), color) + 0.2000,
        dot(float3(-0.0142, 1.2856, -0.0048), color) + 0.2000,
        dot(float3(-0.0142, -0.0476, 1.3285), color) + 0.2000
    );
    float3 vibrant = clamp(mix(reg, clr, clearFlag), float3(0.0), float3(1.2));
    return mix(color, vibrant, clamp(mask, 0.0, 1.0));
}

half4 main(float2 coord) {
    float3 field = glasmioRoundedField(coord, depthEffect * 0.5);
    float sd = field.x;
    float2 normal = field.yz;

    // 1. Dual-ray optical refraction + optional 7-band chromatic dispersion near edges
    half4 sampled;
    float maxH = max(refractionHeight, outerHeight);
    if (sd <= 0.0 && maxH > 0.5 && -sd < maxH) {
        float innerDist = refractionHeight > 0.5
            ? nativeGlassDisplacement(sd, 1.0 / refractionHeight, -refractionAmount)
            : 0.0;
        float2 disp = normal * innerDist;
        if (chromaticAberration > 0.01 && refractionAmount > 0.5) {
            float2 halfExtent = max(size * 0.5, float2(1.0));
            float2 rel = coord - halfExtent;
            float crossTerm = clamp((rel.x * rel.y) / max(halfExtent.x * halfExtent.y, 1.0), -1.0, 1.0);
            float2 chromaDelta = disp * (crossTerm * chromaticAberration);
            sampled = nativeGlassAberrate(coord + disp, chromaDelta);
        } else {
            sampled = sampleClamped(coord + disp);
        }
        if (outerHeight > 0.5 && outerAmount > 0.5 && outerOpacity > 0.001) {
            float outerDist = nativeGlassDisplacement(sd, 1.0 / outerHeight, outerAmount);
            half4 outerSample = sampleClamped(coord + normal * outerDist);
            float wOuter = nativeGlassRefractionWeight(sd, -max(density * 1.4, 1.5), 0.0, outerOpacity);
            sampled = mix(sampled, outerSample, half(wOuter));
        }
    } else {
        sampled = sampleClamped(coord);
    }

    // 2. QuartzCore Max-Luma attenuation + chroma boost + face matrix
    float3 color = straightRgb(sampled);
    float lum = dot(color, float3(0.2126, 0.7152, 0.0722));
    if (luminanceRollOff > 0.001) {
        float gain = clamp(1.0 - lum * luminanceRollOff, 0.0, 1.0);
        color = mix(float3(lum * gain), color * gain, 1.0 + 0.3 * (1.0 - gain));
        lum = dot(color, float3(0.2126, 0.7152, 0.0722));
    }
    float sat = faceParams.x;
    float black = faceParams.y;
    float white = faceParams.z;
    float faceFillA = faceParams.w;
    color = (lum * (white - black) + black) + (color - lum) * sat;
    if (faceFillA > 0.001) {
        color = mix(color, float3(1.0), faceFillA);
    }
    if (tintOverlay.a > 0.001) {
        color = mix(color, tintOverlay.rgb, tintOverlay.a);
    }

    // 3. Glasmio downward-shifted Gaussian ambient ring (Regular mode depth cue)
    if (isClear < 0.5 && sd <= 0.0) {
        float shiftedD = glasmioRoundedField(coord - float2(0.0, 6.0 * density), 0.0).x;
        float ga = shiftedD / (5.0 * density) * 0.70710678;
        float gb = (shiftedD + 4.0 * density) / (5.0 * density) * 0.70710678;
        float ring = clamp(nativeGaussianTail(ga) - nativeGaussianTail(gb), 0.0, 1.0) * 0.055 * (1.0 - isClear);
        color *= (1.0 - ring);
    }

    // 4. Backdrop-relative directional specular edge rim (key light top-left + bounce bottom-right)
    float rimThickness = max(1.15 * density, 1.5);
    float rimMask = clamp(1.0 - (-sd / rimThickness), 0.0, 1.0) * step(sd, 0.5);
    if (rimMask > 0.001) {
        float2 keyDir = float2(-0.68, -0.73);
        float align = dot(normal, keyDir);
        float thresh = mix(cos(mix(1.75, 1.31, isDark)), cos(1.31), isClear);
        float key = rimMask * nativeHighlightAngular(align, thresh);
        float fill = rimMask * nativeHighlightAngular(-align, thresh) * 0.68;
        float rimHighlight = nativeHighlightBias(key, 0.5) + nativeHighlightBias(fill, 0.5);
        color = applyVibrantHighlight(color, rimHighlight * (isDark > 0.5 ? 0.85 : 1.0), isClear);
        // Subtle crisp optical crown on the outermost 1px lip
        float lip = clamp(1.0 - (-sd / max(0.85 * density, 1.0)), 0.0, 1.0);
        float lipGlow = lip * (0.14 + 0.44 * max(align, 0.0) + 0.18 * max(-align, 0.0));
        color += float3(lipGlow * (isDark > 0.5 ? 0.52 : 0.72));
    }

    // 5. Gentle upper bevel sheen inside top ~16dp for physical glass thickness
    float topDepth = min(size.y * 0.20, 16.0 * density);
    if (coord.y < topDepth) {
        float topT = 1.0 - clamp(coord.y / max(topDepth, 1.0), 0.0, 1.0);
        color += float3(topT * topT * (isDark > 0.5 ? 0.07 : 0.14));
    }

    return half4(clamp(color, 0.0, 1.0), 1.0);
}
"""

/** 兼容引用别名：指向升级后的 Glasmio 统一光学材质着色器。 */
internal const val LIQUID_LENS_AGSL = GLASMIO_MATERIAL_AGSL

/** AGSL 定向圆角镜面高光描边着色器（用于无背板独立浮层与 Hero 插画外框高光，API 33+）。 */
internal const val SPECULAR_BORDER_AGSL = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        return coord.y <= 0.0 ? radii.y : radii.z;
    } else {
        return coord.y <= 0.0 ? radii.x : radii.w;
    }
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x > 0.0 || cornerCoord.y > 0.0) {
        float2 m = max(cornerCoord, 0.0);
        float len = max(length(m), 1e-4);
        return sign(coord) * (m / len);
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 lightDir = float2(cos(angle), sin(angle));
    float d = dot(grad, lightDir);
    float primary = pow(max(d, 0.0), falloff);
    float bounce = pow(max(-d, 0.0), falloff * 1.35) * 0.42;
    float ambient = 0.16;
    float intensity = clamp(primary + bounce + ambient, 0.0, 1.0);
    return half4(color.rgb * (color.a * intensity), color.a * intensity);
}
"""

/**
 * Glasmio PressHighlight 风格跟手按压柔光着色器（API 33+）：
 * 使用 Glasmio 8 点 Gauss-Legendre 径向高光多项式 + 全卡轻漫射 + ±0.5/255 抖动去色带。
 */
internal const val PRESS_GLOW_AGSL = """
uniform float2 uTouch;
uniform float uGlow;
uniform float uGlowR;
layout(color) uniform half4 uGlowColor;

float glasmioPressShadow(float2 fc) {
    float normalizedDistance = length(fc - uTouch) / max(uGlowR, 1.0);
    float x = min(normalizedDistance, 5.0);
    float z = x * x;
    float integral = 3.32834397e-16;
    integral = integral * z + 9.64113704e-14;
    integral = integral * z + 2.17530282e-11;
    integral = integral * z + 3.68878572e-9;
    integral = integral * z + 4.48217776e-7;
    integral = integral * z + 0.0000364921361;
    integral = integral * z + 0.00179845968;
    integral = integral * z + 0.0451020040;
    integral = integral * z + 0.393469334;
    return clamp(exp(-0.5 * z) * integral, 0.0, 1.0);
}

half4 main(float2 fc) {
    float4 gc = float4(uGlowColor);
    float spot = glasmioPressShadow(fc) * 2.15;
    float wash = 0.14;
    float body = (spot + wash) * uGlow * gc.a;
    if (body <= 0.001) return half4(0.0);
    float dither = (fract(sin(dot(fc, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
    float a = clamp(body + dither, 0.0, 1.0);
    return half4(gc.rgb * a, a);
}
"""
