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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 当前全局界面风格：默认简约 Miuix，切换后启用液态玻璃引擎。 */
val LocalVisualStyle = staticCompositionLocalOf { VisualStyle.MIUIX }

/** 判断当前是否处于液态玻璃风格。 */
val isLiquidGlass: Boolean
    @Composable get() = LocalVisualStyle.current == VisualStyle.LIQUID_GLASS

/**
 * 页面级 Scaffold 与 TopAppBar 的容器底色：
 * 简约 Miuix 下保持原有实底；液态玻璃下透明以透出根部柔彩氛围画布。
 */
@Composable
fun appScaffoldContainerColor(): Color =
    if (isLiquidGlass) Color.Transparent else MaterialTheme.colorScheme.background

/** 供浮层玻璃组件（悬浮胶囊底栏、经典玻璃底栏）实时采样的共享背板状态。 */
@Stable
class LiquidBackdropState(
    val layer: GraphicsLayer,
) {
    var hostPositionInRoot by mutableStateOf(Offset.Zero)
}

val LocalLiquidBackdropHost = compositionLocalOf<LiquidBackdropState?> { null }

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
 * 全局缓存 AGSL RuntimeShader，避免列表与卡片在首次进入页面时于主线程重复编译多个着色器。
 * 仅用于浮层底栏实时折射与当前被手指按压的跟手柔光。
 */
private object LiquidShaderCache {
    @Volatile
    private var dockLens: RuntimeShader? = null

    @Volatile
    private var pillLens: RuntimeShader? = null

    @Volatile
    private var classicLens: RuntimeShader? = null

    @Volatile
    private var dockSpecular: RuntimeShader? = null

    @Volatile
    private var pressGlow: RuntimeShader? = null

    fun lensFor(spec: LiquidGlassSpec): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return when (spec) {
            LiquidGlassPresets.DockLensPill -> pillLens ?: compile(LIQUID_LENS_AGSL).also { pillLens = it }
            LiquidGlassPresets.ClassicBar -> classicLens ?: compile(LIQUID_LENS_AGSL).also { classicLens = it }
            else -> dockLens ?: compile(LIQUID_LENS_AGSL).also { dockLens = it }
        }
    }

    fun dockSpecular(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return dockSpecular ?: compile(SPECULAR_BORDER_AGSL).also { dockSpecular = it }
    }

    fun pressGlow(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return pressGlow ?: compile(PRESS_GLOW_AGSL).also { pressGlow = it }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun compile(source: String): RuntimeShader? =
        runCatching { RuntimeShader(source) }.getOrNull()
}

/** 液态玻璃光学参数：统一描述模糊半径、边缘折射、微色散与定向高光强度。 */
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
)

object LiquidGlassPresets {
    /** 悬浮胶囊底栏：强通透、清晰边缘折射与克制的 7 段微色散。 */
    val FloatingDock = LiquidGlassSpec(
        blurRadius = 18.dp,
        refractionHeight = 16.dp,
        refractionAmount = 14.dp,
        depthEffect = 0.24f,
        chromaticAberration = 0.26f,
        lightTintAlpha = 0.44f,
        darkTintAlpha = 0.42f,
        specularAlphaLight = 0.85f,
        specularAlphaDark = 0.36f,
        specularBorderWidth = 1.15.dp,
    )

    /** 悬浮底栏内部的液态指示胶囊：更晶莹、凸面透镜折射感更强。 */
    val DockLensPill = LiquidGlassSpec(
        blurRadius = 8.dp,
        refractionHeight = 14.dp,
        refractionAmount = 18.dp,
        depthEffect = 0.35f,
        chromaticAberration = 0.34f,
        lightTintAlpha = 0.28f,
        darkTintAlpha = 0.24f,
        specularAlphaLight = 0.90f,
        specularAlphaDark = 0.44f,
        specularBorderWidth = 1.dp,
    )

    /** 经典贴底玻璃底栏：柔和磨砂背板 + 轻微顶部镜面折光。 */
    val ClassicBar = LiquidGlassSpec(
        blurRadius = 20.dp,
        refractionHeight = 10.dp,
        refractionAmount = 8.dp,
        depthEffect = 0.12f,
        chromaticAberration = 0.14f,
        lightTintAlpha = 0.56f,
        darkTintAlpha = 0.54f,
        specularAlphaLight = 0.72f,
        specularAlphaDark = 0.28f,
        specularBorderWidth = 0.8.dp,
    )

