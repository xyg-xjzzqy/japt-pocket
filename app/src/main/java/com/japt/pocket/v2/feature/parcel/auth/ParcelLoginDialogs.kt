package com.japt.pocket.v2.feature.parcel.auth

import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.sheetImeAndNavBarsPadding
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.feature.parcel.data.ParcelQuizQuestion
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 四平台取件登录的统一入口。把它放在取件页根 Composable 一次即可，不要嵌进 LazyColumn/列表项：
 *
 * ```
 * ParcelLoginHost(viewModel = loginViewModel, onMessage = { snackbarHostState.showSnackbar(it) })
 * // 登录态失效/新登录：loginViewModel.openLogin(Platform.TAOBAO) 等
 * // 退出登录：loginViewModel.logout(platform)
 * ```
 *
 * [onMessage] 只通知、不清除状态；若外部要接管 Snackbar，可在回调中决定是否
 * `consumeMessage()`。不传时弹窗仍会内联显示与当前登录流程相关的错误/提示。
 */
@Composable
fun ParcelLoginHost(
    viewModel: ParcelLoginViewModel = hiltViewModel(),
    onMessage: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.message, state.activePlatform) {
        val msg = state.message ?: return@LaunchedEffect
        // 弹窗展开时由弹窗顶部 InlineMessage 直接展示，避免被 ModalBottomSheet 遮挡或被外部 consumeMessage 秒清；
        // 弹窗已关闭（如登录成功/退出/取消）后再交由宿主 Snackbar 提示。
        if (state.activePlatform == null) {
            onMessage(msg)
        }
    }

    val platform = state.activePlatform
    val showSheet = shouldShowParcelLoginSheet(platform, state)
    if (platform != null && showSheet) {
        ParcelLoginSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = viewModel::closeLogin,
        )
    }

    state.tbRiskUrl?.let { url ->
        TaobaoRiskWebDialog(
            riskUrl = url,
            presetCookies = state.tbWebviewCookies,
            busy = state.busy,
            onPassed = viewModel::tbRiskCheckPassed,
            onDismiss = viewModel::tbDismissRiskCheck,
        )
    }
    state.jdCaptchaUrl?.let { url ->
        JdCaptchaWebDialog(
            captchaUrl = url,
            busy = state.busy,
            onCaptcha = viewModel::jdOnCaptchaResult,
            onDismiss = viewModel::jdDismissCaptcha,
        )
    }
    if (state.sfGeetestOpen) {
        SfGeetestWebDialog(
            busy = state.busy,
            onCaptcha = viewModel::sfOnCaptchaResult,
            onDismiss = viewModel::sfDismissCaptcha,
        )
    }
    state.pddVerifyUrl?.let { url ->
        PddVerifyWebDialog(
            verifyUrl = url,
            busy = state.busy,
            onCookies = viewModel::onPddWebViewCookies,
            onManualFinish = viewModel::pddManualFinishVerify,
            onDismiss = viewModel::pddDismissVerifyUrl,
        )
    }
}

/**
 * 拼多多/淘宝的全屏挑战打开时收起底部表单，避免两个 Dialog 窗口重叠。
 * 京东/顺丰不同：安全验证是覆盖在表单上方的原生模态卡片，底层短信表单必须保持显示与状态不丢。
 */
internal fun shouldShowParcelLoginSheet(
    platform: Platform?,
    state: ParcelLoginUiState,
): Boolean = when (platform) {
    Platform.PDD -> state.pddVerifyUrl == null
    Platform.TAOBAO -> state.tbRiskUrl == null
    Platform.JD, Platform.SF -> true
    null -> false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ParcelLoginSheet(
    state: ParcelLoginUiState,
    viewModel: ParcelLoginViewModel,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetHudHost = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val msg = state.message?.trim().orEmpty()
        if (msg.isNotEmpty()) {
            sheetHudHost.currentSnackbarData?.dismiss()
            sheetHudHost.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (!state.busy) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        AppleCenterHudHost(sheetHudHost)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetImeAndNavBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when (state.activePlatform) {
                        Platform.PDD -> "拼多多 · 扫码登录"
                        Platform.TAOBAO -> "淘宝 · 短信登录"
                        Platform.JD -> "京东 · 短信登录"
                        Platform.SF -> "顺丰 · 短信登录"
                        null -> ""
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = onDismiss, enabled = !state.busy) { Text("关闭") }
            }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            InlineMessage(state.message, state.messageIsError)
            when (state.activePlatform) {
                Platform.TAOBAO -> TaobaoLoginContent(state, viewModel)
                Platform.PDD -> PddLoginContent(state, viewModel)
                Platform.JD -> JdLoginContent(state, viewModel)
                Platform.SF -> SfLoginContent(state, viewModel)
                null -> Unit
            }
        }
    }
}

