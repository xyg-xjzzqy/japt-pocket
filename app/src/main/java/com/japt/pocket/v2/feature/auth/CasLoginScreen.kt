package com.japt.pocket.v2.feature.auth

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.graphics.BitmapFactory
import android.util.Base64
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.CasCaptchaDecoder
import com.japt.pocket.v2.data.auth.ZfLoginOutcome
import com.japt.pocket.v2.domain.auth.CasCaptchaChallenge
import com.japt.pocket.v2.domain.auth.LoginInput
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CasLoginUiState(
    val captcha: CasCaptchaChallenge? = null,
    /** 本地离线识别出的算术验证码答案；图片不符合已知样式时为 null，由用户手动输入。 */
    val solvedCode: String? = null,
    val loadingCaptcha: Boolean = false,
    val submitting: Boolean = false,
    val progressLabel: String = "",
    val needsOtp: Boolean = false,
    val error: String? = null,
    val casConnectedPartial: Boolean = false,
    val zfFollowUpMessage: String? = null,
    val done: Boolean = false,
)

@HiltViewModel
class CasLoginViewModel @Inject constructor(
    private val authSession: AuthSessionController,
) : ViewModel() {

    private val _state = MutableStateFlow(CasLoginUiState())
    val state: StateFlow<CasLoginUiState> = _state.asStateFlow()

    val accountHint: String = authSession.prefilledAccount(com.japt.pocket.v2.domain.auth.AuthKind.CAS)
    val savedPasswordHint: String = authSession.prefilledPassword(com.japt.pocket.v2.domain.auth.AuthKind.CAS)
    val defaultRemember: Boolean = authSession.accountInfo.value.autoReloginEnabled
    val zfAlreadyConnected: Boolean = authSession.accountInfo.value.zfConnected

    init {
        refreshCaptcha()
    }

    fun refreshCaptcha() {
        viewModelScope.launch {
            _state.update { it.copy(loadingCaptcha = true, solvedCode = null) }
            val result = runCatching { authSession.fetchCasCaptcha() }
            val err = result.exceptionOrNull()?.toUserMessage()
            val captcha = result.getOrNull()
            // 识别在后台线程完成，不阻塞主线程；识别失败不视为错误，验证码仍可手动输入
            val solved = if (captcha != null) {
                withContext(Dispatchers.Default) {
                    runCatching { CasCaptchaDecoder.solve(captcha.content) }.getOrNull()
                }
            } else {
                null
            }
            _state.update {
                it.copy(
                    loadingCaptcha = false,
                    captcha = captcha,
                    solvedCode = solved?.answer,
                    error = if (err != null && it.error.isNullOrBlank()) "验证码获取失败：$err" else it.error,
                )
            }
        }
    }

    fun submit(
        account: String,
        password: String,
        captchaCode: String,
        otpCode: String,
        alsoConnectZf: Boolean,
        rememberCredentials: Boolean,
    ) {
        if (_state.value.submitting) return
        val captcha = _state.value.captcha
        viewModelScope.launch {
            _state.update {
                it.copy(
                    submitting = true,
                    progressLabel = if (alsoConnectZf) "1/2 正在验证统一身份认证…" else "正在验证统一身份认证…",
                    error = null,
                    casConnectedPartial = false,
                    zfFollowUpMessage = null,
                )
            }
            try {
                val report = authSession.loginUnified(
                    account = account,
                    password = password,
                    captcha = captcha,
                    captchaCode = captchaCode,
                    otpCode = otpCode.takeIf { _state.value.needsOtp && it.isNotBlank() },
                    alsoConnectZf = alsoConnectZf,
                    rememberCredentials = rememberCredentials,
                    onStage = { stage ->
                        _state.update { it.copy(progressLabel = stage) }
                    },
                )
                when (val zf = report.zfOutcome) {
                    null, is ZfLoginOutcome.Success -> {
                        _state.update { it.copy(submitting = false, done = true) }
                    }
                    is ZfLoginOutcome.BadCredentials -> {
                        _state.update {
                            it.copy(
                                submitting = false,
                                casConnectedPartial = true,
                                zfFollowUpMessage = "统一认证已成功连接；教务免密连接返回「${zf.message}」。可直接进入首页，或到教务登录页重新尝试免密连接。",
                            )
                        }
                    }
                    is ZfLoginOutcome.CaptchaRequired -> {
                        _state.update {
                            it.copy(
                                submitting = false,
                                casConnectedPartial = true,
                                zfFollowUpMessage = "统一认证已成功连接；教务免密连接需要额外验证，请到教务登录页重新尝试。",
                            )
                        }
                    }
                    is ZfLoginOutcome.Error -> {
                        _state.update {
                            it.copy(
                                submitting = false,
                                casConnectedPartial = true,
                                zfFollowUpMessage = "统一认证已成功连接；${zf.message}",
                            )
                        }
                    }
                }
            } catch (e: AppError.OtpRequired) {
                _state.update { it.copy(submitting = false, needsOtp = true, error = e.toUserMessage()) }
            } catch (e: Throwable) {
                _state.update { it.copy(submitting = false, error = e.toUserMessage()) }
                refreshCaptcha()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CasLoginScreen(
    onDone: () -> Unit,
    onBack: () -> Unit,
    onOpenZfLogin: () -> Unit = onDone,
    viewModel: CasLoginViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var account by rememberSaveable { mutableStateOf(viewModel.accountHint) }
    var password by remember { mutableStateOf(viewModel.savedPasswordHint) }
    var captchaCode by rememberSaveable { mutableStateOf("") }
    var otpCode by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var alsoConnectZf by rememberSaveable { mutableStateOf(!viewModel.zfAlreadyConnected) }
    var rememberCredentials by rememberSaveable { mutableStateOf(viewModel.defaultRemember) }
    var autoSubmittedUid by rememberSaveable { mutableStateOf<String?>(null) }

    val inputIssue = remember(account, password) {
        LoginInput.inspect(account) ?: LoginInput.inspect(password)
    }

    LaunchedEffect(state.done) {
        if (state.done) onDone()
    }
    LaunchedEffect(state.captcha?.uid, state.solvedCode) {
        // 识别成功时自动填入答案，用户仍可看到并修改；识别失败则留空由用户手输
        captchaCode = state.solvedCode.orEmpty()
    }
    // 已保存的账号密码被原样预填（用户未改动）时，验证码识别完成后自动提交一次。
    // 每张验证码最多自动尝试一次：失败后 error 非空会阻止再次自动提交，改由用户点击登录或刷新验证码。
    LaunchedEffect(
        state.captcha?.uid,
        state.solvedCode,
        state.submitting,
        state.done,
        state.error,
        state.needsOtp,
        state.casConnectedPartial,
    ) {
        val uid = state.captcha?.uid ?: return@LaunchedEffect
        val code = state.solvedCode ?: return@LaunchedEffect
        if (uid == autoSubmittedUid) return@LaunchedEffect
        if (state.submitting || state.done || state.error != null || state.needsOtp || state.casConnectedPartial) {
            return@LaunchedEffect
        }
        val savedPassword = viewModel.savedPasswordHint
        if (savedPassword.isBlank()) return@LaunchedEffect
        if (account != viewModel.accountHint || password != savedPassword) return@LaunchedEffect
        if (inputIssue != null) return@LaunchedEffect
        autoSubmittedUid = uid
        viewModel.submit(account, password, code, otpCode, alsoConnectZf, rememberCredentials)
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("登录校园账号") },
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
            if (state.casConnectedPartial) {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MorphIcon(AppIcons.CheckCircle, contentDescription = null, active = true)
                        Text(
                            "统一身份认证已连接",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        state.zfFollowUpMessage.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = onOpenZfLogin, modifier = Modifier.weight(1f)) {
                            Text("单独登录教务")
                        }
                        HyperSecondaryButton(onClick = onDone, modifier = Modifier.weight(1f)) {
                            Text("直接进入首页")
                        }
                    }
                }
                return@Column
            }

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
                            MorphIcon(AppIcons.Shield, contentDescription = null, size = 18.dp, active = true)
                        }
                    }
                    Text(
                        "使用学校统一身份认证登录",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "输入学号和密码登录统一身份认证；开启联动后，将用统一认证票据免密连接教务，无需另输教务密码。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                HyperTextField(
                    value = account,
                    onValueChange = { account = it },
                    label = { Text("学号") },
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
                    label = { Text("校园账号密码") },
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
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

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

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HyperTextField(
                        value = captchaCode,
                        onValueChange = { captchaCode = it },
                        label = { Text("图形验证码") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                val canSubmit = !state.submitting &&
                                    account.isNotBlank() &&
                                    password.isNotBlank() &&
                                    inputIssue == null &&
                                    (state.captcha == null || captchaCode.isNotBlank())
                                if (canSubmit) {
                                    viewModel.submit(account, password, captchaCode, otpCode, alsoConnectZf, rememberCredentials)
                                }
                            },
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    CaptchaPreviewBox(
                        captcha = state.captcha,
                        loading = state.loadingCaptcha,
                        onRefresh = viewModel::refreshCaptcha,
                    )
                }

                if (state.needsOtp) {
                    Spacer(Modifier.height(12.dp))
                    HyperTextField(
                        value = otpCode,
                        onValueChange = { otpCode = it },
                        label = { Text("动态口令（OTP）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "同时登录教务系统",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            if (viewModel.zfAlreadyConnected) {
                                "教务已连接，开启后将重新获取教务票据并刷新会话"
                            } else {
                                "通过统一认证票据免密连接，同步课表、成绩和空教室"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = alsoConnectZf,
                        onCheckedChange = { alsoConnectZf = it },
                        enabled = !state.submitting,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "记住密码并自动保持登录",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "登录过期时自动重新登录，减少重复输入",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = rememberCredentials,
                        onCheckedChange = { rememberCredentials = it },
                        enabled = !state.submitting,
                    )
                }

                val progressDetail = state.progressLabel.ifBlank { "正在验证统一身份认证…" }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { viewModel.submit(account, password, captchaCode, otpCode, alsoConnectZf, rememberCredentials) },
                    enabled = !state.submitting &&
                        account.isNotBlank() &&
                        password.isNotBlank() &&
                        inputIssue == null &&
                        (state.captcha == null || captchaCode.isNotBlank()),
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
                        Text(if (progressDetail.contains("连接教务")) "正在连接教务…" else "正在验证…")
                    } else {
                        Text("登录")
                    }
                }
                if (state.submitting) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = progressDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            if (!state.error.isNullOrBlank()) {
                ErrorStateCard(
                    title = "登录未成功",
                    message = state.error.orEmpty(),
                    primaryLabel = "刷新验证码",
                    onPrimary = viewModel::refreshCaptcha,
                )
            }
        }
    }
}

@Composable
private fun CaptchaPreviewBox(
    captcha: CasCaptchaChallenge?,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    var bitmap by remember(captcha?.content) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(captcha?.content) {
        val raw = captcha?.content?.substringAfter("base64,", missingDelimiterValue = "").orEmpty()
        bitmap = if (raw.isBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching {
                    val bytes = Base64.decode(raw, Base64.DEFAULT)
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
                        contentDescription = "点击刷新验证码",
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
