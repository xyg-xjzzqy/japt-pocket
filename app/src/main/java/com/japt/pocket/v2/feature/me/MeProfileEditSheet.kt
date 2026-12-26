package com.japt.pocket.v2.feature.me

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import com.japt.pocket.v2.core.designsystem.sheetImeAndNavBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.data.me.ME_DEFAULT_SIGNATURE
import com.japt.pocket.v2.data.me.ME_SIGNATURE_MAX_LENGTH
import com.japt.pocket.v2.data.me.limitMeSignatureInput
import com.japt.pocket.v2.data.me.meSignatureLength
import com.japt.pocket.v2.data.me.normalizeMeSignature

private val EditPanelShape = RoundedCornerShape(AppRadii.Artwork)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeProfileEditSheet(
    initialSignature: String,
    avatarInitial: String,
    avatarPhoto: ImageBitmap?,
    coverPhoto: ImageBitmap?,
    editorState: MeProfileEditorState,
    onDismiss: () -> Unit,
    onPickAvatar: () -> Unit,
    onResetAvatar: () -> Unit,
    onPickCover: () -> Unit,
    onResetCover: () -> Unit,
    onSaveSignature: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    var signatureDraft by remember(initialSignature) { mutableStateOf(initialSignature) }
    val busy = editorState.isProcessing
    val signatureChanged = normalizeMeSignature(signatureDraft) != normalizeMeSignature(initialSignature)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetImeAndNavBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column {
                Text(
                    text = "编辑个人主页",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "头像、背景和签名只保存在这台设备，可随时恢复默认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            EditPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    MeProfileAvatar(
                        initial = avatarInitial,
                        photo = avatarPhoto,
                        darkTheme = darkTheme,
                        modifier = Modifier.size(70.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "头像",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (avatarPhoto != null) "已使用自定义头像" else "当前为名字首字头像",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onPickAvatar,
                        enabled = !busy,
                        shape = CorporateButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        MorphIcon(AppIcons.PhotoLibrary, contentDescription = null, size = 17.dp)
                        Spacer(Modifier.width(5.dp))
                        Text("更换头像", maxLines = 1)
                    }
                    HyperSecondaryButton(
                        onClick = onResetAvatar,
                        enabled = !busy && avatarPhoto != null,
                        shape = CorporateButtonShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("恢复默认", maxLines = 1)
                    }
                }
            }

            EditPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(120.dp)
                            .height(72.dp)
                            .clip(RoundedCornerShape(AppRadii.Container)),
                    ) {
                        MeCoverArtwork(
                            coverPhoto = coverPhoto,
                            contentDescription = null,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "顶部背景",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (coverPhoto != null) "已使用自定义照片，自动居中铺满" else "当前为默认校园封面",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onPickCover,
                        enabled = !busy,
                        shape = CorporateButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        MorphIcon(AppIcons.PhotoLibrary, contentDescription = null, size = 17.dp)
                        Spacer(Modifier.width(5.dp))
                        Text("更换背景", maxLines = 1)
                    }
                    HyperSecondaryButton(
                        onClick = onResetCover,
                        enabled = !busy && coverPhoto != null,
                        shape = CorporateButtonShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("恢复默认", maxLines = 1)
                    }
                }
            }

            EditPanel {
                Text(
                    text = "个性签名",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                HyperTextField(
                    value = signatureDraft,
                    onValueChange = { signatureDraft = limitMeSignatureInput(it) },
                    enabled = !busy,
                    singleLine = true,
                    placeholder = { Text(ME_DEFAULT_SIGNATURE) },
                    shape = RoundedCornerShape(AppRadii.Container),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (signatureChanged && !busy) onSaveSignature(normalizeMeSignature(signatureDraft))
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${meSignatureLength(signatureDraft)}/$ME_SIGNATURE_MAX_LENGTH · 留空恢复默认",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { onSaveSignature(normalizeMeSignature(signatureDraft)) },
                        enabled = !busy && signatureChanged,
                        shape = CorporateButtonShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(if (signatureChanged) "保存签名" else "已保存")
                    }
                }
            }

            when {
                busy -> {
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Nested),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text("正在处理图片，请稍候…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                editorState.feedback != null -> {
                    val error = editorState.isError
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Nested),
                        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            MorphIcon(
                                icon = if (error) AppIcons.Warning else AppIcons.CheckCircle,
                                contentDescription = null,
                                tint = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                                size = 18.dp,
                            )
                            Text(editorState.feedback, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            Button(
                onClick = onDismiss,
                shape = CorporateButtonShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("完成")
            }
        }
    }
}

@Composable
private fun EditPanel(content: @Composable ColumnScope.() -> Unit) {
    PrecisionSurface(
        shape = EditPanelShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            content = content,
        )
    }
}
