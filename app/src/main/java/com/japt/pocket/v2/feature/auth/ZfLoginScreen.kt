package com.japt.pocket.v2.feature.auth

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.ZfLoginOutcome
import com.japt.pocket.v2.domain.auth.LoginInput
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ZfLoginUiState(
    val submitting: Boolean = false,
    val ssoSubmitting: Boolean = false,
    val loadingCaptcha: Boolean = false,
    val captchaBytes: ByteArray? = null,
    val error: String? = null,
    val done: Boolean = false,
)

@HiltViewModel
class ZfLoginViewModel @Inject constructor(
    private val authSession: AuthSessionController,
) : ViewModel() {

    private val _state = MutableStateFlow(ZfLoginUiState())
    val state: StateFlow<ZfLoginUiState> = _state.asStateFlow()

    val accountHint: String = authSession.prefilledAccount(com.japt.pocket.v2.domain.auth.AuthKind.ZF)
    val savedPasswordHint: String = authSession.prefilledPassword(com.japt.pocket.v2.domain.auth.AuthKind.ZF)
    val casAlreadyConnected: Boolean = authSession.accountInfo.value.casConnected

    fun refreshCaptcha() {
        if (_state.value.loadingCaptcha) return
        viewModelScope.launch {
            _state.update { it.copy(loadingCaptcha = true) }
            val bytes = runCatching { authSession.fetchZfCaptcha() }.getOrNull()
            _state.update {
                it.copy(
                    loadingCaptcha = false,
                    captchaBytes = bytes ?: it.captchaBytes,
                )
            }
        }
    }

    /** 统一认证已连接时，用 CAS 票据免密换教务会话（不需要教务本地密码/验证码）。 */
    fun loginWithCas() {
        if (_state.value.submitting || _state.value.ssoSubmitting) return
        viewModelScope.launch {
            _state.update { it.copy(ssoSubmitting = true, error = null) }
            when (val outcome = authSession.loginZfWithCas()) {
                ZfLoginOutcome.Success -> _state.update { it.copy(ssoSubmitting = false, done = true) }
                is ZfLoginOutcome.BadCredentials -> _state.update {
                    it.copy(ssoSubmitting = false, error = outcome.message)
                }
                is ZfLoginOutcome.CaptchaRequired -> _state.update {
                    it.copy(ssoSubmitting = false, error = outcome.message)
                }
                is ZfLoginOutcome.Error -> _state.update {
                    it.copy(ssoSubmitting = false, error = outcome.message)
                }
            }
        }
    }

    fun submitNative(account: String, password: String, captchaCode: String) {
        if (_state.value.submitting || _state.value.ssoSubmitting) return
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null) }
            when (val outcome = authSession.loginZfNative(account, password, captchaCode.takeIf { it.isNotBlank() })) {
                ZfLoginOutcome.Success -> _state.update { it.copy(submitting = false, done = true) }
                is ZfLoginOutcome.BadCredentials -> _state.update {
                    it.copy(submitting = false, error = outcome.message)
                }
                is ZfLoginOutcome.CaptchaRequired -> _state.update {
                    it.copy(
                        submitting = false,
                        captchaBytes = outcome.captchaBytes,
                        error = outcome.message,
                    )
                }
                is ZfLoginOutcome.Error -> _state.update {
                    it.copy(submitting = false, error = outcome.message)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZfLoginScreen(
    onDone: () -> Unit,
    onBack: () -> Unit,
    onOpenUnifiedLogin: (() -> Unit)? = null,
    viewModel: ZfLoginViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var account by rememberSaveable { mutableStateOf(viewModel.accountHint) }
    var password by remember { mutableStateOf(viewModel.savedPasswordHint) }
    var captchaCode by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current

    val inputIssue = remember(account, password) {
        LoginInput.inspect(account) ?: LoginInput.inspect(password)
    }

    LaunchedEffect(state.done) {
        if (state.done) onDone()
    }
    LaunchedEffect(state.captchaBytes) {
        captchaCode = ""
    }

    val needsCaptcha = state.captchaBytes != null
    val canSubmit = !state.submitting &&
        !state.ssoSubmitting &&
        account.isNotBlank() &&
        password.isNotBlank() &&
        inputIssue == null &&
        (!needsCaptcha || captchaCode.isNotBlank())

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("登录教务系统") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Control),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            MorphIcon(AppIcons.School, contentDescription = null, size = 18.dp, active = true)
                        }
                    }
                    Text("教务系统登录", style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "登录后可同步课表、成绩、空教室和选课信息。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (viewModel.casAlreadyConnected) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = viewModel::loginWithCas,
                        enabled = !state.submitting && !state.ssoSubmitting,
                        shape = CorporateButtonShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.ssoSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在连接教务…")
                        } else {
                            Text("免密进入教务")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "无需输入教务密码，由统一认证票据换取教务会话；过期后自动续签。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (onOpenUnifiedLogin != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onOpenUnifiedLogin) {
                        Text("先登录统一认证")
                    }
                    Text(
                        "推荐先登录统一认证，可免密连接教务，无需另输教务密码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text("教务本地密码直登（备用）", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "仅在未连接统一认证或明确知道教务本地密码时使用；统一认证密码不能用于这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                HyperTextField(
                    value = account,
                    onValueChange = { account = it },
                    label = { Text("教务学号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                HyperTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("教务密码") },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            MorphIcon(
                                icon = if (showPassword) AppIcons.VisibilityOff else AppIcons.Visibility,
                                contentDescription = "切换密码可见",
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (needsCaptcha) ImeAction.Next else ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (canSubmit) viewModel.submitNative(account, password, captchaCode)
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (needsCaptcha) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HyperTextField(
                            value = captchaCode,
                            onValueChange = { captchaCode = it },
                            label = { Text("教务验证码") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (canSubmit) viewModel.submitNative(account, password, captchaCode)
                                },
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        ZfCaptchaBox(
                            bytes = state.captchaBytes,
                            loading = state.loadingCaptcha,
                            onRefresh = viewModel::refreshCaptcha,
                        )
                    }
                }

                if (inputIssue != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        inputIssue.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (inputIssue.fixableByHalfWidth) {
                        Spacer(Modifier.height(6.dp))
                        HyperSecondaryButton(onClick = {
                            account = LoginInput.toHalfWidth(account)
                            password = LoginInput.toHalfWidth(password)
                        }) {
                            Text("一键转为半角")
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { viewModel.submitNative(account, password, captchaCode) },
                    enabled = canSubmit,
                    shape = CorporateButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在登录…")
                    } else {
                        Text("登录教务")
                    }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { runCatching { uriHandler.openUri(SchoolConfig.ZF_PASSWORD_RETAKE_URL) } },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("忘记教务密码？去教务自助找回")
                }
            }

            if (!state.error.isNullOrBlank()) {
                ErrorStateCard(
                    title = "登录提示",
                    message = state.error.orEmpty(),
                    primaryLabel = if (needsCaptcha) "刷新验证码" else null,
                    onPrimary = if (needsCaptcha) viewModel::refreshCaptcha else null,
                )
            }
        }
    }
}

@Composable
private fun ZfCaptchaBox(
    bytes: ByteArray?,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    var bitmap by remember(bytes) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(bytes) {
        bitmap = if (bytes == null || bytes.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(AppRadii.Nested),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier
            .size(width = 116.dp, height = 54.dp)
            .clip(RoundedCornerShape(AppRadii.Nested))
            .clickable(enabled = !loading, onClick = onRefresh),
    ) {
        Box(contentAlignment = Alignment.Center) {
            when {
                loading -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                bitmap != null -> bitmap?.let { img ->
                    Image(
                        bitmap = img,
                        contentDescription = "点击刷新教务验证码",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                    )
                }
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    MorphIcon(AppIcons.Refresh, contentDescription = null, size = 16.dp)
                    Spacer(Modifier.width(4.dp))
                    Text("刷新", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