    /** 列表卡片：兼顾 120Hz 满帧滑动与立体通透高光边。 */
    val GlassCard = LiquidGlassSpec(
        blurRadius = 0.dp,
        refractionHeight = 0.dp,
        refractionAmount = 0.dp,
        depthEffect = 0f,
        chromaticAberration = 0f,
        lightTintAlpha = 0.76f,
        darkTintAlpha = 0.64f,
        specularAlphaLight = 0.88f,
        specularAlphaDark = 0.30f,
        specularBorderWidth = 1.dp,
    )

    /** 次要按钮与输入框：略高通透度 + 利落镜面边。 */
    val GlassControl = LiquidGlassSpec(
        blurRadius = 0.dp,
        refractionHeight = 0.dp,
        refractionAmount = 0.dp,
        depthEffect = 0f,
        chromaticAberration = 0f,
        lightTintAlpha = 0.72f,
        darkTintAlpha = 0.58f,
        specularAlphaLight = 0.82f,
        specularAlphaDark = 0.26f,
        specularBorderWidth = 0.9.dp,
    )
}

/**
 * 液态玻璃柔彩氛围画布：根据当前主题主色、强调色与深浅模式绘制柔和光斑，
 * 让上层的半透明玻璃卡片和实时折射底栏呈现通透层次；[animate] 为 false 或开启减弱动态效果时保持静止零动画开销。
 */
@Composable
fun LiquidGlassAmbientCanvas(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val reduceMotion = rememberReduceMotion()
    val phase = if (!animate || reduceMotion) {
        0f
    } else {
        val infinite = rememberInfiniteTransition(label = "liquid_ambient")
        val animated by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "liquid_ambient_phase",
        )
        animated
    }

    val baseBg = scheme.background
    val orbPrimary = scheme.primary.copy(alpha = if (dark) 0.26f else 0.16f)
    val orbSecondary = scheme.tertiary.copy(alpha = if (dark) 0.18f else 0.11f)
    val orbAccent = scheme.primaryContainer.copy(alpha = if (dark) 0.28f else 0.42f)

    Canvas(modifier = modifier) {
        drawRect(color = baseBg)
        val w = size.width
        val h = size.height
        val driftX = sin(phase) * w * 0.045f
        val driftY = cos(phase) * h * 0.03f

        // 左上主题光晕
        val c1 = Offset(w * 0.16f + driftX, h * 0.10f + driftY)
        val r1 = maxOf(w, h) * 0.62f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orbPrimary, Color.Transparent),
                center = c1,
                radius = r1,
            ),
            radius = r1,
            center = c1,
        )

        // 右中辅助光晕
        val c2 = Offset(w * 0.88f - driftX * 0.8f, h * 0.42f - driftY)
        val r2 = maxOf(w, h) * 0.55f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orbSecondary, Color.Transparent),
                center = c2,
                radius = r2,
            ),
            radius = r2,
            center = c2,
        )

        // 底部承托悬浮底栏的柔光池
        val c3 = Offset(w * 0.44f + driftX * 0.5f, h * 0.90f + driftY * 0.6f)
        val r3 = maxOf(w, h) * 0.52f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orbAccent, Color.Transparent),
                center = c3,
                radius = r3,
            ),
            radius = r3,
            center = c3,
        )
    }
}

/**
 * 实时背板采样 + 真模糊 + Android 13+ AGSL 边缘折射与 7 段微色散。
 * 专用于浮层玻璃组件（悬浮胶囊底栏、选中透镜胶囊、经典玻璃底栏），兼顾真实液态玻璃质感与 120fps。
 */
