package com.japt.pocket.v2.feature.me

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.ios3dSurfaceDepth
import io.github.neoruaa.glasmio.icons.SfIcon

private val MeCoverHeight = 238.dp
private val MeCoverCornerRadius = AppRadii.Sheet
private val MeAvatarSize = 90.dp
private val MeAvatarOverlapBelow = 46.dp
private val MeAvatarRingWidth = 4.dp
private val MeHeroIdentityStart = 16.dp + MeAvatarSize + 14.dp

/**
 * “我的”页面顶部沉浸式个人主页头部：
 * 全幅封面自然延伸到状态栏下方，默认使用项目提供的校园照片，用户选择自定义照片后覆盖默认图。
 * 标题与设置按钮通过 statusBarsPadding 避开系统状态栏；首字头像压在封面与资料区交界处。
 * [extraHeight] 由页面下拉手势驱动，用于让封面跟随手指向下展开。
 */
@Composable
internal fun MeProfileHero(
    displayName: String,
    avatarInitial: String,
    avatarPhoto: ImageBitmap?,
    coverPhoto: ImageBitmap?,
    identityLine: String,
    extraHeight: Dp,
    onEditProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val coverInk = Color(0xFFF6FCFF)
    val actionButtonColor = Color(0x66081C28)

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MeCoverHeight + extraHeight),
        ) {
            // 仅封面与顶部栏参与底部圆角裁切，头像独立叠放在外层以自然越过封面下沿。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(
                        RoundedCornerShape(
                            bottomStart = MeCoverCornerRadius,
                            bottomEnd = MeCoverCornerRadius,
                        ),
                    ),
            ) {
                MeCoverArtwork(
                    coverPhoto = coverPhoto,
                    contentDescription = if (coverPhoto != null) "自定义顶部背景" else "默认顶部背景",
                    modifier = Modifier.matchParentSize(),
                )

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(
                            start = AppSpacing.ScreenHorizontal,
                            end = AppSpacing.ScreenHorizontal,
                            top = 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "我的",
                            color = coverInk,
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    val editInteraction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = onEditProfile,
                        shape = CircleShape,
                        color = actionButtonColor,
                        contentColor = coverInk,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        interactionSource = editInteraction,
                        modifier = Modifier
                            .hyperSpringPress(editInteraction, pressedScale = 0.94f, shape = CircleShape)
                            .ios3dSurfaceDepth(shape = CircleShape, elevation = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .height(40.dp)
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            SfIcon(
                                systemName = "pencil",
                                contentDescription = null,
                                tint = coverInk,
                                size = 15.dp,
                                weight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "编辑",
                                color = coverInk,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    val settingsInteraction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        color = actionButtonColor,
                        contentColor = coverInk,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        interactionSource = settingsInteraction,
                        modifier = Modifier
                            .size(40.dp)
                            .hyperSpringPress(settingsInteraction, pressedScale = 0.92f, shape = CircleShape)
                            .ios3dSurfaceDepth(shape = CircleShape, elevation = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            SfIcon(
                                systemName = "gearshape.fill",
                                contentDescription = "设置",
                                tint = coverInk,
                                size = 20.dp,
                                weight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            MeProfileAvatar(
                initial = avatarInitial,
                photo = avatarPhoto,
                darkTheme = darkTheme,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(y = MeAvatarOverlapBelow)
                    .padding(start = 16.dp)
                    .size(MeAvatarSize),
            )
        }

        // 正常文档流承接姓名与状态：头像仅绘制越界，不会在大字号或窄屏下遮住下方资料卡片。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = MeHeroIdentityStart,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 4.dp,
                ),
        ) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = identityLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun MeProfileAvatar(
    initial: String,
    photo: ImageBitmap?,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Surface(
            shape = CircleShape,
            color = Color.White,
            shadowElevation = 8.dp,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(MeAvatarRingWidth)
                    .clip(CircleShape),
            ) {
                if (photo != null) {
                    Image(
                        bitmap = photo,
                        contentDescription = "自定义头像",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val gradient = if (darkTheme) {
                            listOf(Color(0xFF2E80D8), Color(0xFF169B91))
                        } else {
                            listOf(Color(0xFF4E9DF2), Color(0xFF32BFA8))
                        }
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = gradient,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height),
                            ),
                            size = size,
                        )
                        // 克制的两片扁平面高光，让首字头像在白色描边内更通透。
                        drawCircle(
                            color = Color.White.copy(alpha = 0.16f),
                            radius = size.width * 0.48f,
                            center = Offset(size.width * 0.22f, size.height * 0.16f),
                        )
                        drawCircle(
                            color = Color(0xFF0D5D72).copy(alpha = 0.10f),
                            radius = size.width * 0.42f,
                            center = Offset(size.width * 0.92f, size.height * 0.94f),
                        )
                        drawArc(
                            color = Color.White.copy(alpha = 0.22f),
                            startAngle = -68f,
                            sweepAngle = 138f,
                            useCenter = false,
                            topLeft = Offset(size.width * 0.10f, size.height * 0.10f),
                            size = Size(size.width * 0.80f, size.height * 0.80f),
                            style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    Text(
                        text = initial,
                        color = Color.White,
                        fontSize = 32.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
    }
}

// ── 我的页面顶部封面：默认项目照片 / 用户自定义照片，统一居中裁切与对比度遮罩 ───────────────

@Composable
internal fun MeCoverArtwork(
    coverPhoto: ImageBitmap?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        if (coverPhoto != null) {
            Image(
                bitmap = coverPhoto,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Image(
                painter = painterResource(R.drawable.me_default_cover),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        // 顶部与底部压暗，保证白色标题、按钮在照片不同明暗区域上始终清晰。
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x99081722),
                        0.45f to Color(0x26081722),
                        1f to Color(0x73081722),
                    ),
                ),
        )
    }
}
