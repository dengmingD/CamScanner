package com.example.pocketscan.feature.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.pocketscan.core.camera.CaptureSettings
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.imaging.AutoCropCache
import com.example.pocketscan.core.imaging.DocumentEdgeDetector
import com.example.pocketscan.core.imaging.IdCardComposer
import com.example.pocketscan.core.imaging.QualityChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

import com.example.pocketscan.core.model.PageFilter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureScreen(
    repository: DocumentRepository,
    documentId: Long,
    onCaptured: (Long, Long) -> Unit,
    onBack: () -> Unit,
    retakePageId: Long = -1L,
    onRetaken: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var flashMode by remember { mutableStateOf(CaptureSettings.loadFlash(context)) }
    var pixelKey by remember { mutableStateOf(CaptureSettings.loadPixelKey(context)) }
    val pixelOptions = remember(hasPermission) {
        if (hasPermission) CaptureSettings.pixelOptions(context) else emptyList()
    }
    val currentPixel = remember(pixelOptions, pixelKey) {
        CaptureSettings.resolve(pixelOptions, pixelKey)
    }
    var pixelMenuExpanded by remember { mutableStateOf(false) }
    var zoomValue by remember { mutableFloatStateOf(0f) }
    var previewScale by remember { mutableFloatStateOf(1f) }
    var previewOffset by remember { mutableStateOf(Offset.Zero) }
    var previewAreaSize by remember { mutableStateOf(IntSize.Zero) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusToken by remember { mutableStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }
    var pendingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pendingIssue by remember { mutableStateOf<QualityChecker.Issue?>(null) }
    var idCardMode by remember { mutableStateOf(false) }
    var idFront by remember { mutableStateOf<Bitmap?>(null) }
    var idHasFront by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(false) }
    var showLevel by remember { mutableStateOf(false) }
    var tiltAngle by remember { mutableFloatStateOf(0f) }

    // 水平仪：用重力传感器计算画面相对水平的倾角
    DisposableEffect(showLevel) {
        if (!showLevel) return@DisposableEffect onDispose { }
        val sensorManager =
            context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensorManager == null || sensor == null) {
            return@DisposableEffect onDispose { }
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val ax = event.values[0]
                val ay = event.values[1]
                tiltAngle = Math.toDegrees(
                    atan2(ax.toDouble(), ay.toDouble())
                ).toFloat()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    DisposableEffect(Unit) {
        onDispose {
            idFront?.recycle()
            idFront = null
        }
    }

    val saveCapture: (Bitmap) -> Unit = { rotated ->
        isSaving = true
        scope.launch {
            if (retakePageId > 0) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        repository.updatePageBitmap(
                            retakePageId,
                            rotated,
                            PageFilter.ORIGINAL
                        )
                    }
                }.onSuccess {
                    isSaving = false
                    onRetaken()
                }.onFailure { error ->
                    isSaving = false
                    snackbar.showSnackbar(error.message ?: "重拍失败")
                }
            } else {
            runCatching {
                val targetDocumentId = if (documentId > 0) {
                    documentId
                } else {
                    repository.createDocument(defaultTitle())
                }
                val pageId = repository.addPage(targetDocumentId, rotated)
                // 自动检测文档四角，交给编辑页作为初始裁剪框
                runCatching {
                    val corners = withContext(Dispatchers.Default) {
                        DocumentEdgeDetector.detect(rotated)
                    }
                    if (corners != null && corners.size == 4) {
                        AutoCropCache.put(pageId, corners)
                    }
                }
                targetDocumentId to pageId
            }.onSuccess { (savedDocumentId, pageId) ->
                isSaving = false
                onCaptured(savedDocumentId, pageId)
            }.onFailure { error ->
                isSaving = false
                snackbar.showSnackbar(error.message ?: "拍摄失败")
            }
            }
        }
    }

    /** 证件模式下先存正面，第二张与正面合成 A4 后再保存。 */
    val handleCaptured: (Bitmap) -> Unit = { bitmap ->
        if (!idCardMode) {
            saveCapture(bitmap)
        } else {
            val front = idFront
            if (front == null) {
                idFront = bitmap
                idHasFront = true
                isSaving = false
            } else {
                scope.launch {
                    runCatching {
                        val composed = withContext(Dispatchers.Default) {
                            IdCardComposer.compose(front, bitmap)
                        }
                        try {
                            val targetDocumentId = if (documentId > 0) {
                                documentId
                            } else {
                                repository.createDocument(idCardTitle())
                            }
                            val pageId = repository.addPage(targetDocumentId, composed)
                            targetDocumentId to pageId
                        } finally {
                            composed.recycle()
                        }
                    }.onSuccess { (savedDocumentId, pageId) ->
                        front.recycle()
                        bitmap.recycle()
                        idFront = null
                        idHasFront = false
                        isSaving = false
                        onCaptured(savedDocumentId, pageId)
                    }.onFailure { error ->
                        bitmap.recycle()
                        isSaving = false
                        snackbar.showSnackbar(error.message ?: "证件合成失败")
                    }
                }
            }
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView 模式支持缩放/平移变换
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (idCardMode) "拍摄身份证" else "拍摄文档") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        val next = flashMode.next()
                        flashMode = next
                        CaptureSettings.saveFlash(context, next)
                        scope.launch { snackbar.showSnackbar("闪光：${next.label}") }
                    }) {
                        Icon(
                            imageVector = flashIcon(flashMode),
                            contentDescription = "闪光：${flashMode.label}"
                        )
                    }
                    IconButton(onClick = { showGrid = !showGrid }) {
                        Icon(
                            Icons.Outlined.GridOn,
                            contentDescription = "网格线",
                            tint = if (showGrid) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    IconButton(onClick = { showLevel = !showLevel }) {
                        Icon(
                            Icons.Outlined.Straighten,
                            contentDescription = "水平仪",
                            tint = if (showLevel) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    if (pixelOptions.isNotEmpty()) {
                        Box {
                            TextButton(onClick = { pixelMenuExpanded = true }) {
                                Text(currentPixel?.label ?: "像素")
                            }
                            DropdownMenu(
                                expanded = pixelMenuExpanded,
                                onDismissRequest = { pixelMenuExpanded = false }
                            ) {
                                pixelOptions.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text("${option.label}  ${option.description}") },
                                        onClick = {
                                            CaptureSettings.savePixelKey(context, option.key)
                                            pixelKey = option.key
                                            pixelMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = {
                        if (idCardMode) {
                            idFront?.recycle()
                            idFront = null
                            idHasFront = false
                        }
                        idCardMode = !idCardMode
                    }) {
                        Text(if (idCardMode) "文档模式" else "证件模式")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasPermission) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("需要相机权限才能扫描文档")
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }) {
                        Text("授权相机")
                    }
                }
            } else {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = previewScale,
                            scaleY = previewScale,
                            translationX = previewOffset.x,
                            translationY = previewOffset.y
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { previewAreaSize = it }
                        .pointerInput(previewAreaSize, camera) {
                            detectTapGestures(
                                onDoubleTap = { point ->
                                    focusPoint = point
                                    focusToken++
                                    val factory = previewView.meteringPointFactory
                                    val meteringPoint = factory.createPoint(point.x, point.y)
                                    camera?.cameraControl?.startFocusAndMetering(
                                        FocusMeteringAction.Builder(
                                            meteringPoint,
                                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                        ).setAutoCancelDuration(2, TimeUnit.SECONDS).build()
                                    )
                                }
                            )
                        }
                        .pointerInput(previewAreaSize) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (previewScale * zoom).coerceIn(1f, 5f)
                                previewScale = newScale
                                previewOffset = if (newScale <= 1.001f) {
                                    Offset.Zero
                                } else {
                                    clampPreviewOffset(
                                        previewOffset + pan,
                                        newScale,
                                        previewAreaSize
                                    )
                                }
                                zoomValue = ((newScale - 1f) / 4f * 99f).coerceIn(0f, 99f)
                            }
                        }
                )
                focusPoint?.let { point ->
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = Color(0xFFFFEB3B),
                            radius = 34.dp.toPx(),
                            center = point,
                            style = Stroke(width = 2.dp.toPx())
                        )
                        drawCircle(
                            color = Color(0xFFFFEB3B),
                            radius = 4.dp.toPx(),
                            center = point
                        )
                    }
                }
                if (showGrid) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val color = Color.White.copy(alpha = 0.35f)
                        val stroke = 1.dp.toPx()
                        for (i in 1..2) {
                            val x = size.width * i / 3f
                            val y = size.height * i / 3f
                            drawLine(color, Offset(x, 0f), Offset(x, size.height), stroke)
                            drawLine(color, Offset(0f, y), Offset(size.width, y), stroke)
                        }
                    }
                }
                if (showLevel) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val leveled = abs(tiltAngle) < 1.5f
                        val color = if (leveled) Color(0xFF00E676) else Color.White
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val half = size.width * 0.32f
                        rotate(degrees = tiltAngle, pivot = center) {
                            drawLine(
                                color = color,
                                start = Offset(center.x - half, center.y),
                                end = Offset(center.x + half, center.y),
                                strokeWidth = 2.dp.toPx()
                            )
                            drawLine(
                                color = color,
                                start = Offset(center.x, center.y - 16.dp.toPx()),
                                end = Offset(center.x, center.y + 16.dp.toPx()),
                                strokeWidth = 2.dp.toPx()
                            )
                        }
                    }
                }
                LaunchedEffect(focusToken) {
                    if (focusPoint != null) {
                        delay(700)
                        focusPoint = null
                    }
                }
                if (idCardMode) {
                    IdCardGuideOverlay(hasFront = idHasFront)
                }
                LaunchedEffect(hasPermission, currentPixel) {
                    if (!hasPermission) return@LaunchedEffect
                    bindCamera(context, lifecycleOwner, previewView, currentPixel) { capture, cam ->
                        imageCapture = capture
                        camera = cam
                    }
                }
                LaunchedEffect(camera) {
                    zoomValue = 0f
                    previewScale = 1f
                    previewOffset = Offset.Zero
                }
                LaunchedEffect(camera, flashMode) {
                    camera?.cameraControl?.enableTorch(flashMode == CaptureSettings.Flash.TORCH)
                }
                LaunchedEffect(imageCapture, flashMode) {
                    imageCapture?.flashMode = when (flashMode) {
                        CaptureSettings.Flash.OFF -> ImageCapture.FLASH_MODE_OFF
                        CaptureSettings.Flash.AUTO -> ImageCapture.FLASH_MODE_AUTO
                        CaptureSettings.Flash.ON -> ImageCapture.FLASH_MODE_ON
                        CaptureSettings.Flash.TORCH -> ImageCapture.FLASH_MODE_OFF
                    }
                }
                if (camera != null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 112.dp)
                            .width(260.dp)
                            .background(Color(0x99000000), RoundedCornerShape(16.dp))
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = String.format(Locale.US, "×%.1f", previewScale),
                            color = Color.White
                        )
                        Slider(
                            value = zoomValue,
                            onValueChange = { value ->
                                zoomValue = value
                                val scale = 1f + value / 99f * 4f
                                previewScale = scale
                                previewOffset = if (scale <= 1.001f) {
                                    Offset.Zero
                                } else {
                                    clampPreviewOffset(
                                        previewOffset,
                                        scale,
                                        previewAreaSize
                                    )
                                }
                            },
                            valueRange = 0f..99f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Button(
                    onClick = {
                        val capture = imageCapture ?: return@Button
                        val captureScale = previewScale
                        val captureOffset = previewOffset
                        val captureArea = previewAreaSize
                        isSaving = true
                        capture.takePicture(
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val bitmap = image.toBitmap()
                                    val rotation = image.imageInfo.rotationDegrees
                                    image.close()
                                    scope.launch {
                                        runCatching {
                                            val rotated = rotateBitmap(bitmap, rotation)
                                            val framed = cropToPreview(
                                                bitmap = rotated,
                                                scale = captureScale,
                                                offset = captureOffset,
                                                viewSize = captureArea
                                            )
                                            // 画质检查：命中模糊/反光时不直接保存，先问用户
                                            val issue = withContext(Dispatchers.Default) {
                                                QualityChecker.check(framed)
                                            }
                                            if (issue == null) {
                                                handleCaptured(framed)
                                            } else {
                                                isSaving = false
                                                pendingBitmap = framed
                                                pendingIssue = issue
                                            }
                                        }.onFailure { error ->
                                            isSaving = false
                                            snackbar.showSnackbar(error.message ?: "拍摄失败")
                                        }
                                    }
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    isSaving = false
                                    scope.launch {
                                        snackbar.showSnackbar(exception.message ?: "拍摄失败")
                                    }
                                }
                            }
                        )
                    },
                    enabled = !isSaving,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp)
                        .size(72.dp),
                    shape = CircleShape
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("拍摄")
                    }
                }

                val issue = pendingIssue
                val pending = pendingBitmap
                if (issue != null && pending != null) {
                    AlertDialog(
                        onDismissRequest = {
                            pending.recycle()
                            pendingBitmap = null
                            pendingIssue = null
                        },
                        title = { Text("画质提示") },
                        text = { Text(issue.message) },
                        confirmButton = {
                            TextButton(onClick = {
                                pendingBitmap = null
                                pendingIssue = null
                                handleCaptured(pending)
                            }) {
                                Text("继续使用")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                pending.recycle()
                                pendingBitmap = null
                                pendingIssue = null
                            }) {
                                Text("重拍")
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun defaultTitle(): String =
    "扫描 " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

private fun idCardTitle(): String =
    "身份证 " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

/** 身份证取景框：1.58:1 的镂空区域 + 半透明遮罩。 */
@Composable
private fun IdCardGuideOverlay(hasFront: Boolean) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val horizontalMargin = 20.dp.toPx()
            val cardWidth = size.width - horizontalMargin * 2
            val cardHeight = cardWidth / 1.585f
            val topLimit = 72.dp.toPx()
            val bottomLimit = size.height - 150.dp.toPx()
            val centerY = (topLimit + bottomLimit) / 2f
            val top = (centerY - cardHeight / 2f).coerceAtLeast(topLimit)
            val left = (size.width - cardWidth) / 2f

            val scrim = Color(0x66000000)
            drawRect(scrim, Offset(0f, 0f), Size(size.width, top))
            drawRect(
                color = scrim,
                topLeft = Offset(0f, top + cardHeight),
                size = Size(size.width, size.height - top - cardHeight)
            )
            drawRect(scrim, Offset(0f, top), Size(left, cardHeight))
            drawRect(
                color = scrim,
                topLeft = Offset(left + cardWidth, top),
                size = Size(size.width - left - cardWidth, cardHeight)
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.9f),
                topLeft = Offset(left, top),
                size = Size(cardWidth, cardHeight),
                cornerRadius = CornerRadius(12.dp.toPx()),
                style = Stroke(width = 2.dp.toPx())
            )
        }
        Text(
            text = if (hasFront) "已拍摄人像面，请拍摄国徽面" else "请将身份证放入框内",
            color = Color.White,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 16.dp)
                .background(Color(0x99000000), RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

private fun bindCamera(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    pixel: CaptureSettings.PixelOption?,
    onReady: (ImageCapture, Camera) -> Unit
) {
    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener({
        runCatching {
            val provider = providerFuture.get()
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build()
                )
                .build()
                .also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            pixel?.let { option ->
                captureBuilder.setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                option.size,
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()
                )
            }
            val capture = captureBuilder.build()
            provider.unbindAll()
            val camera = provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                capture
            )
            onReady(capture, camera)
        }
    }, ContextCompat.getMainExecutor(context))
}

