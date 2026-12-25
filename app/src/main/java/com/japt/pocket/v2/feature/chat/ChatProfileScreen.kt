package com.japt.pocket.v2.feature.chat

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.MorphIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatProfileScreen(
    onBack: () -> Unit,
    viewModel: ChatProfileViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nicknameLength = remember(state.nicknameDraft) {
        state.nicknameDraft.codePointCount(0, state.nicknameDraft.length)
    }
    val nicknameValidation = chatNicknameError(state.nicknameDraft.trim())
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val encoded = withContext(Dispatchers.IO) {
                    runCatching { encodeChatAvatar(context.contentResolver, uri) }.getOrNull()
                }
                if (encoded == null) viewModel.reportAvatarError() else viewModel.updateAvatar(encoded)
            }
        }
    }
    val pickAvatar = {
        avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("聊天资料", fontWeight = FontWeight.Bold) },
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = AppSpacing.ScreenHorizontal,
                    end = AppSpacing.ScreenHorizontal,
                    top = AppSpacing.PageTop,
                    bottom = AppSpacing.PageBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            if (state.loading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(28.dp)
                        .align(Alignment.CenterHorizontally),
                    strokeWidth = 2.dp,
                )
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChatAvatar(
                        name = state.nicknameDraft.ifBlank { state.nickname },
                        seed = state.userId.ifBlank { "me" },
                        outgoing = true,
                        avatar = state.avatar,
                        size = 72.dp,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("头像", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            if (state.savingAvatar) "正在上传并更新头像…" else "从相册选择图片，会自动压缩后上传",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HyperSecondaryButton(
                        onClick = pickAvatar,
                        enabled = !state.busy && !state.loading,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (state.savingAvatar) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        } else {
                            MorphIcon(AppIcons.PhotoLibrary, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (state.savingAvatar) "更新中…" else "更换头像")
                    }
                    HyperSecondaryButton(
                        onClick = viewModel::clearAvatar,
                        enabled = !state.busy && !state.loading && state.avatar.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("恢复默认")
                    }
                }
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text("昵称", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    "昵称会同步显示在聊天室消息和成员列表中。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                HyperTextField(
                    value = state.nicknameDraft,
                    onValueChange = viewModel::updateNicknameDraft,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.busy && !state.loading,
                    singleLine = true,
                    label = { Text("聊天昵称") },
                    supportingText = {
                        Text(
                            when {
                                !state.loading && nicknameValidation != null -> nicknameValidation
                                nicknameLength > 16 -> "已超出 ${nicknameLength - 16} 个字"
                                else -> "$nicknameLength/16"
                            },
                        )
                    },
                    isError = !state.loading && nicknameValidation != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = viewModel::saveNickname,
                    enabled = !state.busy &&
                        !state.loading &&
                        nicknameValidation == null &&
                        state.nicknameDraft.trim() != state.nickname,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.savingNickname) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (state.savingNickname) "保存中…" else "保存昵称")
                }
            }

            state.error?.takeIf { it.isNotBlank() }?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.notice?.takeIf { it.isNotBlank() }?.let { notice ->
                Text(
                    notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