fun Modifier.liquidGlassBackdrop(
    shape: Shape,
    spec: LiquidGlassSpec = LiquidGlassPresets.FloatingDock,
    tintColor: Color? = null,
    cornerRadius: Dp? = null,
): Modifier = composed {
    val backdrop = LocalLiquidBackdropHost.current
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val density = LocalDensity.current

    var elementPosition by remember { mutableStateOf(Offset.Zero) }
    val glassLayer = rememberGraphicsLayer()

    val resolvedTint = tintColor ?: if (dark) {
        scheme.surfaceContainerLow.copy(alpha = spec.darkTintAlpha)
    } else {
        Color.White.copy(alpha = spec.lightTintAlpha)
    }
    val topSheen = Color.White.copy(alpha = if (dark) 0.10f else 0.34f)
    val bottomSheen = Color.White.copy(alpha = if (dark) 0.02f else 0.06f)
    val specularColor = Color.White.copy(
        alpha = if (dark) spec.specularAlphaDark else spec.specularAlphaLight,
    )
    val borderWidthPx = with(density) { spec.specularBorderWidth.toPx() }
    val blurPx = with(density) { spec.blurRadius.toPx() }
    val refractionHeightPx = with(density) { spec.refractionHeight.toPx() }
    val refractionAmountPx = with(density) { spec.refractionAmount.toPx() }
    val explicitCornerPx = cornerRadius?.let { with(density) { it.toPx() } }

    this
        .onGloballyPositioned { coords ->
            elementPosition = coords.positionInRoot()
        }
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (w > 1f && h > 1f) {
                val radiusPx = resolveCornerRadiusPx(shape, size, explicitCornerPx)
                val outlinePath = shape.toClipPath(size, layoutDirection, density)

                clipPath(outlinePath) {
                    // 1. 实时背板采样 + RenderEffect 模糊 / AGSL 折射色散
                    if (backdrop != null && blurPx > 0.5f) {
                        val dx = elementPosition.x - backdrop.hostPositionInRoot.x
                        val dy = elementPosition.y - backdrop.hostPositionInRoot.y
                        glassLayer.renderEffect = buildBackdropRenderEffect(
                            width = w,
                            height = h,
                            cornerRadiusPx = radiusPx,
                            blurPx = blurPx,
                            refractionHeightPx = refractionHeightPx,
                            refractionAmountPx = refractionAmountPx,
                            depthEffect = spec.depthEffect,
                            chromaticAberration = spec.chromaticAberration,
                            lensShader = LiquidShaderCache.lensFor(spec),
                        )
                        glassLayer.record {
                            translate(left = -dx, top = -dy) {
                                drawLayer(backdrop.layer)
                            }
                        }
                        drawLayer(glassLayer)
                    }

                    // 2. 通透着色层 + 顶部漫反射微光
                    drawRect(color = resolvedTint)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to topSheen,
                            0.45f to Color.Transparent,
                            1f to bottomSheen,
                        ),
                    )
                }

                // 3. 定向玻璃镜面高光边
                drawSpecularRim(
                    size = size,
                    cornerRadiusPx = radiusPx,
                    borderWidthPx = borderWidthPx,
                    specularColor = specularColor,
                    specularShader = LiquidShaderCache.dockSpecular(),
                    isDark = dark,
                )
            }
            drawContent()
        }
}

/**
 * 轻量高性能液态玻璃表面（用于列表卡片、按钮、输入框）：
 * 零离屏模糊与零 AGSL 编译开销，通过半透明通透材质 + 顶部内反光 + 原生 Skia 镜面双层渐变边稳守 120fps。
 */
fun Modifier.liquidGlassSurface(
    shape: Shape,
    containerColor: Color,
    spec: LiquidGlassSpec = LiquidGlassPresets.GlassCard,
    cornerRadius: Dp? = null,
): Modifier = composed {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val density = LocalDensity.current
    val tintAlpha = if (dark) spec.darkTintAlpha else spec.lightTintAlpha
    val glassFill = containerColor.copy(alpha = min(containerColor.alpha, tintAlpha))
    val topHighlight = Color.White.copy(alpha = if (dark) 0.08f else 0.42f)
    val bottomTint = if (dark) Color.Black.copy(alpha = 0.08f) else scheme.primary.copy(alpha = 0.03f)
    val specularColor = Color.White.copy(
        alpha = if (dark) spec.specularAlphaDark else spec.specularAlphaLight,
    )
    val borderWidthPx = with(density) { spec.specularBorderWidth.toPx() }
    val explicitCornerPx = cornerRadius?.let { with(density) { it.toPx() } }

    this.drawBehind {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@drawBehind
        val radiusPx = resolveCornerRadiusPx(shape, size, explicitCornerPx)
        val clip = shape.toClipPath(size, layoutDirection, density)
        clipPath(clip) {
            drawRect(color = glassFill)
            drawRect(
                brush = Brush.verticalGradient(
                    0f to topHighlight,
                    0.38f to Color.Transparent,
                    1f to bottomTint,
                ),
            )
        }
        drawSpecularRim(
            size = size,
            cornerRadiusPx = radiusPx,
            borderWidthPx = borderWidthPx,
            specularColor = specularColor,
            specularShader = null,
            isDark = dark,
        )
    }
}