private fun flashIcon(mode: CaptureSettings.Flash): ImageVector = when (mode) {
    CaptureSettings.Flash.OFF -> Icons.Outlined.FlashOff
    CaptureSettings.Flash.AUTO -> Icons.Outlined.FlashAuto
    CaptureSettings.Flash.ON -> Icons.Outlined.FlashOn
    CaptureSettings.Flash.TORCH -> Icons.Outlined.Highlight
}

private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
    if (degrees == 0) return bitmap
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    val rotated = Bitmap.createBitmap(
        bitmap,
        0,
        0,
        bitmap.width,
        bitmap.height,
        matrix,
        true
    )
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}

/** 把拖拽偏移限制在放大后可移动的范围内，避免预览出现黑边。 */
private fun clampPreviewOffset(
    offset: Offset,
    scale: Float,
    viewSize: IntSize
): Offset {
    if (viewSize.width <= 0 || viewSize.height <= 0) return Offset.Zero
    val maxX = viewSize.width * (scale - 1f) / 2f
    val maxY = viewSize.height * (scale - 1f) / 2f
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY)
    )
}

/** 按预览的缩放与平移裁切拍摄结果，保证保存内容与取景一致。 */
private fun cropToPreview(
    bitmap: Bitmap,
    scale: Float,
    offset: Offset,
    viewSize: IntSize
): Bitmap {
    if (scale <= 1.001f || viewSize.width <= 0 || viewSize.height <= 0) return bitmap
    val cropWidth = (bitmap.width / scale).roundToInt().coerceAtLeast(1)
    val cropHeight = (bitmap.height / scale).roundToInt().coerceAtLeast(1)
    if (cropWidth >= bitmap.width && cropHeight >= bitmap.height) return bitmap

    val shiftX = offset.x / viewSize.width * cropWidth
    val shiftY = offset.y / viewSize.height * cropHeight
    val left = (bitmap.width / 2f - shiftX - cropWidth / 2f)
        .roundToInt()
        .coerceIn(0, bitmap.width - cropWidth)
    val top = (bitmap.height / 2f - shiftY - cropHeight / 2f)
        .roundToInt()
        .coerceIn(0, bitmap.height - cropHeight)

    val cropped = Bitmap.createBitmap(bitmap, left, top, cropWidth, cropHeight)
    if (cropped !== bitmap) bitmap.recycle()
    return cropped
}