@Composable
private fun InlineMessage(message: String?, isError: Boolean = false) {
    if (message.isNullOrBlank()) return
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(AppRadii.Badge),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        )
    }
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PhoneField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    HyperTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(11)) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text("手机号") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
    )
}

@Composable
private fun SmsCodeField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    HyperTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(6)) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text("短信验证码") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
}

// -------------------------------------------------------------------------
// 淘宝
// -------------------------------------------------------------------------

@Composable
private fun TaobaoLoginContent(state: ParcelLoginUiState, viewModel: ParcelLoginViewModel) {
    if (state.tbAccounts.isNotEmpty()) {
        SectionHint("该手机号绑定了多个淘宝账号，请选择本次登录使用的账号：")
        state.tbAccounts.forEach { account ->
            Card(
                onClick = { viewModel.tbSelectAccount(account.uniqId) },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = false, onClick = null, enabled = !state.busy)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = account.nick.ifBlank { "淘宝账号 ${maskIdentifier(account.uniqId)}" },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        val tags = buildList {
                            if (account.mostFrequent) add("常用")
                            if (account.lastActiveTime.isNotBlank()) add("近期活跃")
                        }
                        Text(
                            text = if (tags.isEmpty()) "点击继续登录" else tags.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    val phone = state.tbPhoneInput
    var code by remember { mutableStateOf("") }
    LaunchedEffect(state.smsSent) {
        if (!state.smsSent) code = ""
    }
    val inputEnabled = !state.busy

    SectionHint("短信登录后如触发淘宝身份验证，将在应用内打开 taobao.com 官方页面；若验证码受限，也可切换官方网页登录。")
    PhoneField(phone, inputEnabled, viewModel::tbUpdatePhone)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HyperSecondaryButton(
            onClick = {
                code = ""
                viewModel.sendTaobaoSms(phone)
            },
            enabled = inputEnabled && phone.length == 11,
            modifier = Modifier.weight(1f),
        ) { Text(if (state.smsSent) "重新获取验证码" else "获取验证码") }
    }
    if (state.smsSent) {
        Spacer(Modifier.height(10.dp))
        SmsCodeField(code, inputEnabled) { code = it }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.loginTaobao(code) },
            enabled = inputEnabled && code.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.busy) "处理中…" else "登录淘宝") }
    }
    Spacer(Modifier.height(6.dp))
    TextButton(
        onClick = viewModel::openTaobaoWebLogin,
        enabled = inputEnabled,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("验证码登录受限？使用淘宝官方网页登录") }
}

// -------------------------------------------------------------------------
// 拼多多：原生 ZXing 二维码 + 原生短信二次验证 + 知识题（文本/图片选项）
// -------------------------------------------------------------------------

@Composable
private fun PddLoginContent(state: ParcelLoginUiState, viewModel: ParcelLoginViewModel) {
    val hint = state.pddQrHint
    if (!hint.isNullOrBlank()) {
        Text(
            text = hint,
            modifier = Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (state.pddSmsVerifySent) {
        PddSmsVerifyContent(state.busy, viewModel)
        return
    }
    state.pddQuiz?.let { quiz ->
        PddQuizContent(quiz, state, viewModel)
        return
    }

    val qrContent = state.pddQrContent
    if (qrContent.isNullOrBlank()) {
        Box(
            modifier = Modifier.fillMaxWidth().height(220.dp),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator() }
    } else {
        val qrBitmap = remember(qrContent) {
            runCatching { buildPddQrBitmap(qrContent, 720) }.getOrNull()
        }
        if (qrBitmap != null) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = "拼多多登录二维码",
                    modifier = Modifier.size(232.dp).background(Color.White).padding(8.dp),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.None,
                )
            }
        } else {
            Text(
                "二维码生成失败，请关闭后重试",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Text(
        "二维码内容等同于登录凭证，仅在内存中显示，不写入相册、文件或日志。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PddSmsVerifyContent(busy: Boolean, viewModel: ParcelLoginViewModel) {
    var code by remember { mutableStateOf("") }
    SectionHint("该账号需要短信二次验证。验证码校验通过后才会换取并保存登录态。")
    SmsCodeField(code, !busy) { code = it }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val submitted = code
            code = ""
            viewModel.pddVerifySms(submitted)
        },
        enabled = !busy && code.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (busy) "验证中…" else "验证并登录") }
}