/**
 * 复刻轻乖（Mochi Compose `mochiPressGlow`）的手指跟手按压柔光：
 * 在 `PointerEventPass.Initial` 只读手指落点，绝不拦截点击与列表滑动；
 * Android 13+ 使用 AGSL 指数柔光 + 防色带抖动，Android 12 回退径向渐变柔光。
 */
fun Modifier.liquidPressGlow(
    interactionSource: MutableInteractionSource,
    shape: Shape = RoundedCornerShape(AppRadii.Card),
    glowColor: Color? = null,
): Modifier = composed {
    if (!isLiquidGlass || rememberReduceMotion()) return@composed this
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val density = LocalDensity.current
    val pressed by interactionSource.collectIsPressedAsState()
    var touchPoint by remember { mutableStateOf(Offset.Unspecified) }

    val glowAlpha by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = if (pressed) AppMotion.fastEffects() else AppMotion.defaultEffects(),
        label = "liquid_press_glow",
    )
    val resolvedGlowColor = glowColor ?: if (dark) {
        Color.White.copy(alpha = 0.24f)
    } else {
        scheme.primary.copy(alpha = 0.16f)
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
                val glowRadius = (maxOf(size.width, size.height) * 0.55f).coerceIn(72f, 360f)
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

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSpecularRim(
    size: Size,
    cornerRadiusPx: Float,
    borderWidthPx: Float,
    specularColor: Color,
    specularShader: RuntimeShader?,
    isDark: Boolean,
) {
    val inset = borderWidthPx * 0.5f
    val r = (cornerRadiusPx - inset).coerceAtLeast(0f)
    val rectSize = Size(
        width = (size.width - borderWidthPx).coerceAtLeast(0f),
        height = (size.height - borderWidthPx).coerceAtLeast(0f),
    )
    if (rectSize.width <= 0f || rectSize.height <= 0f) return

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && specularShader != null) {
        applySpecularUniforms(
            shader = specularShader,
            width = size.width,
            height = size.height,
            cornerRadiusPx = cornerRadiusPx,
            color = specularColor,
            angleRad = -0.82f, // 左上角主光 + 右下微弱回光
            falloff = if (isDark) 1.65f else 1.45f,
        )
        drawRoundRect(
            brush = ShaderBrush(specularShader),
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = borderWidthPx),
        )
    } else {
        // 零编译开销原生 Skia 镜面双层渐变高光边（左上主高光 + 右下微弱回光）
        val brush = Brush.linearGradient(
            0f to specularColor,
            0.28f to specularColor.copy(alpha = specularColor.alpha * 0.32f),
            0.66f to specularColor.copy(alpha = specularColor.alpha * 0.14f),
            1f to specularColor.copy(alpha = specularColor.alpha * 0.56f),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
        drawRoundRect(
            brush = brush,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = borderWidthPx),
        )
    }
}

