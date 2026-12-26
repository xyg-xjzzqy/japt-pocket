package com.japt.pocket.v2.feature.charging

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingSliderPoint
import kotlin.math.roundToInt

/** “我的”闪开账号入口：保持和校园卡片一致的轻阴影与圆角，不把登录做成强制门槛。 */
@Composable
internal fun ChargingAccountCard(
    state: ChargingUiState,
    onLogin: () -> Unit,
    onRefreshAccount: () -> Unit,
    onRecharge: () -> Unit,
    onLogoutRequest: () -> Unit,
) {
    PrecisionSurface(
        shape = RoundedCornerShape(AppRadii.Modal),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(
                            AppIcons.AccountCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "闪开账号",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (state.loggedIn) {
                            maskChargingMobile(state.accountMobile) + " · 已登录"
                        } else {
                            "登录后可启动、停止充电与查看余额"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (state.loggedIn) {
                    TextButton(onClick = onLogoutRequest) { Text("退出") }
                } else {
                    Button(
                        onClick = onLogin,
                        shape = RoundedCornerShape(AppRadii.Nested),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("登录")
                    }
                }
            }
            if (state.loggedIn) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "充电余额",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        when {
                            state.accountLoading && state.accountBalanceYuan == null -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("查询中…", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            state.accountError != null && state.accountBalanceYuan == null -> {
                                Text(
                                    text = "余额暂不可用",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            else -> {
                                Text(
                                    text = state.accountBalanceYuan?.let { "¥${formatChargingMoney(it)}" } ?: "—",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                state.accountCouponBalanceYuan?.let { couponBalance ->
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "优惠/赠券余额 ¥${formatChargingMoney(couponBalance)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = onRefreshAccount,
                        enabled = !state.accountLoading,
                    ) {
                        if (state.accountLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                            Spacer(Modifier.width(5.dp))
                        }
                        Text("刷新")
                    }
                    Button(
                        onClick = onRecharge,
                        shape = RoundedCornerShape(AppRadii.Nested),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 15.dp, vertical = 8.dp),
                    ) {
                        MorphIcon(AppIcons.AccountBalanceWallet, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("充值")
                    }
                }
            }
        }
    }
}

/**
 * 闪开官方手机号验证登录。真实滑块必须由用户手动拖动；不内置任何打码、短信读取或绕过逻辑。
 * 界面只保留本人输入，不在关闭后回填验证码。
 */
internal fun canRefreshChargingCaptcha(login: ChargingLoginState): Boolean {
    if (login.captchaLoading || login.sliderVerifying) return false
    val awaitingManualVerification = login.sliderToken == null && !login.sliderVerified
    // 短信发送失败时保留当前票据供直接重试；若票据已被服务端消费或过期，
    // 也必须给用户一个主动换图的入口，不能卡在“已验证”状态反复失败。
    val smsFailedWithRetainedTicket = login.sliderToken != null && login.smsError != null
    return awaitingManualVerification || smsFailedWithRetainedTicket
}

@Composable
internal fun ChargingLoginDialog(
    login: ChargingLoginState,
    mobileHint: String?,
    onDismiss: () -> Unit,
    onRefreshCaptcha: () -> Unit,
    onVerifySlider: (ChargingSliderAnswer) -> Unit,
    onRequestSms: (String) -> Unit,
    onLogin: (mobile: String, code: String) -> Unit,
) {
    var mobile by remember { mutableStateOf(mobileHint.orEmpty()) }
    var code by remember { mutableStateOf("") }
    // 短信验证码与发送时的手机号绑定；发送后改手机号必须重新获取，不能拿旧号的验证码登录新号。
    var smsRequestedMobile by remember { mutableStateOf<String?>(null) }
    val busy = login.loggingIn || login.sendingSms
    val needsFreshSliderForResend = login.sliderToken == null &&
        login.sliderVerified &&
        login.smsMessage != null &&
        login.smsCooldownSeconds == 0 &&
        !login.sliderVerifying &&
        !login.captchaLoading
    val canSendSms = mobile.matches(Regex("^1\\d{10}$")) &&
        login.smsCooldownSeconds == 0 &&
        !login.sendingSms &&
        !login.loggingIn &&
        !login.sliderVerifying &&
        (login.sliderToken != null || needsFreshSliderForResend)
    val canLogin = mobile.matches(Regex("^1\\d{10}$")) &&
        smsRequestedMobile == mobile &&
        code.isNotBlank() &&
        login.smsMessage != null &&
        !login.loggingIn &&
        !login.sendingSms

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(
            shape = RoundedCornerShape(AppRadii.Sheet),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            shadowElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .widthIn(max = 520.dp)
                .heightIn(max = 720.dp),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            MorphIcon(
                                AppIcons.Smartphone,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("登录闪开账号", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "使用闪开官方手机号验证码",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss, enabled = !busy) {
                        MorphIcon(AppIcons.Close, contentDescription = "关闭登录")
                    }
                }

                if (!login.notice.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Nested),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = login.notice,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("1  手机号", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(7.dp))
                HyperTextField(
                    value = mobile,
                    onValueChange = { value -> mobile = value.filter(Char::isDigit).take(11) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("请输入 11 位手机号") },
                    leadingIcon = { MorphIcon(AppIcons.Smartphone, contentDescription = null) },
                    singleLine = true,
                    enabled = !busy,
                    shape = RoundedCornerShape(AppRadii.Container),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                )

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("2  安全验证", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    if (canRefreshChargingCaptcha(login)) {
                        HyperInlineAction(
                            onClick = onRefreshCaptcha,
                            enabled = !busy && !login.sliderVerifying,
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.primary,
                            textStyle = MaterialTheme.typography.labelMedium,
                        ) {
                            MorphIcon(AppIcons.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("换一张", maxLines = 1, softWrap = false)
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                when {
                    login.sliderToken != null -> {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MorphIcon(
                                    AppIcons.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        "人机验证通过",
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "现在可以获取短信验证码",
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }

                    login.sliderVerified && login.captcha == null -> {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MorphIcon(
                                    AppIcons.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        "人机验证已完成",
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "短信验证码已发送，无需重复验证",
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }

                    login.captchaLoading -> {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().height(132.dp),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.height(8.dp))
                                Text("正在获取图形验证…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    login.captcha != null -> {
                        ChargingSliderChallenge(
                            captcha = login.captcha,
                            enabled = !busy && !login.sliderVerifying,
                            verifying = login.sliderVerifying,
                            onVerify = onVerifySlider,
                        )
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    login.captchaError ?: "图形验证暂时不可用",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = onRefreshCaptcha) { Text("重新获取验证") }
                            }
                        }
                    }
                }
                if (!login.sliderError.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        login.sliderError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        smsRequestedMobile = mobile
                        onRequestSms(mobile)
                    },
                    enabled = canSendSms,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppRadii.Container),
                ) {
                    if (login.sendingSms) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text("正在发送验证码…")
                    } else {
                        val cooldown = login.smsCooldownSeconds
                        Text(
                            when {
                                cooldown > 0 -> "重新获取验证码（${cooldown}s）"
                                needsFreshSliderForResend -> "重新验证并获取验证码"
                                login.smsMessage != null -> "重新获取验证码"
                                else -> "获取短信验证码"
                            }
                        )
                    }
                }
                if (!login.smsError.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        login.smsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (!login.smsMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Control),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            login.smsMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                if (login.smsMessage != null) {
                    Spacer(Modifier.height(16.dp))
                    Text("3  输入短信验证码", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(7.dp))
                    HyperTextField(
                        value = code,
                        onValueChange = { value -> code = value.filter(Char::isDigit).take(6) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("请输入短信验证码") },
                        leadingIcon = { MorphIcon(AppIcons.Lock, contentDescription = null) },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(AppRadii.Container),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (canLogin) onLogin(mobile, code) }),
                    )
                    if (!login.loginError.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            login.loginError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { onLogin(mobile, code) },
                        enabled = canLogin,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(AppRadii.Container),
                    ) {
                        if (login.loggingIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text("正在登录…")
                        } else {
                            Text("登录闪开账号")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "使用闪开手机号验证码登录，不保存验证码。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChargingSliderChallenge(
    captcha: ChargingSliderCaptcha,
    enabled: Boolean,
    verifying: Boolean,
    onVerify: (ChargingSliderAnswer) -> Unit,
) {
    val background = remember(captcha.id) { decodeChargingImage(captcha.backgroundBase64) }
    val template = remember(captcha.id) { decodeChargingImage(captcha.templateBase64) }
    var containerWidth by remember(captcha.id) { mutableIntStateOf(0) }
    var containerHeight by remember(captcha.id) { mutableIntStateOf(0) }
    var sliderOffset by remember(captcha.id) { mutableFloatStateOf(0f) }
    val points = remember(captcha.id) { mutableStateListOf<ChargingSliderPoint>() }
    val scale = if (containerWidth > 0) containerWidth.toFloat() / captcha.backgroundWidth else 1f
    val maxOffset = (captcha.backgroundWidth - captcha.templateWidth).coerceAtLeast(0).toFloat()
    val density = LocalDensity.current
    val pieceWidth = with(density) { (captcha.templateWidth * scale).toDp() }
    val pieceHeight = with(density) { (captcha.templateHeight * scale).toDp() }

    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(captcha.backgroundWidth.toFloat() / captcha.backgroundHeight)
                .clip(RoundedCornerShape(AppRadii.Container))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .onSizeChanged {
                    containerWidth = it.width
                    containerHeight = it.height
                }
                .pointerInput(captcha.id, containerWidth, enabled, verifying) {
                    if (!enabled || verifying || containerWidth <= 0) return@pointerInput
                    var downPosition = Offset.Zero
                    detectDragGestures(
                        onDragStart = { position ->
                            points.clear()
                            sliderOffset = sliderOffset.coerceIn(0f, maxOffset)
                            downPosition = position
                            val now = System.currentTimeMillis()
                            points.add(
                                ChargingSliderPoint(
                                    x = 0,
                                    y = 0,
                                    type = "down",
                                    timestampMillis = now,
                                )
                            )
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            sliderOffset = (sliderOffset + dragAmount.x / scale).coerceIn(0f, maxOffset)
                            val now = maxOf(System.currentTimeMillis(), points.lastOrNull()?.timestampMillis ?: 0L)
                            // 官方 verify-code 组件的轨迹是相对按下点的位移（屏幕像素），不是图片内绝对坐标。
                            val relative = change.position - downPosition
                            points.add(
                                ChargingSliderPoint(
                                    x = relative.x.roundToInt(),
                                    y = relative.y.roundToInt(),
                                    type = "move",
                                    timestampMillis = now,
                                )
                            )
                        },
                        onDragEnd = {
                            if (sliderOffset >= 4f && points.isNotEmpty()) {
                                val last = points.last()
                                val now = maxOf(System.currentTimeMillis(), last.timestampMillis)
                                points.add(last.copy(type = "up", timestampMillis = now))
                                onVerify(
                                    ChargingSliderAnswer(
                                        captcha = captcha,
                                        points = points.toList(),
                                        renderedBackgroundWidth = containerWidth,
                                        renderedBackgroundHeight = containerHeight,
                                        renderedTemplateWidth = (captcha.templateWidth * scale).roundToInt(),
                                        renderedTemplateHeight = (captcha.templateHeight * scale).roundToInt(),
                                    )
                                )
                            } else {
                                sliderOffset = 0f
                                points.clear()
                            }
                        },
                        onDragCancel = {
                            sliderOffset = 0f
                            points.clear()
                        },
                    )
                },
        ) {
            if (background != null) {
                Image(
                    bitmap = background,
                    contentDescription = "图形验证码背景，按住拼图拖动对齐缺口",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (template != null) {
                Image(
                    bitmap = template,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .offset { IntOffset((sliderOffset * scale).roundToInt(), 0) }
                        .width(pieceWidth)
                        .height(pieceHeight),
                )
            }
            if (background == null || template == null) {
                Box(
                    modifier = Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "验证图片加载失败，请点“换一张”重试",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (verifying) {
                Box(
                    modifier = Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                }
            }
            if (!verifying && background != null && template != null) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.42f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp),
                ) {
                    Text(
                        "按住拼图向右拖动，对齐缺口后松手",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            "拼图位置不合适当前不会通过，可调整后再试或点“换一张”。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ChargingConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    busy: Boolean,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !busy,
                shape = RoundedCornerShape(AppRadii.Nested),
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

/**
 * 闪开未向第三方应用提供带签名的充值直达链接，明文 scheme 会被微信拒绝。
 * 因此只负责打开微信，由用户在其官方小程序内搜索并充值，不接触支付信息。
 */
internal const val OFFICIAL_CHARGING_MINI_PROGRAM_NAME = "闪开来电"
internal const val OFFICIAL_CHARGING_MINI_PROGRAM_SEARCH_GUIDE =
    "请复制名称，在微信搜索「闪开来电」官方小程序完成充值。"

@Composable
internal fun ChargingRechargeDialog(
    onOpenWeChat: () -> Unit,
    onCopyName: () -> Boolean,
    onDismiss: () -> Unit,
) {
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("请前往官方小程序充值", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(OFFICIAL_CHARGING_MINI_PROGRAM_SEARCH_GUIDE, style = MaterialTheme.typography.bodyMedium)
                HyperSecondaryButton(
                    onClick = { copied = onCopyName() },
                    shape = RoundedCornerShape(AppRadii.Nested),
                ) {
                    Text(
                        if (copied) {
                            "已复制「$OFFICIAL_CHARGING_MINI_PROGRAM_NAME」"
                        } else {
                            "复制小程序名称"
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onOpenWeChat, shape = RoundedCornerShape(AppRadii.Nested)) {
                Text("打开微信")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun decodeChargingImage(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    if (bytes.isEmpty()) return@runCatching null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

internal fun maskChargingMobile(mobile: String?): String {
    val value = mobile.orEmpty().trim()
    return if (value.length == 11) {
        "${value.take(3)}****${value.takeLast(4)}"
    } else if (value.length >= 4) {
        "尾号 ${value.takeLast(4)}"
    } else {
        "已登录"
    }
}

internal fun formatChargingMoney(value: Double): String =
    String.format(java.util.Locale.CHINA, "%.2f", value)

internal fun copyOfficialChargingMiniProgramName(context: Context): Boolean = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return false
    clipboard.setPrimaryClip(
        ClipData.newPlainText(OFFICIAL_CHARGING_MINI_PROGRAM_NAME, OFFICIAL_CHARGING_MINI_PROGRAM_NAME)
    )
    true
}.getOrDefault(false)

/** 只打开微信，不拼接未获官方配置的深链，也不调用任何支付接口。 */
internal fun openWeChatForOfficialRecharge(context: Context): Boolean {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE_NAME)
    if (launchIntent == null) {
        AppCenterHudBus.show("未找到微信，请先安装微信后再搜索闪开官方小程序")
        return false
    }
    return try {
        context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        AppCenterHudBus.show("暂时无法打开微信，请手动打开微信搜索闪开官方小程序")
        false
    }
}

private const val WECHAT_PACKAGE_NAME = "com.tencent.mm"
