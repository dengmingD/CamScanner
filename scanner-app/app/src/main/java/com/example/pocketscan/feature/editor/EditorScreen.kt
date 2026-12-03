package com.example.pocketscan.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.imaging.AutoCropCache
import com.example.pocketscan.core.imaging.CurveRectifier
import com.example.pocketscan.core.imaging.DocumentEdgeDetector
import com.example.pocketscan.core.imaging.PhotoEnhancer
import com.example.pocketscan.core.imaging.ShadowRemover
import com.example.pocketscan.core.model.PageFilter
import com.example.pocketscan.core.signature.SignatureStamper
import com.example.pocketscan.core.watermark.WatermarkConfig
import com.example.pocketscan.core.watermark.WatermarkStamper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class CropGeometry(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    repository: DocumentRepository,
    documentId: Long,
    pageId: Long,
    onBack: () -> Unit,
    onDone: () -> Unit
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, pageId) {
        value = withContext(Dispatchers.IO) { repository.loadPageBitmap(pageId) }
    }
    var filter by remember { mutableStateOf(PageFilter.ORIGINAL) }
    var saving by remember { mutableStateOf(false) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(pageId) {
        filter = repository.getPage(pageId)?.filter ?: PageFilter.ORIGINAL
    }

    val geometry = remember(bitmap, boxSize) {
        val bmp = bitmap ?: return@remember null
        if (boxSize == IntSize.Zero) return@remember null
        computeGeometry(bmp, boxSize)
    }
    // 拍照后自动检测到的角点（原图坐标），只取一次
    val detectedCorners = remember(pageId) { AutoCropCache.consume(pageId) }
    val points = remember(geometry, detectedCorners) {
        val g = geometry ?: return@remember mutableStateListOf<Offset>()
        val bmp = bitmap
        if (bmp != null && bmp.width > 0 && bmp.height > 0 &&
            detectedCorners != null && detectedCorners.size == 4
        ) {
            val scaleX = g.width / bmp.width
            val scaleY = g.height / bmp.height
            mutableStateListOf(
                *detectedCorners.map {
                    Offset(g.left + it.x * scaleX, g.top + it.y * scaleY)
                }.toTypedArray()
            )
        } else {
            mutableStateListOf(
                Offset(g.left + g.width * 0.08f, g.top + g.height * 0.08f),
                Offset(g.left + g.width * 0.92f, g.top + g.height * 0.08f),
                Offset(g.left + g.width * 0.92f, g.top + g.height * 0.92f),
                Offset(g.left + g.width * 0.08f, g.top + g.height * 0.92f)
            )
        }
    }
    var activePoint by remember { mutableStateOf(-1) }
    val previewFilter = remember(filter) { filter.toComposeColorFilter() }
    var detecting by remember { mutableStateOf(false) }
    var showSignaturePad by remember { mutableStateOf(false) }
    var signature by remember { mutableStateOf<Bitmap?>(null) }
    var showWatermark by remember { mutableStateOf(false) }
    var watermark by remember { mutableStateOf<WatermarkConfig?>(null) }
    val snackbar = remember { SnackbarHostState() }

    val runAutoDetect: () -> Unit = {
        val source = bitmap
        val g = geometry
        if (source != null && g != null && !detecting) {
            detecting = true
            scope.launch {
                val corners = withContext(Dispatchers.Default) {
                    DocumentEdgeDetector.detect(source)
                }
                detecting = false
                if (corners != null && corners.size == 4) {
                    val scaleX = g.width / source.width
                    val scaleY = g.height / source.height
                    points.clear()
                    points.addAll(
                        corners.map {
                            Offset(g.left + it.x * scaleX, g.top + it.y * scaleY)
                        }
                    )
                } else {
                    snackbar.showSnackbar("未识别到文档边框，请手动拖动四角")
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("调整与增强") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showWatermark = true },
                        enabled = !saving && bitmap != null
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.BrandingWatermark,
                            contentDescription = "水印",
                            tint = if (watermark != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    IconButton(
                        onClick = { showSignaturePad = true },
                        enabled = !saving && bitmap != null
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Gesture,
                            contentDescription = "签名",
                            tint = if (signature != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    TextButton(onClick = { runAutoDetect() }, enabled = !detecting) {
                        Text(if (detecting) "检测中…" else "自动检测")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageFilter.entries.forEach { item ->
                        FilterChip(
                            selected = filter == item,
                            onClick = { filter = item },
                            label = { Text(item.label) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val source = bitmap ?: return@Button
                        val g = geometry ?: return@Button
                        val currentPoints = points.toList()
                        saving = true
                        scope.launch {
                            runCatching {
                                val output = withContext(Dispatchers.Default) {
                                    var rendered = renderCropped(source, currentPoints, g, filter)
                                    val mark = watermark
                                    if (mark != null) {
                                        val marked = WatermarkStamper.stamp(rendered, mark)
                                        if (marked !== rendered) rendered.recycle()
                                        rendered = marked
                                    }
                                    val stamp = signature
                                    if (stamp != null) {
                                        val stamped = SignatureStamper.stamp(rendered, stamp)
                                        if (stamped !== rendered) rendered.recycle()
                                        rendered = stamped
                                    }
                                    rendered
                                }
                                repository.updatePageBitmap(pageId, output, filter)
                                output.recycle()
                                signature?.recycle()
                                signature = null
                                watermark = null
                            }.onSuccess {
                                saving = false
                                onDone()
                            }.onFailure {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving && bitmap != null && geometry != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (saving) "保存中" else "应用并保存")
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .onSizeChanged { boxSize = it },
            contentAlignment = Alignment.Center
        ) {
            val bmp = bitmap
            if (bmp == null) {
                CircularProgressIndicator()
            } else {
                val g = geometry
                if (g != null) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(g) {
                                detectDragGestures(
                                    onDragStart = { position ->
                                        activePoint = points.indexOfFirst {
                                            (it - position).getDistance() <= 64f
                                        }
                                    },
                                    onDragEnd = { activePoint = -1 },
                                    onDragCancel = { activePoint = -1 },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        if (activePoint in points.indices) {
                                            val next = points[activePoint] + dragAmount
                                            points[activePoint] = Offset(
                                                next.x.coerceIn(g.left, g.left + g.width),
                                                next.y.coerceIn(g.top, g.top + g.height)
                                            )
                                        }
                                    }
                                )
                            }
                    ) {
                        drawImage(
                            image = bmp.asImageBitmap(),
                            dstOffset = IntOffset(
                                g.left.roundToInt(),
                                g.top.roundToInt()
                            ),
                            dstSize = IntSize(
                                g.width.roundToInt(),
                                g.height.roundToInt()
                            ),
                            colorFilter = previewFilter
                        )
                        if (points.size == 4) {
                            val path = Path().apply {
                                moveTo(points[0].x, points[0].y)
                                lineTo(points[1].x, points[1].y)
                                lineTo(points[2].x, points[2].y)
                                lineTo(points[3].x, points[3].y)
                                close()
                            }
                            drawPath(
                                path = path,
                                color = Color.White,
                                style = Stroke(width = 2.dp.toPx())
                            )
                            points.forEach { point ->
                                drawCircle(
                                    color = Color.White,
                                    radius = 9.dp.toPx(),
                                    center = point
                                )
                                drawCircle(
                                    color = Color(0xFF0B3D6E),
                                    radius = 5.dp.toPx(),
                                    center = point
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSignaturePad) {
        SignaturePadDialog(
            onDismiss = { showSignaturePad = false },
            onConfirm = { bitmap ->
                signature?.recycle()
                signature = bitmap
                showSignaturePad = false
            }
        )
    }

    if (showWatermark) {
        WatermarkDialog(
            onDismiss = { showWatermark = false },
            onConfirm = { config ->
                watermark = config
                showWatermark = false
            }
        )
    }
}

private fun computeGeometry(bitmap: Bitmap, size: IntSize): CropGeometry {
    val boxW = size.width.toFloat()
    val boxH = size.height.toFloat()
    val imageAspect = bitmap.width.toFloat() / bitmap.height.toFloat()
    val boxAspect = boxW / boxH
    val width = if (boxAspect > imageAspect) boxH * imageAspect else boxW
    val height = if (boxAspect > imageAspect) boxH else boxW / imageAspect
    return CropGeometry(
        left = (boxW - width) / 2f,
        top = (boxH - height) / 2f,
        width = width,
        height = height
    )
}

private fun renderCropped(
    source: Bitmap,
    points: List<Offset>,
    geometry: CropGeometry,
    filter: PageFilter
): Bitmap {
    val scaleX = source.width / geometry.width
    val scaleY = source.height / geometry.height
    val crop = points.map {
        Offset(
            (it.x - geometry.left) * scaleX,
            (it.y - geometry.top) * scaleY
        )
    }
    val src = floatArrayOf(
        crop[0].x, crop[0].y,
        crop[1].x, crop[1].y,
        crop[2].x, crop[2].y,
        crop[3].x, crop[3].y
    )
    val dst = floatArrayOf(
        0f, 0f,
        source.width.toFloat(), 0f,
        source.width.toFloat(), source.height.toFloat(),
        0f, source.height.toFloat()
    )
    val matrix = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
    val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    AndroidCanvas(output).drawBitmap(
        source,
        matrix,
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    )
    // 透视矫正后把弯曲的左右边缘拉直
    val rectified = CurveRectifier.rectify(output)
    if (rectified !== output) output.recycle()
    val filtered = applyFilter(rectified, filter)
    if (filtered !== rectified) rectified.recycle()
    return filtered
}

/**
 * 魔法增强：提亮背景 + 提高对比，让纸面趋白、字迹趋黑，同时保留色彩。
 * 对应扫描全能王 ScannerEngine 的 ENHANCE_MODE_MAGIC_2(17)。
 */
private val MAGIC_MATRIX = floatArrayOf(
    1.22f, 0f, 0f, 0f, 14f,
    0f, 1.22f, 0f, 0f, 14f,
    0f, 0f, 1.22f, 0f, 14f,
    0f, 0f, 0f, 1f, 0f
)

/**
 * 去阴影的预览近似。Compose 的 ColorFilter 无法做光照归一化，
 * 真正算法在保存时由 [ShadowRemover] 执行，这里只保证观感接近「阴影被抹平」。
 */
/** 白板预览：灰度 + 提高对比，接近最终二值化观感。 */
private val WHITEBOARD_PREVIEW_MATRIX = floatArrayOf(
    0.36f, 0.708f, 0.132f, 0f, -12f,
    0.36f, 0.708f, 0.132f, 0f, -12f,
    0.36f, 0.708f, 0.132f, 0f, -12f,
    0f, 0f, 0f, 1f, 0f
)

private val DESHADOW_PREVIEW_MATRIX = floatArrayOf(
    1.05f, 0f, 0f, 0f, 26f,
    0f, 1.05f, 0f, 0f, 26f,
    0f, 0f, 1.05f, 0f, 26f,
    0f, 0f, 0f, 1f, 0f
)

private fun applyFilter(bitmap: Bitmap, filter: PageFilter): Bitmap = when (filter) {
    PageFilter.ORIGINAL -> bitmap
    PageFilter.GRAYSCALE -> PhotoEnhancer.binarize(bitmap)
    PageFilter.MAGIC -> PhotoEnhancer.enhanceMagic(bitmap)
    PageFilter.WHITEBOARD -> PhotoEnhancer.enhanceWhiteboard(bitmap)
    PageFilter.DESHADOW -> ShadowRemover.removeShadow(bitmap)
}

private fun PageFilter.toComposeColorFilter(): ColorFilter? = when (this) {
    PageFilter.ORIGINAL -> null
    PageFilter.GRAYSCALE -> ColorFilter.colorMatrix(
        ColorMatrix().apply { setToSaturation(0f) }
    )
    PageFilter.MAGIC -> ColorFilter.colorMatrix(ColorMatrix(MAGIC_MATRIX))
    PageFilter.WHITEBOARD -> ColorFilter.colorMatrix(ColorMatrix(WHITEBOARD_PREVIEW_MATRIX))
    PageFilter.DESHADOW -> ColorFilter.colorMatrix(ColorMatrix(DESHADOW_PREVIEW_MATRIX))
}