private fun buildBackdropRenderEffect(
    width: Float,
    height: Float,
    cornerRadiusPx: Float,
    blurPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    depthEffect: Float,
    chromaticAberration: Float,
    lensShader: RuntimeShader?,
): androidx.compose.ui.graphics.RenderEffect? {
    val blurEffect = AndroidRenderEffect.createBlurEffect(
        blurPx,
        blurPx,
        Shader.TileMode.CLAMP,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        lensShader != null &&
        refractionHeightPx > 0.5f &&
        refractionAmountPx > 0.5f
    ) {
        return runCatching {
            applyLensUniforms(
                shader = lensShader,
                width = width,
                height = height,
                cornerRadiusPx = cornerRadiusPx,
                refractionHeightPx = refractionHeightPx,
                refractionAmountPx = refractionAmountPx,
                depthEffect = depthEffect,
                chromaticAberration = chromaticAberration,
            )
            val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(lensShader, "content")
            AndroidRenderEffect.createChainEffect(lensEffect, blurEffect).asComposeRenderEffect()
        }.getOrElse {
            blurEffect.asComposeRenderEffect()
        }
    }
    return blurEffect.asComposeRenderEffect()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun applyLensUniforms(
    shader: RuntimeShader,
    width: Float,
    height: Float,
    cornerRadiusPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    depthEffect: Float,
    chromaticAberration: Float,
) {
    val clampedRadius = cornerRadiusPx.coerceIn(0f, min(width, height) * 0.5f)
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform("cornerRadii", clampedRadius, clampedRadius, clampedRadius, clampedRadius)
    shader.setFloatUniform("refractionHeight", refractionHeightPx)
    shader.setFloatUniform("refractionAmount", refractionAmountPx)
    shader.setFloatUniform("depthEffect", depthEffect)
    shader.setFloatUniform("chromaticAberration", chromaticAberration)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun applySpecularUniforms(
    shader: RuntimeShader,
    width: Float,
    height: Float,
    cornerRadiusPx: Float,
    color: Color,
    angleRad: Float,
    falloff: Float,
) {
    val clampedRadius = cornerRadiusPx.coerceIn(0f, min(width, height) * 0.5f)
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform("cornerRadii", clampedRadius, clampedRadius, clampedRadius, clampedRadius)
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
): Float {
    val maxR = min(size.width, size.height) * 0.5f
    if (explicitCornerPx != null) return explicitCornerPx.coerceIn(0f, maxR)
    return when (shape) {
        CircleShape -> maxR
        is RoundedCornerShape -> shape.topStart.toPx(size, androidx.compose.ui.unit.Density(1f))
            .takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(0f, maxR)
            ?: (maxR * 0.5f)
        else -> 0f
    }
}

private fun Shape.toClipPath(
    size: Size,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
    density: androidx.compose.ui.unit.Density,
): Path = Path().apply {
    when (val outline = createOutline(size, layoutDirection, density)) {
        is Outline.Rectangle -> addRect(outline.rect)
        is Outline.Rounded -> addRoundRect(outline.roundRect)
        is Outline.Generic -> addPath(outline.path)
    }
}

/**
 * AGSL 液态玻璃折射 + 7 段色散镜头着色器（API 33+）。
 * 参考圆角矩形 SDF 法线与弧面圆映射（circleMap），并在边缘采样夹紧到有效画布内避免黑边。
 */
internal const val LIQUID_LENS_AGSL = """
uniform shader content;
uniform float2 size;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        return coord.y <= 0.0 ? radii.y : radii.z;
    } else {
        return coord.y <= 0.0 ? radii.x : radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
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

float circleMap(float x) {
    float c = clamp(x, 0.0, 1.0);
    return 1.0 - sqrt(max(0.0, 1.0 - c * c));
}

half4 sampleClamped(float2 p) {
    return content.eval(clamp(p, float2(0.5), max(float2(0.5), size - float2(0.5))));
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight || refractionHeight <= 0.001) {
        return sampleClamped(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 - (-sd / refractionHeight)) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 radialDir = length(centeredCoord) > 1e-4 ? normalize(centeredCoord) : float2(0.0);
    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * radialDir;
    float2 grad = length(rawGrad) > 1e-4 ? normalize(rawGrad) : float2(0.0);

    float2 refractedCoord = coord + d * grad;
    float denom = max(halfSize.x * halfSize.y, 1.0);
    float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / denom);
    float2 dispersedCoord = d * grad * dispersionIntensity;

    half4 color = half4(0.0);

    half4 red = sampleClamped(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5;
    color.a += red.a / 7.0;

    half4 orange = sampleClamped(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5;
    color.g += orange.g / 7.0;
    color.a += orange.a / 7.0;

    half4 yellow = sampleClamped(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5;
    color.g += yellow.g / 3.5;
    color.a += yellow.a / 7.0;

    half4 green = sampleClamped(refractedCoord);
    color.g += green.g / 3.5;
    color.a += green.a / 7.0;

    half4 cyan = sampleClamped(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5;
    color.b += cyan.b / 3.0;
    color.a += cyan.a / 7.0;

    half4 blue = sampleClamped(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0;
    color.a += blue.a / 7.0;

    half4 purple = sampleClamped(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0;
    color.b += purple.b / 3.0;
    color.a += purple.a / 7.0;

    return color;
}
"""

/** AGSL 定向圆角镜面高光描边着色器（API 33+）。 */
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

/** AGSL 跟手按压柔光着色器（API 33+，带 ±0.5/255 抖动消除 8 位色阶带）。 */
internal const val PRESS_GLOW_AGSL = """
uniform float2 uTouch;
uniform float uGlow;
uniform float uGlowR;
layout(color) uniform half4 uGlowColor;

half4 main(float2 fc) {
    float4 gc = float4(uGlowColor);
    float r = length(fc - uTouch) / max(uGlowR, 1.0);
    float body = exp(-r * r * r * 1.6) * 0.92 * uGlow * gc.a;
    if (body <= 0.001) return half4(0.0);
    float dither = (fract(sin(dot(fc, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
    float a = clamp(body + dither, 0.0, 1.0);
    return half4(gc.rgb * a, a);
}
"""