@Composable
private fun PddQuizContent(
    quiz: ParcelQuizQuestion,
    state: ParcelLoginUiState,
    viewModel: ParcelLoginViewModel,
) {
    val multi = quiz.correctAnswerCnt > 1
    var single by remember(quiz.questionId, state.pddQuizOrder) { mutableStateOf<String?>(null) }
    var multiSet by remember(quiz.questionId, state.pddQuizOrder) { mutableStateOf(emptySet<String>()) }
    val selected: List<String> = if (multi) multiSet.toList() else listOfNotNull(single)
    val canSubmit = selected.isNotEmpty() &&
        (!multi || selected.size == quiz.correctAnswerCnt) && !state.busy

    Spacer(Modifier.height(8.dp))
    Text(
        text = quiz.desc.ifBlank { "请选择正确答案" } +
            if (multi) "（需选 ${quiz.correctAnswerCnt} 项）" else "（单选）",
        style = MaterialTheme.typography.titleMedium,
    )
    state.pddQuizMsg?.let { message ->
        Spacer(Modifier.height(4.dp))
        Text(
            text = message,
            color = if (state.pddQuizMsgIsError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Spacer(Modifier.height(8.dp))

    val toggle: (String) -> Unit = { key ->
        if (!state.busy) {
            if (multi) {
                multiSet = when {
                    key in multiSet -> multiSet - key
                    multiSet.size < quiz.correctAnswerCnt -> multiSet + key
                    else -> multiSet
                }
            } else {
                single = key
            }
        }
    }
    val allImages = quiz.options.values.isNotEmpty() &&
        quiz.options.values.all { it.startsWith("http", ignoreCase = true) }
    if (allImages) {
        val columns = 3
        quiz.options.entries.chunked(columns).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { (key, url) ->
                    val checked = if (multi) key in multiSet else single == key
                    val shape = RoundedCornerShape(AppRadii.Fine)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(shape)
                            .clickable(enabled = !state.busy) { toggle(key) },
                    ) {
                        QuizRemoteImage(
                            url = url,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                        if (checked) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(20.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "✓",
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(6.dp))
        }
    } else {
        quiz.options.forEach { (key, value) ->
            val checked = if (multi) key in multiSet else single == key
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AppRadii.Fine))
                    .clickable(enabled = !state.busy) { toggle(key) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (multi) {
                    Checkbox(checked = checked, onCheckedChange = null, enabled = !state.busy)
                } else {
                    RadioButton(selected = checked, onClick = null, enabled = !state.busy)
                }
                Spacer(Modifier.width(8.dp))
                if (value.startsWith("http", ignoreCase = true)) {
                    QuizRemoteImage(
                        url = value,
                        modifier = Modifier.weight(1f).height(96.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(value, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { viewModel.pddAnswerQuiz(selected) },
        enabled = canSubmit,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            when {
                state.busy -> "提交中…"
                multi -> "提交答案（${selected.size}/${quiz.correctAnswerCnt}）"
                else -> "提交答案"
            },
        )
    }
}

/** 纯 ZXing core 生成，不依赖 Coil；黑白像素直接写入 ARGB Bitmap。 */
private fun buildPddQrBitmap(content: String, size: Int): Bitmap {
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 1,
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    val black = android.graphics.Color.BLACK
    val white = android.graphics.Color.WHITE
    var offset = 0
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[offset++] = if (matrix.get(x, y)) black else white
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

// -------------------------------------------------------------------------
// 知识题图片：原生 HttpURLConnection + BitmapFactory，不引入图片库
// -------------------------------------------------------------------------

private sealed class QuizImageState {
    object Loading : QuizImageState()
    data class Ready(val bitmap: Bitmap) : QuizImageState()
    object Failed : QuizImageState()
}

@Composable
private fun QuizRemoteImage(
    url: String,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    var imageState by remember(url) { mutableStateOf<QuizImageState>(QuizImageState.Loading) }
    LaunchedEffect(url) {
        imageState = QuizImageState.Loading
        imageState = withContext(Dispatchers.IO) {
            val bitmap = runCatching { loadOfficialQuizImage(url) }.getOrNull()
            if (bitmap != null) QuizImageState.Ready(bitmap) else QuizImageState.Failed
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when (val current = imageState) {
            QuizImageState.Loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            QuizImageState.Failed -> Text(
                "图片加载失败",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is QuizImageState.Ready -> Image(
                bitmap = current.bitmap.asImageBitmap(),
                contentDescription = "选项图片",
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}

private const val QUIZ_IMAGE_LIMIT = 2 * 1024 * 1024

/** 只拉取白名单内官方图片；不跟随重定向（防跳内网），限 2 MiB 并降采样到约 1024px。 */
private fun loadOfficialQuizImage(rawUrl: String): Bitmap? {
    if (!ParcelWebPolicy.isAllowedPddImageUrl(rawUrl)) return null
    val u = Uri.parse(rawUrl)
    if (u.userInfo != null) return null
    var conn: HttpURLConnection? = null
    try {
        val c = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "image/avif,image/webp,image/*;q=0.8")
        }
        conn = c
        if (c.responseCode != HttpURLConnection.HTTP_OK) return null
        if (!c.contentType.orEmpty().startsWith("image/", ignoreCase = true)) return null
        if (c.contentLengthLong > QUIZ_IMAGE_LIMIT) return null
        val bytes = readQuizBytes(c.inputStream, QUIZ_IMAGE_LIMIT) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (sample < 16 && largest / sample > 1024) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    } catch (_: Exception) {
        return null
    } finally {
        conn?.disconnect()
    }
}

private fun readQuizBytes(input: InputStream, limit: Int): ByteArray? {
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (total + n > limit) return null
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}

// -------------------------------------------------------------------------
// 京东：短信（JS 桥只回传 vt）+ 手工 Cookie
// -------------------------------------------------------------------------

@Composable
private fun JdLoginContent(state: ParcelLoginUiState, viewModel: ParcelLoginViewModel) {
    val busy = state.busy
    val phone = state.jdPhoneInput
    var code by remember { mutableStateOf("") }
    LaunchedEffect(state.jdSmsSent) {
        if (!state.jdSmsSent) code = ""
    }
    var ptKey by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }

    SectionHint("短信登录：输入手机号 → 打开京东官方 JCAP 滑块 → 自动发送验证码。")
    PhoneField(phone, !busy, viewModel::jdUpdatePhone)
    Spacer(Modifier.height(8.dp))
    HyperSecondaryButton(
        onClick = {
            code = ""
            viewModel.jdPrepareSms(phone)
        },
        enabled = !busy && phone.length == 11,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (state.jdSmsSent) "重新进行滑块验证" else "进行滑块验证并获取验证码") }

    if (state.jdSmsSent) {
        Spacer(Modifier.height(10.dp))
        SmsCodeField(code, !busy) { code = it }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.jdVerifySms(code) },
            enabled = !busy && code.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "验证中…" else "验证并登录") }
    }

    HorizontalDivider(Modifier.padding(vertical = 14.dp))
    SectionHint("手工 Cookie 登录：从已登录的京东网页版获取 pt_key 与 pt_pin。凭据只保存到本机安全存储。")
    HyperTextField(
        value = ptKey,
        onValueChange = { ptKey = it },
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        singleLine = true,
        label = { Text("pt_key") },
        visualTransformation = PasswordVisualTransformation(),
    )
    Spacer(Modifier.height(8.dp))
    HyperTextField(
        value = pin,
        onValueChange = { pin = it },
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        singleLine = true,
        label = { Text("pt_pin") },
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val key = ptKey
            val name = pin
            ptKey = ""
            pin = ""
            viewModel.loginJd(key, name)
        },
        enabled = !busy && ptKey.isNotBlank() && pin.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("保存 Cookie 并登录") }
}

// -------------------------------------------------------------------------
// 顺丰：极验 v4 + MIMP 短信；手工 YJY-Auth JWT
// -------------------------------------------------------------------------

@Composable
private fun SfLoginContent(state: ParcelLoginUiState, viewModel: ParcelLoginViewModel) {
    val busy = state.busy
    val phone = state.sfPhoneInput
    var code by remember { mutableStateOf("") }
    LaunchedEffect(state.sfSmsSent) {
        if (!state.sfSmsSent) code = ""
    }
    var token by remember { mutableStateOf("") }

    SectionHint("短信登录：输入手机号 → 完成顺丰官方极验滑块 → 自动发送 MIMP 短信验证码。")
    PhoneField(phone, !busy, viewModel::sfUpdatePhone)
    Spacer(Modifier.height(8.dp))
    HyperSecondaryButton(
        onClick = {
            code = ""
            viewModel.sfStartCaptcha(phone)
        },
        enabled = !busy && phone.length == 11,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (state.sfSmsSent) "重新进行安全验证" else "进行安全验证并获取验证码") }

    if (state.sfSmsSent) {
        Spacer(Modifier.height(10.dp))
        SmsCodeField(code, !busy) { code = it }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.loginSfSms(code) },
            enabled = !busy && code.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "验证中…" else "验证并登录") }
    }

    HorizontalDivider(Modifier.padding(vertical = 14.dp))
    SectionHint("手工 YJY-Auth：粘贴顺丰 App 抓包得到的 YJY-Auth token；仅解析过期时间并尝试获取本地身份码静态段。")
    HyperTextField(
        value = token,
        onValueChange = { token = it },
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        singleLine = true,
        label = { Text("YJY-Auth token") },
        visualTransformation = PasswordVisualTransformation(),
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val submitted = token
            token = ""
            viewModel.loginSf(submitted)
        },
        enabled = !busy && token.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("保存 YJY-Auth 并登录") }
}

private fun maskIdentifier(value: String): String {
    val text = value.trim()
    if (text.isEmpty()) return "—"
    if (text.length <= 4) return "••••"
    return text.take(2) + "••••" + text.takeLast(2)
}
