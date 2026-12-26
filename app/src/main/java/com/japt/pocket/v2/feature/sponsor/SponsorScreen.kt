package com.japt.pocket.v2.feature.sponsor

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val SponsorCardAspectRatio = 0.70f
private const val SponsorCardMaxWidthDp = 336
private val SponsorProviderOptionWidth = 90.dp
private val SponsorProviderSpacing = 4.dp

/**
 * 赞助支持：一张由真实手势驱动的双面 3D 收款卡片。
 *
 * 正面为微信收款码、背面为支付宝收款码；横向拖动角度实时映射到 rotationY，
 * 松手时由 [SponsorFlipPolicy] 决定翻面或回弹。下方同时提供可点击的渠道切换，
 * 让不方便做拖动手势的用户也能访问两个收款码。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SponsorScreen(
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("赞助支持", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appScaffoldContainerColor(),
                ),
            )
        },
    ) { padding ->
        SponsorContent(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        )
    }
}

@Composable
private fun SponsorContent(modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val dark = isSystemInDarkTheme()
    val rotation = remember { Animatable(0f) }
    val tiltX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var cardWidthPx by remember { mutableIntStateOf(0) }
    var dragRotation by remember { mutableFloatStateOf(0f) }
    var dragTiltX by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var animating by remember { mutableStateOf(false) }
    var requestedFace by remember { mutableStateOf<SponsorFace?>(null) }
    // 只有过侧面时才切换可见内容；旋转状态留在 graphicsLayer 的绘制阶段读取，
    // 拖动每个输入帧不再重组整张收款卡。
    val visibleFace by remember {
        derivedStateOf {
            SponsorFlipPolicy.faceAt(if (dragging) dragRotation else rotation.value)
        }
    }
    val selectorFace = requestedFace ?: visibleFace

    fun settle(rawRotation: Float, targetRotation: Float, rawTiltX: Float = 0f) {
        if (animating) return
        animating = true
        scope.launch {
            try {
                rotation.snapTo(rawRotation)
                tiltX.snapTo(rawTiltX)
                dragging = false
                if (reduceMotion) {
                    rotation.snapTo(targetRotation)
                    tiltX.snapTo(0f)
                } else {
                    // 拖动过程直接读写 dragRotation 跟手；松手后从当前角度交给统一落位曲线：
                    // 翻面与回弹共用一次克制的过冲，不再各自维护一套时长/弹簧参数。
                    coroutineScope {
                        launch {
                            rotation.animateTo(
                                targetValue = targetRotation,
                                animationSpec = AppMotion.settleSpec(),
                            )
                        }
                        // X 轴只负责跟随时的立体倾斜，立即收回到 0，不改变落点。
                        launch {
                            tiltX.animateTo(
                                targetValue = 0f,
                                animationSpec = AppMotion.followSpec(
                                    leadDurationMs = AppMotion.LIGHT_MS,
                                    delayMillis = 0,
                                ),
                            )
                        }
                    }
                }
            } finally {
                dragging = false
                requestedFace = null
                animating = false
            }
        }
    }

    fun flipTo(targetFace: SponsorFace) {
        if (dragging || animating) return
        val currentRest = SponsorFlipPolicy.nearestRestRotation(rotation.value)
        if (SponsorFlipPolicy.faceAt(currentRest) == targetFace) return
        val target = SponsorFlipPolicy.nextFaceTarget(currentRest)
        // 点击时选中底色立即向目标项滑动，不等到卡片在空中转过 90° 才突然跳色。
        requestedFace = targetFace
        settle(currentRest, target, 0f)
    }

    Column(
        modifier = modifier.padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = "一点点支持，让吉通变得更好",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "如果它帮到了你，欢迎扫码请作者喝杯咖啡",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val cardWidth = minOf(
                maxWidth,
                maxHeight * SponsorCardAspectRatio,
                SponsorCardMaxWidthDp.dp,
            )
            val cardShape = RoundedCornerShape(AppRadii.Modal)
            val palette = sponsorPalette(visibleFace, dark)
            Box(
                modifier = Modifier
                    .width(cardWidth)
                    .aspectRatio(SponsorCardAspectRatio)
                    .onSizeChanged { cardWidthPx = it.width }
                    .graphicsLayer {
                        // 跟手状态只失效绘制层，不触发图文重组；更近的视距让边缘透视更明显。
                        rotationY = if (dragging) dragRotation else rotation.value
                        rotationX = if (dragging) dragTiltX else tiltX.value
                        cameraDistance = 8f * density
                        transformOrigin = TransformOrigin.Center
                    }
                    .semantics {
                        stateDescription = if (visibleFace == SponsorFace.WECHAT) {
                            "正面，微信收款码"
                        } else {
                            "背面，支付宝收款码"
                        }
                        customActions = listOf(
                            CustomAccessibilityAction("翻到微信收款码") {
                                flipTo(SponsorFace.WECHAT)
                                true
                            },
                            CustomAccessibilityAction("翻到支付宝收款码") {
                                flipTo(SponsorFace.ALIPAY)
                                true
                            },
                        )
                    }
                    .pointerInput(cardWidthPx, reduceMotion) {
                        if (cardWidthPx <= 0) return@pointerInput
                        val widthPx = cardWidthPx.toFloat()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (dragging || animating) return@awaitEachGesture
                            val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                                change.consume()
                            } ?: return@awaitEachGesture
                            if (dragging || animating) return@awaitEachGesture

                            val startRotation = SponsorFlipPolicy.nearestRestRotation(rotation.value)
                            val downX = down.position.x
                            val velocityTracker = SponsorVelocityTracker()
                            velocityTracker.addSample(down.uptimeMillis, downX)

                            var rawRotation = SponsorFlipPolicy.dragRotation(
                                startRotation = startRotation,
                                horizontalDistancePx = dragStart.position.x - downX,
                                cardWidthPx = widthPx,
                            )
                            dragRotation = rawRotation
                            dragTiltX = SponsorFlipPolicy.rotationXForDrag(startRotation, rawRotation)
                            dragging = true
                            velocityTracker.addSample(dragStart.uptimeMillis, dragStart.position.x)
                            var lastX = dragStart.position.x

                            // 越过触摸阈值后直接接管旋转角，不给中途的动画留回跳帧。
                            val released = drag(dragStart.id) { change ->
                                change.consume()
                                lastX = change.position.x
                                velocityTracker.addSample(change.uptimeMillis, lastX)
                                rawRotation = SponsorFlipPolicy.dragRotation(
                                    startRotation = startRotation,
                                    horizontalDistancePx = lastX - downX,
                                    cardWidthPx = widthPx,
                                )
                                dragRotation = rawRotation
                                dragTiltX = SponsorFlipPolicy.rotationXForDrag(startRotation, rawRotation)
                            }
                            if (released) {
                                val releaseTime = SystemClock.uptimeMillis()
                                velocityTracker.addSample(releaseTime, lastX)
                                val velocity = velocityTracker.velocityPxPerSecond(releaseTime)
                                val target = SponsorFlipPolicy.releaseTarget(
                                    startRotation = startRotation,
                                    draggedRotation = rawRotation,
                                    horizontalVelocityPxPerSecond = velocity,
                                    cardWidthPx = widthPx,
                                )
                                settle(
                                    rawRotation = rawRotation,
                                    targetRotation = target,
                                    rawTiltX = dragTiltX,
                                )
                            } else {
                                // 被系统或父组件取消的手势不提交翻面，只做柔和回弹。
                                settle(rawRotation, startRotation, rawTiltX = dragTiltX)
                            }
                        }
                    },
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = cardShape,
                    color = palette.base,
                    shadowElevation = AppElevation.Floating,
                    tonalElevation = 0.dp,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                // 背面内容反向旋转半圈，到 180° 时正好正向朝向用户。
                                rotationY = if (visibleFace == SponsorFace.WECHAT) 0f else 180f
                                cameraDistance = 16f * density
                                transformOrigin = TransformOrigin.Center
                            },
                    ) {
                        SponsorFaceContent(face = visibleFace, palette = palette)
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SponsorProviderSelector(
            active = selectorFace,
            dark = dark,
            enabled = !dragging && !animating,
            reduceMotion = reduceMotion,
            onSelect = ::flipTo,
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SponsorFaceContent(
    face: SponsorFace,
    palette: SponsorPalette,
) {
    val isWeChat = face == SponsorFace.WECHAT
    val brand = if (isWeChat) "微信" else "支付宝"
    val title = if (isWeChat) "微信收款" else "支付宝收款"
    val qrDescription = if (isWeChat) "微信收款码" else "支付宝收款码"
    val qr = if (isWeChat) R.drawable.sponsor_wechat_qr else R.drawable.sponsor_alipay_qr

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.gradientStart, palette.gradientEnd),
                ),
            ),
    ) {
        // 柔和色块只做氛围，不抢收款码与文字的对比度。
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 58.dp, y = (-72).dp)
                .size(192.dp)
                .clip(CircleShape)
                .background(palette.decoration),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = (-58).dp, y = 68.dp)
                .size(164.dp)
                .clip(CircleShape)
                .background(palette.decorationSecondary),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(38.dp),
                    shape = RoundedCornerShape(AppRadii.Control),
                    color = palette.accent,
                    contentColor = palette.onAccent,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (isWeChat) "微" else "支",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = brand,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.title,
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(AppRadii.Pill),
                    color = palette.guideBackground,
                    contentColor = palette.accent,
                ) {
                    Text(
                        text = "扫码支持",
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = palette.title,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "谢谢你的支持，请作者喝杯咖啡",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.secondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(1f),
                    shape = RoundedCornerShape(AppRadii.Artwork),
                    color = Color.White,
                    shadowElevation = 2.dp,
                ) {
                    Image(
                        painter = painterResource(qr),
                        contentDescription = qrDescription,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(AppRadii.Pill),
                color = palette.guideBackground,
                contentColor = palette.accent,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    MorphIcon(
                        icon = AppIcons.QrCodeScanner,
                        contentDescription = null,
                        tint = palette.accent,
                        size = 16.dp,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "使用${brand}扫一扫",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun SponsorProviderSelector(
    active: SponsorFace,
    dark: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onSelect: (SponsorFace) -> Unit,
) {
    val indicatorOffset by animateDpAsState(
        targetValue = if (active == SponsorFace.WECHAT) {
            0.dp
        } else {
            SponsorProviderOptionWidth + SponsorProviderSpacing
        },
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            tween(durationMillis = AppMotion.LIGHT_MS, easing = AppMotion.ResponsiveEase)
        },
        label = "sponsorProviderOffset",
    )
    val indicatorColor by animateColorAsState(
        targetValue = sponsorPalette(active, dark).accent,
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            tween(durationMillis = AppMotion.LIGHT_MS, easing = AppMotion.ResponsiveEase)
        },
        label = "sponsorProviderColor",
    )
    PrecisionSurface(
        shape = RoundedCornerShape(AppRadii.Pill),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .padding(4.dp)
                .drawBehind {
                    // 指示片在绘制阶段读取动画值，内容只随最终选中项变色，滑动过程不重组。
                    drawRoundRect(
                        color = indicatorColor,
                        topLeft = Offset(indicatorOffset.toPx(), 0f),
                        size = Size(SponsorProviderOptionWidth.toPx(), size.height),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(SponsorProviderSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SponsorProviderOption(
                label = "微信",
                active = active == SponsorFace.WECHAT,
                palette = sponsorPalette(SponsorFace.WECHAT, dark),
                enabled = enabled,
                reduceMotion = reduceMotion,
                onClick = { onSelect(SponsorFace.WECHAT) },
            )
            SponsorProviderOption(
                label = "支付宝",
                active = active == SponsorFace.ALIPAY,
                palette = sponsorPalette(SponsorFace.ALIPAY, dark),
                enabled = enabled,
                reduceMotion = reduceMotion,
                onClick = { onSelect(SponsorFace.ALIPAY) },
            )
        }
    }
}

@Composable
private fun SponsorProviderOption(
    label: String,
    active: Boolean,
    palette: SponsorPalette,
    enabled: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val labelColor by animateColorAsState(
        targetValue = if (active) {
            palette.onAccent
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            tween(durationMillis = AppMotion.LIGHT_MS, easing = AppMotion.ResponsiveEase)
        },
        label = "sponsorProviderLabel",
    )
    Surface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = RoundedCornerShape(AppRadii.Pill),
        color = Color.Transparent,
        contentColor = labelColor,
        modifier = Modifier
            .width(SponsorProviderOptionWidth)
            .semantics { selected = active },
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private data class SponsorPalette(
    val gradientStart: Color,
    val gradientEnd: Color,
    val base: Color,
    val accent: Color,
    val onAccent: Color,
    val title: Color,
    val secondary: Color,
    val decoration: Color,
    val decorationSecondary: Color,
    val guideBackground: Color,
)

private fun sponsorPalette(face: SponsorFace, dark: Boolean): SponsorPalette {
    val weChat = face == SponsorFace.WECHAT
    return when {
        weChat && dark -> SponsorPalette(
            gradientStart = Color(0xFF174D39),
            gradientEnd = Color(0xFF0B2B20),
            base = Color(0xFF0B2B20),
            accent = Color(0xFF72E3AA),
            onAccent = Color(0xFF063B24),
            title = Color(0xFFF4FFF8),
            secondary = Color(0xFFB8D9C9),
            decoration = Color.White.copy(alpha = 0.07f),
            decorationSecondary = Color.White.copy(alpha = 0.045f),
            guideBackground = Color.White.copy(alpha = 0.10f),
        )
        !weChat && dark -> SponsorPalette(
            gradientStart = Color(0xFF163858),
            gradientEnd = Color(0xFF0C2036),
            base = Color(0xFF0C2036),
            accent = Color(0xFF7FC1FF),
            onAccent = Color(0xFF09233D),
            title = Color(0xFFF4FAFF),
            secondary = Color(0xFFB8CFE4),
            decoration = Color.White.copy(alpha = 0.07f),
            decorationSecondary = Color.White.copy(alpha = 0.045f),
            guideBackground = Color.White.copy(alpha = 0.10f),
        )
        weChat -> SponsorPalette(
            gradientStart = Color(0xFFF1FCF5),
            gradientEnd = Color(0xFFCFF3DE),
            base = Color(0xFFE1F8E9),
            accent = Color(0xFF078F4B),
            onAccent = Color.White,
            title = Color(0xFF0B3D2A),
            secondary = Color(0xFF426C59),
            decoration = Color.White.copy(alpha = 0.38f),
            decorationSecondary = Color.White.copy(alpha = 0.23f),
            guideBackground = Color.White.copy(alpha = 0.60f),
        )
        else -> SponsorPalette(
            gradientStart = Color(0xFFF2F8FF),
            gradientEnd = Color(0xFFD3E9FF),
            base = Color(0xFFE3F1FF),
            accent = Color(0xFF1677FF),
            onAccent = Color.White,
            title = Color(0xFF0C2D55),
            secondary = Color(0xFF4B6C8A),
            decoration = Color.White.copy(alpha = 0.40f),
            decorationSecondary = Color.White.copy(alpha = 0.24f),
            guideBackground = Color.White.copy(alpha = 0.64f),
        )
    }
}
