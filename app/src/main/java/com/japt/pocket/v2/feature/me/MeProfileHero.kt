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
import com.japt.pocket.v2.core.designsystem.AppleGlassIconButton
import com.japt.pocket.v2.core.designsystem.AppleGlassPillButton
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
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
    val coverInk = Color.White

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MeCoverHeight + extraHeight),
        ) {
            // 仅封面与顶部液态玻璃操作栏参与底部圆角裁切，封面作为 GlasmioBackdropHost 实时折射背板。
            GlasmioBackdropHost(
                sampledContentClipped = true,
                modifier = Modifier
                    .matchParentSize()
                    .clip(
                        RoundedCornerShape(
                            bottomStart = MeCoverCornerRadius,
                            bottomEnd = MeCoverCornerRadius,
                        ),
                    ),
                sampledContent = {
                    MeCoverArtwork(
                        coverPhoto = coverPhoto,
                        contentDescription = if (coverPhoto != null) "自定义顶部背景" else "默认顶部背景",
                        modifier = Modifier.matchParentSize(),
                    )
                },
                overlayContent = { coverBackdrop ->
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
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.3).sp,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        AppleGlassPillButton(
                            onClick = onEditProfile,
                            height = 38.dp,
                            horizontalPadding = 14.dp,
                            backdrop = coverBackdrop,
                            darkOverlay = true,
                            contentColor = coverInk,
                        ) {
                            SfIcon(
                                systemName = "pencil",
                                contentDescription = null,
                                tint = coverInk,
                                size = 14.dp,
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
                        Spacer(Modifier.width(10.dp))
                        AppleGlassIconButton(
                            onClick = onOpenSettings,
                            size = 38.dp,
                            backdrop = coverBackdrop,
                            darkOverlay = true,
                            contentColor = coverInk,
                        ) {
                            SfIcon(
                                systemName = "gearshape.fill",
                                contentDescription = "设置",
                                tint = coverInk,
                                size = 18.dp,
                                weight = FontWeight.SemiBold,
                            )
                        }
                    }
                },
            )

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
            shadowElevation = 4.dp,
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
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(if (darkTheme) Color(0xFF2C2C2E) else Color(0xFF1D1D1F)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = initial,
                            color = Color.White,
                            fontSize = 32.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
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
        // 统一平涂轻遮罩（无渐变），保证顶部白色标题与胶囊按钮在任意明暗封面上清晰可读。
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(Color.Black.copy(alpha = 0.28f)),
        )
    }
}
