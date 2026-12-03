package com.example.pocketscan.feature.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.imaging.AutoCropCache
import com.example.pocketscan.core.imaging.DocumentEdgeDetector
import com.example.pocketscan.core.imaging.IdCardComposer
import com.example.pocketscan.core.imaging.QualityChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureScreen(
    repository: DocumentRepository,
    documentId: Long,
    onCaptured: (Long, Long) -> Unit,
    onBack: () -> Unit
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
    var isSaving by remember { mutableStateOf(false) }
    var pendingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pendingIssue by remember { mutableStateOf<QualityChecker.Issue?>(null) }
    var idCardMode by remember { mutableStateOf(false) }
    var idFront by remember { mutableStateOf<Bitmap?>(null) }
    var idHasFront by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            idFront?.recycle()
            idFront = null
        }
    }

    val saveCapture: (Bitmap) -> Unit = { rotated ->
        isSaving = true
        scope.launch {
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
                    modifier = Modifier.fillMaxSize()
                )
                if (idCardMode) {
                    IdCardGuideOverlay(hasFront = idHasFront)
                }
                LaunchedEffect(Unit) {
                    bindCamera(context, lifecycleOwner, previewView) {
                        imageCapture = it
                    }
                }
                Button(
                    onClick = {
                        val capture = imageCapture ?: return@Button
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
                                            // 画质检查：命中模糊/反光时不直接保存，先问用户
                                            val issue = withContext(Dispatchers.Default) {
                                                QualityChecker.check(rotated)
                                            }
                                            if (issue == null) {
                                                handleCaptured(rotated)
                                            } else {
                                                isSaving = false
                                                pendingBitmap = rotated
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
    onReady: (ImageCapture) -> Unit
) {
    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener({
        runCatching {
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                capture
            )
            onReady(capture)
        }
    }, ContextCompat.getMainExecutor(context))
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
