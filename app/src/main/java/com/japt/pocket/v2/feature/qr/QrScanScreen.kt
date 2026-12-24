package com.japt.pocket.v2.feature.qr

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.qr.QrDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

const val QR_SCAN_RESULT_KEY = "qr_scan_result_raw"
const val QR_SCAN_PURPOSE_KEY = "qr_scan_result_purpose"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun QrScanScreen(
    title: String,
    hint: String,
    onResult: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var cameraPermissionDenied by remember { mutableStateOf(false) }
    var statusTip by remember { mutableStateOf(hint) }
    var showManualDialog by remember { mutableStateOf(false) }
    var manualCode by remember { mutableStateOf("") }
    val delivered = remember { AtomicBoolean(false) }

    fun deliver(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        if (delivered.compareAndSet(false, true)) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onResult(clean)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        cameraPermissionDenied = !granted
    }
    val activity = context.findActivity()
    val cameraPermanentlyDenied = !hasCameraPermission && cameraPermissionDenied &&
        activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (delivered.get()) return@rememberLauncherForActivityResult
        scope.launch {
            if (delivered.get()) return@launch
            statusTip = "正在识别相册二维码…"
            val decoded = withContext(Dispatchers.Default) {
                runCatching {
                    val src = ImageDecoder.createSource(context.contentResolver, uri)
                    val bmp = ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    try {
                        QrDecoder.decodeBitmap(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }.getOrNull()
            }
            if (!decoded.isNullOrBlank() && !delivered.get()) {
                deliver(decoded)
            } else if (!delivered.get()) {
                statusTip = "未在图片中识别到二维码，请换张更清晰的图"
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) permLauncher.launch(Manifest.permission.CAMERA)
    }

    // 用户从系统设置授权后返回 App 时立即恢复预览，无需退出重进扫码页。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                hasCameraPermission = granted
                if (granted) cameraPermissionDenied = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val executor = remember { Executors.newSingleThreadExecutor() }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val disposed = remember { AtomicBoolean(false) }
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            runCatching { cameraProvider?.unbindAll() }
            executor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCameraPermission) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        val providerFuture = ProcessCameraProvider.getInstance(ctx)
                        providerFuture.addListener(
                            {
                                if (disposed.get()) return@addListener
                                runCatching {
                                    val provider = providerFuture.get()
                                    if (disposed.get()) return@runCatching
                                    cameraProvider = provider
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = surfaceProvider
                                    }
                                    val analysis = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                    analysis.setAnalyzer(executor) { imageProxy ->
                                        try {
                                            if (delivered.get() || disposed.get()) return@setAnalyzer
                                            val plane = imageProxy.planes.firstOrNull() ?: return@setAnalyzer
                                            val buf = plane.buffer
                                            val bytes = ByteArray(buf.remaining())
                                            buf.get(bytes)
                                            val text = QrDecoder.decodeCameraFrame(
                                                y = bytes,
                                                width = imageProxy.width,
                                                height = imageProxy.height,
                                                rowStride = plane.rowStride,
                                                rotationDegrees = imageProxy.imageInfo.rotationDegrees,
                                            )
                                            if (!text.isNullOrBlank() && !disposed.get()) {
                                                scope.launch(Dispatchers.Main) { deliver(text) }
                                            }
                                        } catch (_: Throwable) {
                                            // 退出释放瞬间忽略尾帧异常
                                        } finally {
                                            imageProxy.close()
                                        }
                                    }
                                    provider.unbindAll()
                                    camera = provider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis,
                                    )
                                }
                            },
                            ContextCompat.getMainExecutor(ctx),
                        )
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // 极净取景框与柔和激光扫描线
            ScannerOverlay(
                modifier = Modifier.fillMaxSize(),
                reduceMotion = reduceMotion,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (cameraPermanentlyDenied) {
                        "相机权限已被系统禁用"
                    } else {
                        "需要相机权限以扫描设备二维码"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (cameraPermanentlyDenied) {
                        "系统不再弹出授权框，请到“设置 → 应用 → 权限”开启相机；也可以直接用相册选图或手输设备码。"
                    } else {
                        "也可以直接点下方「相册选图」或「手输设备码」完成绑定。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                )
                Spacer(Modifier.height(18.dp))
                Button(onClick = {
                    if (cameraPermanentlyDenied) {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }
                            .onFailure { statusTip = "无法打开系统设置，请手动在应用权限中开启相机" }
                    } else {
                        permLauncher.launch(Manifest.permission.CAMERA)
                    }
                }) {
                    Text(if (cameraPermanentlyDenied) "去系统设置开启相机" else "授予相机权限")
                }
            }
        }

        // 顶部浮层返回与标题
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 视觉圆形保持 40dp，外层承担 48dp 的最小可点击目标。
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Surface(
                    onClick = onBack,
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // 底部提示 + 手电筒 / 相册 / 手输三按钮
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Pill),
                color = Color.Black.copy(alpha = 0.55f),
            ) {
                Text(
                    text = statusTip,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScannerCircleAction(
                    icon = if (torchOn) AppIcons.FlashOff else AppIcons.FlashOn,
                    label = if (torchOn) "关闭闪光" else "手电筒",
                    active = torchOn,
                    onClick = {
                        val next = !torchOn
                        torchOn = next
                        camera?.cameraControl?.enableTorch(next)
                    },
                )
                ScannerCircleAction(
                    icon = AppIcons.PhotoLibrary,
                    label = "相册选图",
                    active = false,
                    onClick = { galleryLauncher.launch("image/*") },
                )
                ScannerCircleAction(
                    icon = AppIcons.Edit,
                    label = "手输编号",
                    active = false,
                    onClick = { showManualDialog = true },
                )
            }
        }
    }

    if (showManualDialog) {
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("手动输入设备码 / 链接") },
            text = {
                HyperTextField(
                    value = manualCode,
                    onValueChange = { manualCode = it },
                    placeholder = { Text("输入设备 MAC / SN 或粘贴二维码内容") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showManualDialog = false
                        deliver(manualCode)
                    },
                    enabled = manualCode.isNotBlank(),
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ScannerCircleAction(
    icon: MorphGlyph,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (active) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.55f),
            contentColor = Color.White,
            modifier = Modifier.size(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                MorphIcon(icon, contentDescription = label, size = 22.dp, active = active)
            }
        }
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.88f))
    }
}

@Composable
private fun ScannerOverlay(
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
) {
    if (reduceMotion) {
        Canvas(modifier = modifier) {
            val boxSize = minOf(size.width, size.height) * 0.66f
            val left = (size.width - boxSize) / 2f
            val top = (size.height - boxSize) / 2.2f
            val radius = 24.dp.toPx()
            drawRoundRect(
                color = Color.White.copy(alpha = 0.72f),
                topLeft = Offset(left, top),
                size = Size(boxSize, boxSize),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "qr_scan_line")
    val lineFrac by transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "qr_line_y",
    )
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        val boxSize = minOf(size.width, size.height) * 0.66f
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2.2f
        val radius = 24.dp.toPx()

        drawRoundRect(
            color = Color.White.copy(alpha = 0.72f),
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = 2.dp.toPx()),
        )
        val y = top + boxSize * lineFrac
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, accent, Color.Transparent),
                startX = left + 16.dp.toPx(),
                endX = left + boxSize - 16.dp.toPx(),
            ),
            start = Offset(left + 16.dp.toPx(), y),
            end = Offset(left + boxSize - 16.dp.toPx(), y),
            strokeWidth = 2.5.dp.toPx(),
        )
    }
}
