package com.example.pocketscan.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.pocketscan.core.annotation.StrokeStamper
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private data class CropGeometry(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

private enum class DrawTool(val label: String) {
    PEN("画笔"),
    HIGHLIGHTER("荧光"),
    ERASER("橡皮"),
    WHITE("涂白"),
    LINE("直线"),
    ARROW("箭头"),
    RECT("矩形"),
    OVAL("椭圆"),
    MOSAIC("马赛克"),
    MOSAIC_RECT("马赛克框"),
    NOTE("便签"),
    STAMP("序号"),
    TEXT("文字"),
    SELECT("选择")
}

private val ANNOTATION_COLORS = listOf(
    Color(0xFF111111),
    Color(0xFFD32F2F),
    Color(0xFF1565C0),
    Color(0xFF2E7D32),
    Color(0xFFEF6C00),
    Color(0xFF6A1B9A),
    Color(0xFFF9A825)
)

private val EXTRA_COLORS = listOf(
    Color(0xFF37474F),
    Color(0xFF795548),
    Color(0xFFE91E63),
    Color(0xFF00ACC1),
    Color(0xFF7CB342),
    Color(0xFFFFB300),
    Color(0xFFFF7043),
    Color(0xFF8E24AA),
    Color(0xFF3949AB),
    Color(0xFF26A69A),
    Color(0xFF9E9E9E),
    Color(0xFFFFFFFF)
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
    var panning by remember { mutableStateOf(false) }
    var detecting by remember { mutableStateOf(false) }
    var showSignaturePad by remember { mutableStateOf(false) }
    var signature by remember { mutableStateOf<Bitmap?>(null) }
    var showWatermark by remember { mutableStateOf(false) }
    var watermark by remember { mutableStateOf<WatermarkConfig?>(null) }
    var drawingMode by remember { mutableStateOf(false) }
    var strokes by remember { mutableStateOf<List<StrokeStamper.Stroke>>(emptyList()) }
    var activeStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var activePressures by remember { mutableStateOf<List<Float>>(emptyList()) }
    var strokeColor by remember { mutableStateOf(Color(0xFF111111)) }
    var strokeWidthDp by remember { mutableStateOf(6f) }
    var drawTool by remember { mutableStateOf(DrawTool.PEN) }
    var shapeFilled by remember { mutableStateOf(false) }
    var shapeDashed by remember { mutableStateOf(false) }
    var textFont by remember { mutableStateOf(0) }
    var mosaicStrength by remember { mutableStateOf(1f) }
    var enhanceContrast by remember { mutableStateOf(1f) }
    var enhanceBrightness by remember { mutableStateOf(0f) }
    var showEnhanceDialog by remember { mutableStateOf(false) }
    var contrastDraft by remember { mutableStateOf(1f) }
    var brightnessDraft by remember { mutableStateOf(0f) }
    val previewFilter = remember(filter, enhanceContrast, enhanceBrightness) {
        filter.toComposeColorFilter(enhanceContrast, enhanceBrightness)
    }
    var undoStack by remember {
        mutableStateOf<List<List<StrokeStamper.Stroke>>>(emptyList())
    }
    var redoStack by remember {
        mutableStateOf<List<List<StrokeStamper.Stroke>>>(emptyList())
    }
    var eraserSnapshot by remember {
        mutableStateOf<List<StrokeStamper.Stroke>?>(null)
    }
    var pendingTextPosition by remember { mutableStateOf<Offset?>(null) }
    var showTextDialog by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }
    var editingTextIndex by remember { mutableStateOf(-1) }
    var selectedStrokeIndex by remember { mutableStateOf(-1) }
    var showColorPicker by remember { mutableStateOf(false) }
    var pickerColor by remember { mutableStateOf(Color(0xFF111111)) }
    var showWidthPicker by remember { mutableStateOf(false) }
    var widthDraft by remember { mutableStateOf(6f) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    LaunchedEffect(drawTool) { selectedStrokeIndex = -1 }
    val latestStrokes by rememberUpdatedState(strokes)
    var previewZoom by remember { mutableStateOf(1f) }
    var previewPan by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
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

    val requestExit: () -> Unit = {
        if (strokes.isNotEmpty() || signature != null || watermark != null) {
            showDiscardDialog = true
        } else {
            onBack()
        }
    }
    BackHandler { requestExit() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("调整与增强") },
                navigationIcon = {
                    IconButton(onClick = requestExit) {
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
                        onClick = {
                            drawingMode = !drawingMode
                            activeStroke = emptyList()
                            eraserSnapshot = null
                        },
                        enabled = !saving && bitmap != null
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Brush,
                            contentDescription = "手写",
                            tint = if (drawingMode || strokes.isNotEmpty()) {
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
                if (drawingMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DrawTool.entries.forEach { tool ->
                            FilterChip(
                                selected = drawTool == tool,
                                onClick = { drawTool = tool },
                                label = { Text(tool.label) }
                            )
                        }
                    }
                    val shapeTool = drawTool == DrawTool.RECT || drawTool == DrawTool.OVAL
                    val lineTool = drawTool == DrawTool.LINE || drawTool == DrawTool.ARROW
                    if (shapeTool || lineTool) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (shapeTool) {
                                FilterChip(
                                    selected = !shapeFilled,
                                    onClick = { shapeFilled = false },
                                    label = { Text("描边") }
                                )
                                FilterChip(
                                    selected = shapeFilled,
                                    onClick = { shapeFilled = true },
                                    label = { Text("填充") }
                                )
                            }
                            FilterChip(
                                selected = !shapeDashed,
                                onClick = { shapeDashed = false },
                                label = { Text("实线") }
                            )
                            FilterChip(
                                selected = shapeDashed,
                                onClick = { shapeDashed = true },
                                label = { Text("虚线") }
                            )
                        }
                    }
                    if (drawTool == DrawTool.TEXT) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                "默认" to 0,
                                "衬线" to 1,
                                "等宽" to 2
                            ).forEach { (label, font) ->
                                FilterChip(
                                    selected = textFont == font,
                                    onClick = { textFont = font },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                    if (drawTool == DrawTool.MOSAIC || drawTool == DrawTool.MOSAIC_RECT) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                "颗粒细" to 0.6f,
                                "颗粒中" to 1f,
                                "颗粒粗" to 1.8f
                            ).forEach { (label, scale) ->
                                FilterChip(
                                    selected = mosaicStrength == scale,
                                    onClick = { mosaicStrength = scale },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ANNOTATION_COLORS.forEach { color ->
                                val selected = strokeColor == color
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(color)
                                        .then(
                                            if (selected) {
                                                Modifier.border(
                                                    2.dp,
                                                    MaterialTheme.colorScheme.onSurface,
                                                    CircleShape
                                                )
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clickable { strokeColor = color }
                                )
                            }
                            TextButton(
                                onClick = {
                                    pickerColor = strokeColor
                                    showColorPicker = true
                                }
                            ) {
                                Text("调色")
                            }
                        }
                        TextButton(
                            onClick = {
                                if (undoStack.isNotEmpty()) {
                                    redoStack = redoStack + listOf(strokes)
                                    strokes = undoStack.last()
                                    undoStack = undoStack.dropLast(1)
                                }
                            },
                            enabled = undoStack.isNotEmpty()
                        ) {
                            Text("撤销")
                        }
                        TextButton(
                            onClick = {
                                if (redoStack.isNotEmpty()) {
                                    undoStack = undoStack + listOf(strokes)
                                    strokes = redoStack.last()
                                    redoStack = redoStack.dropLast(1)
                                }
                            },
                            enabled = redoStack.isNotEmpty()
                        ) {
                            Text("重做")
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                "细" to 3f,
                                "中" to 6f,
                                "粗" to 10f
                            ).forEach { (label, width) ->
                                FilterChip(
                                    selected = strokeWidthDp == width,
                                    onClick = { strokeWidthDp = width },
                                    label = { Text(label) }
                                )
                            }
                            TextButton(
                                onClick = {
                                    widthDraft = strokeWidthDp
                                    showWidthPicker = true
                                }
                            ) {
                                Text("线宽")
                            }
                        }
                        if (drawTool == DrawTool.SELECT) {
                            TextButton(
                                onClick = {
                                    val index = selectedStrokeIndex
                                    if (index in strokes.indices) {
                                        undoStack = undoStack + listOf(strokes)
                                        redoStack = emptyList()
                                        strokes = strokes.filterIndexed { i, _ ->
                                            i != index
                                        }
                                        selectedStrokeIndex = -1
                                    }
                                },
                                enabled = selectedStrokeIndex in strokes.indices
                            ) {
                                Text("删除")
                            }
                        } else {
                            TextButton(
                                onClick = {
                                    if (strokes.isNotEmpty()) {
                                        undoStack = undoStack + listOf(strokes)
                                        redoStack = emptyList()
                                        strokes = emptyList()
                                    }
                                },
                                enabled = strokes.isNotEmpty()
                            ) {
                                Text("清空")
                            }
                        }
                        Button(onClick = {
                            drawingMode = false
                            activeStroke = emptyList()
                            activePressures = emptyList()
                            eraserSnapshot = null
                        }) {
                            Text("完成手写")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PageFilter.entries.forEach { item ->
                            FilterChip(
                                selected = filter == item,
                                onClick = { filter = item },
                                label = { Text(item.label) }
                            )
                        }
                        TextButton(
                            onClick = {
                                contrastDraft = enhanceContrast
                                brightnessDraft = enhanceBrightness
                                showEnhanceDialog = true
                            }
                        ) {
                            Text("调节")
                        }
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
                                    var rendered = renderCropped(
                                        source,
                                        currentPoints,
                                        g,
                                        filter,
                                        enhanceContrast,
                                        enhanceBrightness
                                    )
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
                                    if (strokes.isNotEmpty()) {
                                        val mosaicStrokes = strokes.filter {
                                            it.shape == StrokeStamper.Shape.MOSAIC ||
                                                it.shape == StrokeStamper.Shape.MOSAIC_RECT
                                        }
                                        if (mosaicStrokes.isNotEmpty()) {
                                            val mosaicked = StrokeStamper.applyMosaic(
                                                page = rendered,
                                                strokes = mosaicStrokes,
                                                cropQuad = currentPoints,
                                                viewRect = RectF(
                                                    g.left,
                                                    g.top,
                                                    g.left + g.width,
                                                    g.top + g.height
                                                )
                                            )
                                            if (mosaicked !== rendered) rendered.recycle()
                                            rendered = mosaicked
                                        }
                                        val marked = StrokeStamper.stamp(
                                            page = rendered,
                                            strokes = strokes,
                                            cropQuad = currentPoints,
                                            viewRect = RectF(
                                                g.left,
                                                g.top,
                                                g.left + g.width,
                                                g.top + g.height
                                            )
                                        )
                                        if (marked !== rendered) rendered.recycle()
                                        rendered = marked
                                    }
                                    rendered
                                }
                                repository.updatePageBitmap(pageId, output, filter)
                                output.recycle()
                                signature?.recycle()
                                signature = null
                                watermark = null
                                strokes = emptyList()
                                undoStack = emptyList()
                                redoStack = emptyList()
                                drawingMode = false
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
                            .pointerInput(g, drawingMode) {
                                val center = Offset(size.width / 2f, size.height / 2f)
                                fun toBase(position: Offset): Offset = Offset(
                                    center.x + (position.x - center.x - previewPan.x) / previewZoom,
                                    center.y + (position.y - center.y - previewPan.y) / previewZoom
                                )
                                detectDragGestures(
                                    onDragStart = { position ->
                                        panning = false
                                        activePoint = -1
                                        if (!drawingMode) {
                                            val base = toBase(position)
                                            val hit = points.indexOfFirst {
                                                (it - base).getDistance() <= 64f / previewZoom
                                            }
                                            if (hit >= 0) {
                                                activePoint = hit
                                            } else if (previewZoom > 1.01f) {
                                                // 放大后单指拖动图片，靠近裁剪点时仍优先调裁剪
                                                panning = true
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        activePoint = -1
                                        panning = false
                                    },
                                    onDragCancel = {
                                        activePoint = -1
                                        panning = false
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        if (panning) {
                                            val maxX = g.width * (previewZoom - 1f) / 2f
                                            val maxY = g.height * (previewZoom - 1f) / 2f
                                            previewPan = Offset(
                                                (previewPan.x + dragAmount.x)
                                                    .coerceIn(-maxX, maxX),
                                                (previewPan.y + dragAmount.y)
                                                    .coerceIn(-maxY, maxY)
                                            )
                                        } else if (activePoint in points.indices) {
                                            val delta = dragAmount / previewZoom
                                            val next = points[activePoint] + delta
                                            points[activePoint] = Offset(
                                                next.x.coerceIn(g.left, g.left + g.width),
                                                next.y.coerceIn(g.top, g.top + g.height)
                                            )
                                        }
                                    }
                                )
                            }
                            .pointerInput(g, drawingMode) {
                                if (drawingMode) return@pointerInput
                                detectTwoFingerZoom { panChange, zoomChange ->
                                    val newZoom = (previewZoom * zoomChange).coerceIn(1f, 4f)
                                    val maxX = g.width * (newZoom - 1f) / 2f
                                    val maxY = g.height * (newZoom - 1f) / 2f
                                    previewZoom = newZoom
                                    previewPan = if (newZoom <= 1.001f) {
                                        Offset.Zero
                                    } else {
                                        Offset(
                                            (previewPan.x + panChange.x).coerceIn(-maxX, maxX),
                                            (previewPan.y + panChange.y).coerceIn(-maxY, maxY)
                                        )
                                    }
                                }
                            }
                    ) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        fun tx(x: Float) = center.x + (x - center.x) * previewZoom + previewPan.x
                        fun ty(y: Float) = center.y + (y - center.y) * previewZoom + previewPan.y
                        val dstLeft = tx(g.left)
                        val dstTop = ty(g.top)
                        val dstWidth = g.width * previewZoom
                        val dstHeight = g.height * previewZoom
                        drawImage(
                            image = bmp.asImageBitmap(),
                            dstOffset = IntOffset(
                                dstLeft.roundToInt(),
                                dstTop.roundToInt()
                            ),
                            dstSize = IntSize(
                                dstWidth.roundToInt(),
                                dstHeight.roundToInt()
                            ),
                            colorFilter = previewFilter
                        )
                        if (points.size == 4) {
                            val path = Path().apply {
                                moveTo(tx(points[0].x), ty(points[0].y))
                                lineTo(tx(points[1].x), ty(points[1].y))
                                lineTo(tx(points[2].x), ty(points[2].y))
                                lineTo(tx(points[3].x), ty(points[3].y))
                                close()
                            }
                            drawPath(
                                path = path,
                                color = Color.White,
                                style = Stroke(width = 2.dp.toPx())
                            )
                            points.forEach { point ->
                                val handle = Offset(tx(point.x), ty(point.y))
                                drawCircle(
                                    color = Color.White,
                                    radius = 9.dp.toPx(),
                                    center = handle
                                )
                                drawCircle(
                                    color = Color(0xFF0B3D6E),
                                    radius = 5.dp.toPx(),
                                    center = handle
                                )
                            }
                        }
                    }
                    if (previewZoom > 1.01f) {
                        Text(
                            text = "×%.1f".format(previewZoom),
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(16.dp)
                                .background(Color(0x99000000), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    if (drawingMode) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(drawingMode, strokeColor, strokeWidthDp, drawTool) {
                                    if (drawTool == DrawTool.TEXT ||
                                        drawTool == DrawTool.NOTE ||
                                        drawTool == DrawTool.STAMP ||
                                        drawTool == DrawTool.SELECT
                                    ) {
                                        return@pointerInput
                                    }
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    fun toBase(position: Offset): Offset = Offset(
                                        center.x + (position.x - center.x - previewPan.x) / previewZoom,
                                        center.y + (position.y - center.y - previewPan.y) / previewZoom
                                    )
                                    fun shapeForTool(): StrokeStamper.Shape = when (drawTool) {
                                        DrawTool.LINE -> StrokeStamper.Shape.LINE
                                        DrawTool.ARROW -> StrokeStamper.Shape.ARROW
                                        DrawTool.RECT -> StrokeStamper.Shape.RECT
                                        DrawTool.OVAL -> StrokeStamper.Shape.OVAL
                                        DrawTool.MOSAIC -> StrokeStamper.Shape.MOSAIC
                                        DrawTool.MOSAIC_RECT -> StrokeStamper.Shape.MOSAIC_RECT
                                        else -> StrokeStamper.Shape.FREEHAND
                                    }
                                    fun commit(points: List<Offset>) {
                                        if (points.size < 2) return
                                        val highlighter = drawTool == DrawTool.HIGHLIGHTER
                                        val mosaic = drawTool == DrawTool.MOSAIC
                                        val mosaicRect = drawTool == DrawTool.MOSAIC_RECT
                                        val white = drawTool == DrawTool.WHITE
                                        val widthFactor = when {
                                            highlighter -> 2.2f
                                            mosaic -> 4f
                                            white -> 6f
                                            else -> 1f
                                        }
                                        val widthBase = with(density) {
                                            strokeWidthDp.dp.toPx()
                                        } / previewZoom * widthFactor
                                        val color = when {
                                            highlighter -> strokeColor.copy(alpha = 0.35f).toArgb()
                                            mosaic || mosaicRect -> 0xFF606060.toInt()
                                            white -> 0xFFFFFFFF.toInt()
                                            else -> strokeColor.toArgb()
                                        }
                                        undoStack = undoStack + listOf(strokes)
                                        redoStack = emptyList()
                                        strokes = strokes + StrokeStamper.Stroke(
                                            points = points,
                                            color = color,
                                            width = widthBase,
                                            shape = shapeForTool(),
                                            filled = shapeFilled &&
                                                (drawTool == DrawTool.RECT ||
                                                    drawTool == DrawTool.OVAL),
                                            mosaicScale = if (mosaic || mosaicRect) {
                                                mosaicStrength
                                            } else {
                                                1f
                                            },
                                            dashed = shapeDashed &&
                                                (drawTool == DrawTool.LINE ||
                                                    drawTool == DrawTool.ARROW ||
                                                    drawTool == DrawTool.RECT ||
                                                    drawTool == DrawTool.OVAL),
                                            pressures = if (drawTool == DrawTool.PEN) {
                                                activePressures.take(points.size)
                                            } else {
                                                emptyList()
                                            }
                                        )
                                    }
                                    detectDragGestures(
                                        onDragStart = { position ->
                                            if (drawTool == DrawTool.ERASER) {
                                                eraserSnapshot = strokes
                                                activeStroke = emptyList()
                                            } else {
                                                eraserSnapshot = null
                                                activeStroke = listOf(toBase(position))
                                                activePressures = listOf(1f)
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val base = toBase(change.position)
                                            when (drawTool) {
                                                DrawTool.ERASER -> {
                                                    val radius = (18.dp.toPx() +
                                                        strokeWidthDp.dp.toPx()) / previewZoom
                                                    val filtered = strokes.filterNot {
                                                        hitTestStroke(it, base, radius)
                                                    }
                                                    if (filtered.size != strokes.size) {
                                                        strokes = filtered
                                                    }
                                                }
                                                DrawTool.LINE,
                                                DrawTool.ARROW -> {
                                                    if (activeStroke.isNotEmpty()) {
                                                        val start = activeStroke.first()
                                                        activeStroke = listOf(
                                                            start,
                                                            snapEndPoint(start, base)
                                                        )
                                                    }
                                                }
                                                DrawTool.RECT,
                                                DrawTool.OVAL,
                                                DrawTool.MOSAIC_RECT -> {
                                                    if (activeStroke.isNotEmpty()) {
                                                        activeStroke = listOf(
                                                            activeStroke.first(),
                                                            base
                                                        )
                                                    }
                                                }
                                                else -> {
                                                    activeStroke = activeStroke + base
                                                    activePressures =
                                                        activePressures + change.pressure
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            when (drawTool) {
                                                DrawTool.ERASER -> {
                                                    val snapshot = eraserSnapshot
                                                    if (snapshot != null &&
                                                        snapshot.size != strokes.size
                                                    ) {
                                                        undoStack = undoStack + listOf(snapshot)
                                                        redoStack = emptyList()
                                                    }
                                                    eraserSnapshot = null
                                                }
                                                DrawTool.LINE,
                                                DrawTool.ARROW,
                                                DrawTool.RECT,
                                                DrawTool.OVAL,
                                                DrawTool.MOSAIC_RECT -> {
                                                    commit(activeStroke)
                                                    activeStroke = emptyList()
                                                    activePressures = emptyList()
                                                }
                                                else -> {
                                                    commit(activeStroke)
                                                    activeStroke = emptyList()
                                                    activePressures = emptyList()
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            activeStroke = emptyList()
                                            activePressures = emptyList()
                                            eraserSnapshot = null
                                        }
                                    )
                                }
                                .pointerInput(drawTool, strokes) {
                                    if (drawTool != DrawTool.TEXT &&
                                        drawTool != DrawTool.NOTE
                                    ) {
                                        return@pointerInput
                                    }
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    detectTapGestures { position ->
                                        val base = Offset(
                                            center.x + (position.x - center.x - previewPan.x) /
                                                previewZoom,
                                            center.y + (position.y - center.y - previewPan.y) /
                                                previewZoom
                                        )
                                        val hitIndex = strokes.indexOfLast { stroke ->
                                            stroke.points.isNotEmpty() &&
                                                when (stroke.shape) {
                                                    StrokeStamper.Shape.TEXT ->
                                                        isPointOnText(stroke, base)
                                                    StrokeStamper.Shape.NOTE ->
                                                        isPointOnNote(stroke, base)
                                                    else -> false
                                                }
                                        }
                                        if (hitIndex >= 0) {
                                            val target = strokes[hitIndex]
                                            editingTextIndex = hitIndex
                                            pendingTextPosition = target.points.first()
                                            textInput = target.text
                                        } else {
                                            editingTextIndex = -1
                                            pendingTextPosition = base
                                            textInput = ""
                                        }
                                        showTextDialog = true
                                    }
                                }
                                .pointerInput(drawTool, previewZoom, previewPan) {
                                    if (drawTool != DrawTool.TEXT &&
                                        drawTool != DrawTool.NOTE
                                    ) {
                                        return@pointerInput
                                    }
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    fun toBase(position: Offset): Offset = Offset(
                                        center.x + (position.x - center.x - previewPan.x) /
                                            previewZoom,
                                        center.y + (position.y - center.y - previewPan.y) /
                                            previewZoom
                                    )
                                    var moveIndex = -1
                                    var moveSnapshot: List<StrokeStamper.Stroke>? = null
                                    var moved = false
                                    detectDragGestures(
                                        onDragStart = { position ->
                                            val base = toBase(position)
                                            moveIndex = latestStrokes.indexOfLast { stroke ->
                                                stroke.points.isNotEmpty() &&
                                                    when (stroke.shape) {
                                                        StrokeStamper.Shape.TEXT ->
                                                            isPointOnText(stroke, base)
                                                        StrokeStamper.Shape.NOTE ->
                                                            isPointOnNote(stroke, base)
                                                        else -> false
                                                    }
                                            }
                                            if (moveIndex >= 0) {
                                                moveSnapshot = latestStrokes
                                                moved = false
                                            }
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            if (moveIndex in latestStrokes.indices) {
                                                val delta = dragAmount / previewZoom
                                                val origin = latestStrokes[moveIndex].points.first()
                                                val target = Offset(
                                                    origin.x + delta.x,
                                                    origin.y + delta.y
                                                )
                                                strokes = latestStrokes.mapIndexed {
                                                        index, stroke ->
                                                    if (index == moveIndex) {
                                                        stroke.copy(points = listOf(target))
                                                    } else {
                                                        stroke
                                                    }
                                                }
                                                moved = true
                                            }
                                        },
                                        onDragEnd = {
                                            val snapshot = moveSnapshot
                                            if (moved && snapshot != null && snapshot != strokes) {
                                                undoStack = undoStack + listOf(snapshot)
                                                redoStack = emptyList()
                                            }
                                            moveIndex = -1
                                            moveSnapshot = null
                                            moved = false
                                        },
                                        onDragCancel = {
                                            moveIndex = -1
                                            moveSnapshot = null
                                            moved = false
                                        }
                                    )
                                }
                                .pointerInput(drawTool, strokes, previewZoom, previewPan) {
                                    if (drawTool != DrawTool.STAMP) return@pointerInput
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    detectTapGestures { position ->
                                        val base = Offset(
                                            center.x + (position.x - center.x - previewPan.x) /
                                                previewZoom,
                                            center.y + (position.y - center.y - previewPan.y) /
                                                previewZoom
                                        )
                                        val lastNumber = strokes
                                            .filter { it.shape == StrokeStamper.Shape.STAMP }
                                            .maxOfOrNull { it.text.toIntOrNull() ?: 0 } ?: 0
                                        undoStack = undoStack + listOf(strokes)
                                        redoStack = emptyList()
                                        strokes = strokes + StrokeStamper.Stroke(
                                            points = listOf(base),
                                            color = strokeColor.toArgb(),
                                            width = with(density) {
                                                strokeWidthDp.dp.toPx()
                                            } / previewZoom * 3f,
                                            shape = StrokeStamper.Shape.STAMP,
                                            text = (lastNumber + 1).toString()
                                        )
                                    }
                                }
                                .pointerInput(drawTool, strokes) {
                                    if (drawTool != DrawTool.SELECT) return@pointerInput
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    fun toBase(position: Offset): Offset = Offset(
                                        center.x + (position.x - center.x - previewPan.x) /
                                            previewZoom,
                                        center.y + (position.y - center.y - previewPan.y) /
                                            previewZoom
                                    )
                                    val tolerance = with(density) { 16.dp.toPx() } / previewZoom
                                    detectTapGestures { position ->
                                        val base = toBase(position)
                                        selectedStrokeIndex = strokes.indexOfLast {
                                            hitTestStroke(it, base, tolerance)
                                        }
                                    }
                                }
                                .pointerInput(drawTool, previewZoom, previewPan) {
                                    if (drawTool != DrawTool.SELECT) return@pointerInput
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    fun toBase(position: Offset): Offset = Offset(
                                        center.x + (position.x - center.x - previewPan.x) /
                                            previewZoom,
                                        center.y + (position.y - center.y - previewPan.y) /
                                            previewZoom
                                    )
                                    val tolerance = with(density) { 16.dp.toPx() } /
                                        previewZoom
                                    val handleTolerance = with(density) {
                                        22.dp.toPx()
                                    } / previewZoom
                                    awaitEachGesture {
                                        val down = awaitFirstDown()
                                        val base = toBase(down.position)
                                        val current = latestStrokes.getOrNull(
                                            selectedStrokeIndex
                                        )
                                        var handleIndex = -1
                                        if (current != null &&
                                            isResizableShape(current.shape) &&
                                            current.points.size >= 2
                                        ) {
                                            if ((current.points.first() - base)
                                                    .getDistance() <= handleTolerance
                                            ) {
                                                handleIndex = 0
                                            } else if ((current.points.last() - base)
                                                    .getDistance() <= handleTolerance
                                            ) {
                                                handleIndex = current.points.lastIndex
                                            }
                                        }
                                        val index = if (handleIndex >= 0) {
                                            selectedStrokeIndex
                                        } else {
                                            latestStrokes.indexOfLast {
                                                hitTestStroke(it, base, tolerance)
                                            }.also { selectedStrokeIndex = it }
                                        }
                                        if (index < 0 || index !in latestStrokes.indices) {
                                            waitForUpOrCancellation()
                                            return@awaitEachGesture
                                        }
                                        val snapshot = latestStrokes
                                        var transformed = false
                                        var pastSlop = false
                                        var slopMotion = 0f
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            if (event.changes.none { it.pressed }) break
                                            val pan = event.calculatePan()
                                            val zoom = event.calculateZoom()
                                            val rotation = event.calculateRotation()
                                            if (!pastSlop) {
                                                val minSide = minOf(
                                                    size.width,
                                                    size.height
                                                ).toFloat()
                                                slopMotion += pan.getDistance() +
                                                    abs(1f - zoom) * minSide +
                                                    abs(rotation) * minSide
                                                if (slopMotion >
                                                    viewConfiguration.touchSlop
                                                ) {
                                                    pastSlop = true
                                                }
                                            }
                                            if (pastSlop &&
                                                index in latestStrokes.indices
                                            ) {
                                                if (handleIndex >= 0) {
                                                    val pointer = event.changes
                                                        .firstOrNull { it.pressed }
                                                    if (pointer != null) {
                                                        val target = latestStrokes[index]
                                                        val points = target.points
                                                            .toMutableList()
                                                        points[handleIndex] = toBase(
                                                            pointer.position
                                                        )
                                                        strokes = latestStrokes
                                                            .mapIndexed { i, stroke ->
                                                                if (i == index) {
                                                                    target.copy(
                                                                        points = points
                                                                    )
                                                                } else {
                                                                    stroke
                                                                }
                                                            }
                                                        transformed = true
                                                        event.changes.forEach {
                                                            it.consume()
                                                        }
                                                    }
                                                } else {
                                                    val pivot = toBase(
                                                        event.calculateCentroid(
                                                            useCurrent = true
                                                        )
                                                    )
                                                    val updated = transformStroke(
                                                        latestStrokes[index],
                                                        pivot,
                                                        pan / previewZoom,
                                                        zoom,
                                                        rotation
                                                    )
                                                    strokes = latestStrokes.mapIndexed {
                                                            i, stroke ->
                                                        if (i == index) updated else stroke
                                                    }
                                                    transformed = true
                                                    event.changes.forEach {
                                                        it.consume()
                                                    }
                                                }
                                            }
                                        }
                                        if (transformed) {
                                            undoStack = undoStack + listOf(snapshot)
                                            redoStack = emptyList()
                                        }
                                    }
                                }
                        ) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            fun tx(x: Float) =
                                center.x + (x - center.x) * previewZoom + previewPan.x
                            fun ty(y: Float) =
                                center.y + (y - center.y) * previewZoom + previewPan.y
                            fun drawStroke(
                                points: List<Offset>,
                                color: Color,
                                widthBase: Float,
                                shape: StrokeStamper.Shape,
                                text: String = "",
                                filled: Boolean = false,
                                dashed: Boolean = false,
                                fontFamily: Int = 0,
                                noteColor: Int = 0,
                                pressures: List<Float> = emptyList()
                            ) {
                                if (points.isEmpty() ||
                                    (shape != StrokeStamper.Shape.TEXT &&
                                        shape != StrokeStamper.Shape.NOTE &&
                                        shape != StrokeStamper.Shape.STAMP &&
                                        points.size < 2)
                                ) {
                                    return
                                }
                                val width = widthBase * previewZoom
                                val start = Offset(tx(points[0].x), ty(points[0].y))
                                val end = Offset(
                                    tx(points.last().x),
                                    ty(points.last().y)
                                )
                                when (shape) {
                                    StrokeStamper.Shape.FREEHAND,
                                    StrokeStamper.Shape.MOSAIC -> {
                                        val variable = shape == StrokeStamper.Shape.FREEHAND &&
                                            pressures.size == points.size &&
                                            pressures.distinct().size > 1
                                        if (variable) {
                                            for (index in 1 until points.size) {
                                                val pressure = (
                                                    (pressures[index - 1] +
                                                        pressures[index]) / 2f
                                                    ).coerceIn(0.3f, 1.8f)
                                                drawLine(
                                                    color = color,
                                                    start = Offset(
                                                        tx(points[index - 1].x),
                                                        ty(points[index - 1].y)
                                                    ),
                                                    end = Offset(
                                                        tx(points[index].x),
                                                        ty(points[index].y)
                                                    ),
                                                    strokeWidth = width * pressure,
                                                    cap = StrokeCap.Round
                                                )
                                            }
                                        } else {
                                            val path = Path().apply {
                                                moveTo(start.x, start.y)
                                                if (points.size == 2) {
                                                    lineTo(
                                                        tx(points[1].x),
                                                        ty(points[1].y)
                                                    )
                                                } else {
                                                    // 二次贝塞尔经过点中点，消除采样折角
                                                    for (index in 1 until points.size - 1) {
                                                        val px = tx(points[index].x)
                                                        val py = ty(points[index].y)
                                                        val nx = tx(points[index + 1].x)
                                                        val ny = ty(points[index + 1].y)
                                                        quadraticBezierTo(
                                                            px,
                                                            py,
                                                            (px + nx) / 2f,
                                                            (py + ny) / 2f
                                                        )
                                                    }
                                                    lineTo(
                                                        tx(points.last().x),
                                                        ty(points.last().y)
                                                    )
                                                }
                                            }
                                            drawPath(
                                                path = path,
                                                color = color,
                                                style = Stroke(
                                                    width = width,
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                        }
                                    }
                                    StrokeStamper.Shape.LINE,
                                    StrokeStamper.Shape.ARROW -> {
                                        val dash = if (dashed) {
                                            PathEffect.dashPathEffect(
                                                floatArrayOf(width * 2f, width * 2f),
                                                0f
                                            )
                                        } else {
                                            null
                                        }
                                        drawLine(
                                            color = color,
                                            start = start,
                                            end = end,
                                            strokeWidth = width,
                                            cap = StrokeCap.Round,
                                            pathEffect = dash
                                        )
                                        if (shape == StrokeStamper.Shape.ARROW) {
                                            val angle = atan2(
                                                end.y - start.y,
                                                end.x - start.x
                                            )
                                            val head = (width * 4f).coerceAtLeast(12f)
                                            val spread = 0.5f
                                            drawLine(
                                                color = color,
                                                start = end,
                                                end = Offset(
                                                    end.x - head * cos(angle - spread),
                                                    end.y - head * sin(angle - spread)
                                                ),
                                                strokeWidth = width,
                                                cap = StrokeCap.Round,
                                                pathEffect = dash
                                            )
                                            drawLine(
                                                color = color,
                                                start = end,
                                                end = Offset(
                                                    end.x - head * cos(angle + spread),
                                                    end.y - head * sin(angle + spread)
                                                ),
                                                strokeWidth = width,
                                                cap = StrokeCap.Round,
                                                pathEffect = dash
                                            )
                                        }
                                    }
                                    StrokeStamper.Shape.RECT -> {
                                        drawRect(
                                            color = if (filled) {
                                                color.copy(alpha = 0.4f)
                                            } else {
                                                color
                                            },
                                            topLeft = Offset(
                                                minOf(start.x, end.x),
                                                minOf(start.y, end.y)
                                            ),
                                            size = Size(
                                                abs(end.x - start.x),
                                                abs(end.y - start.y)
                                            ),
                                            style = if (filled) {
                                                Fill
                                            } else {
                                                Stroke(
                                                    width = width,
                                                    pathEffect = if (dashed) {
                                                        PathEffect.dashPathEffect(
                                                            floatArrayOf(
                                                                width * 2f,
                                                                width * 2f
                                                            ),
                                                            0f
                                                        )
                                                    } else {
                                                        null
                                                    }
                                                )
                                            }
                                        )
                                    }
                                    StrokeStamper.Shape.OVAL -> {
                                        drawOval(
                                            color = if (filled) {
                                                color.copy(alpha = 0.4f)
                                            } else {
                                                color
                                            },
                                            topLeft = Offset(
                                                minOf(start.x, end.x),
                                                minOf(start.y, end.y)
                                            ),
                                            size = Size(
                                                abs(end.x - start.x),
                                                abs(end.y - start.y)
                                            ),
                                            style = if (filled) {
                                                Fill
                                            } else {
                                                Stroke(
                                                    width = width,
                                                    pathEffect = if (dashed) {
                                                        PathEffect.dashPathEffect(
                                                            floatArrayOf(
                                                                width * 2f,
                                                                width * 2f
                                                            ),
                                                            0f
                                                        )
                                                    } else {
                                                        null
                                                    }
                                                )
                                            }
                                        )
                                    }
                                    StrokeStamper.Shape.MOSAIC_RECT -> {
                                        val left = minOf(start.x, end.x)
                                        val top = minOf(start.y, end.y)
                                        val sizePx = Size(
                                            abs(end.x - start.x),
                                            abs(end.y - start.y)
                                        )
                                        drawRect(
                                            color = Color(0x55606060),
                                            topLeft = Offset(left, top),
                                            size = sizePx
                                        )
                                        drawRect(
                                            color = Color(0xCC606060),
                                            topLeft = Offset(left, top),
                                            size = sizePx,
                                            style = Stroke(width)
                                        )
                                    }
                                    StrokeStamper.Shape.TEXT -> {
                                        drawIntoCanvas { canvas ->
                                            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                                this.color = color.toArgb()
                                                textSize = width
                                                typeface = when (fontFamily) {
                                                    1 -> android.graphics.Typeface.SERIF
                                                    2 -> android.graphics.Typeface.MONOSPACE
                                                    else -> android.graphics.Typeface.DEFAULT
                                                }
                                            }
                                            val lines = text.split('\n')
                                            val lineHeight = width * 1.2f
                                            lines.forEachIndexed { index, line ->
                                                canvas.nativeCanvas.drawText(
                                                    line,
                                                    start.x,
                                                    start.y + textPaint.textSize +
                                                        lineHeight * index,
                                                    textPaint
                                                )
                                            }
                                        }
                                    }
                                    StrokeStamper.Shape.NOTE -> {
                                        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            this.color = color.toArgb()
                                            textSize = width
                                            typeface = when (fontFamily) {
                                                1 -> android.graphics.Typeface.SERIF
                                                2 -> android.graphics.Typeface.MONOSPACE
                                                else -> android.graphics.Typeface.DEFAULT
                                            }
                                        }
                                        val lines = text.split('\n')
                                        val lineHeight = width * 1.2f
                                        val textWidth = lines.maxOf {
                                            textPaint.measureText(it)
                                        }
                                        val pad = width * 0.45f
                                        val background = Color(
                                            if (noteColor != 0) {
                                                noteColor
                                            } else {
                                                0xFFFFF59D.toInt()
                                            }
                                        ).copy(alpha = 0.92f)
                                        drawRoundRect(
                                            color = background,
                                            topLeft = start,
                                            size = Size(
                                                textWidth + pad * 2,
                                                width + lineHeight * (lines.size - 1) +
                                                    pad * 2
                                            ),
                                            cornerRadius = CornerRadius(pad, pad)
                                        )
                                        drawIntoCanvas { canvas ->
                                            lines.forEachIndexed { index, line ->
                                                canvas.nativeCanvas.drawText(
                                                    line,
                                                    start.x + pad,
                                                    start.y + pad + width +
                                                        lineHeight * index,
                                                    textPaint
                                                )
                                            }
                                        }
                                    }
                                    StrokeStamper.Shape.STAMP -> {
                                        val radius = width * 0.9f
                                        drawCircle(
                                            color = Color.White,
                                            radius = radius * 1.1f,
                                            center = start
                                        )
                                        drawCircle(
                                            color = color,
                                            radius = radius,
                                            center = start
                                        )
                                        drawIntoCanvas { canvas ->
                                            val numberPaint = Paint(
                                                Paint.ANTI_ALIAS_FLAG
                                            ).apply {
                                                this.color = Color.White.toArgb()
                                                textSize = width
                                                typeface =
                                                    android.graphics.Typeface
                                                        .DEFAULT_BOLD
                                                textAlign = Paint.Align.CENTER
                                            }
                                            val fm = numberPaint.fontMetrics
                                            canvas.nativeCanvas.drawText(
                                                text,
                                                start.x,
                                                start.y -
                                                    (fm.ascent + fm.descent) / 2f,
                                                numberPaint
                                            )
                                        }
                                    }
                                }
                            }
                            strokes.forEach { stroke ->
                                drawStroke(
                                    points = stroke.points,
                                    color = if (stroke.shape == StrokeStamper.Shape.MOSAIC ||
                                        stroke.shape == StrokeStamper.Shape.MOSAIC_RECT
                                    ) {
                                        Color(0x99606060)
                                    } else {
                                        Color(stroke.color)
                                    },
                                    widthBase = stroke.width,
                                    shape = stroke.shape,
                                    text = stroke.text,
                                    filled = stroke.filled,
                                    dashed = stroke.dashed,
                                    fontFamily = stroke.fontFamily,
                                    noteColor = stroke.noteColor,
                                    pressures = stroke.pressures
                                )
                            }
                            if (activeStroke.size >= 2 && drawTool != DrawTool.ERASER) {
                                val highlighter = drawTool == DrawTool.HIGHLIGHTER
                                val mosaic = drawTool == DrawTool.MOSAIC
                                val mosaicRect = drawTool == DrawTool.MOSAIC_RECT
                                val white = drawTool == DrawTool.WHITE
                                val activeShape = when (drawTool) {
                                    DrawTool.LINE -> StrokeStamper.Shape.LINE
                                    DrawTool.ARROW -> StrokeStamper.Shape.ARROW
                                    DrawTool.RECT -> StrokeStamper.Shape.RECT
                                    DrawTool.OVAL -> StrokeStamper.Shape.OVAL
                                    DrawTool.MOSAIC -> StrokeStamper.Shape.MOSAIC
                                    DrawTool.MOSAIC_RECT -> StrokeStamper.Shape.MOSAIC_RECT
                                    else -> StrokeStamper.Shape.FREEHAND
                                }
                                val widthFactor = when {
                                    highlighter -> 2.2f
                                    mosaic -> 4f
                                    white -> 6f
                                    else -> 1f
                                }
                                drawStroke(
                                    points = activeStroke,
                                    color = when {
                                        highlighter -> strokeColor.copy(alpha = 0.35f)
                                        mosaic || mosaicRect -> Color(0x99606060)
                                        white -> Color.White
                                        else -> strokeColor
                                    },
                                    widthBase = strokeWidthDp.dp.toPx() / previewZoom * widthFactor,
                                    shape = activeShape,
                                    filled = shapeFilled &&
                                        (drawTool == DrawTool.RECT ||
                                            drawTool == DrawTool.OVAL),
                                    dashed = shapeDashed &&
                                        (drawTool == DrawTool.LINE ||
                                            drawTool == DrawTool.ARROW ||
                                            drawTool == DrawTool.RECT ||
                                            drawTool == DrawTool.OVAL),
                                    pressures = if (drawTool == DrawTool.PEN) {
                                        activePressures
                                    } else {
                                        emptyList()
                                    }
                                )
                            }
                            if (drawTool == DrawTool.SELECT &&
                                selectedStrokeIndex in strokes.indices
                            ) {
                                val selected = strokes[selectedStrokeIndex]
                                val samples = sampleStroke(selected)
                                if (samples.isNotEmpty()) {
                                    var minX = samples.first().x
                                    var maxX = minX
                                    var minY = samples.first().y
                                    var maxY = minY
                                    samples.forEach { sample ->
                                        minX = minOf(minX, sample.x)
                                        maxX = maxOf(maxX, sample.x)
                                        minY = minOf(minY, sample.y)
                                        maxY = maxOf(maxY, sample.y)
                                    }
                                    val pad = selected.width.coerceAtLeast(12f)
                                    drawRect(
                                        color = Color(0xFF1E88E5),
                                        topLeft = Offset(tx(minX - pad), ty(minY - pad)),
                                        size = Size(
                                            (maxX - minX + pad * 2) * previewZoom,
                                            (maxY - minY + pad * 2) * previewZoom
                                        ),
                                        style = Stroke(
                                            width = 2.dp.toPx(),
                                            pathEffect = PathEffect.dashPathEffect(
                                                floatArrayOf(18f, 12f),
                                                0f
                                            )
                                        )
                                    )
                                }
                                if (isResizableShape(selected.shape) &&
                                    selected.points.size >= 2
                                ) {
                                    listOf(
                                        selected.points.first(),
                                        selected.points.last()
                                    ).forEach { point ->
                                        val handle = Offset(
                                            tx(point.x),
                                            ty(point.y)
                                        )
                                        drawCircle(
                                            color = Color.White,
                                            radius = 10.dp.toPx(),
                                            center = handle
                                        )
                                        drawCircle(
                                            color = Color(0xFF1E88E5),
                                            radius = 6.dp.toPx(),
                                            center = handle
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTextDialog) {
        val editingNote = editingTextIndex in strokes.indices &&
            strokes[editingTextIndex].shape == StrokeStamper.Shape.NOTE
        val creatingNote = editingTextIndex !in strokes.indices &&
            drawTool == DrawTool.NOTE
        AlertDialog(
            onDismissRequest = {
                showTextDialog = false
                pendingTextPosition = null
                editingTextIndex = -1
            },
            title = {
                Text(
                    when {
                        editingNote -> "编辑便签"
                        editingTextIndex >= 0 -> "编辑文字"
                        creatingNote -> "插入便签"
                        else -> "插入文字"
                    }
                )
            },
            text = {
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    label = { Text("内容") },
                    singleLine = false,
                    minLines = 2
                )
            },
            confirmButton = {
                TextButton(
                    enabled = textInput.isNotBlank(),
                    onClick = {
                        val position = pendingTextPosition
                        if (position != null && textInput.isNotBlank()) {
                            val trimmed = textInput.trim()
                            val editIndex = editingTextIndex
                            if (editIndex in strokes.indices) {
                                undoStack = undoStack + listOf(strokes)
                                redoStack = emptyList()
                                strokes = strokes.mapIndexed { index, stroke ->
                                    if (index == editIndex) {
                                        stroke.copy(text = trimmed)
                                    } else {
                                        stroke
                                    }
                                }
                            } else {
                                val isNote = drawTool == DrawTool.NOTE
                                val sizeBase = with(density) {
                                    (strokeWidthDp * 4).dp.toPx()
                                } / previewZoom
                                undoStack = undoStack + listOf(strokes)
                                redoStack = emptyList()
                                strokes = strokes + StrokeStamper.Stroke(
                                    points = listOf(position),
                                    color = if (isNote) {
                                        Color(0xFF111111).toArgb()
                                    } else {
                                        strokeColor.toArgb()
                                    },
                                    width = sizeBase,
                                    shape = if (isNote) {
                                        StrokeStamper.Shape.NOTE
                                    } else {
                                        StrokeStamper.Shape.TEXT
                                    },
                                    text = trimmed,
                                    fontFamily = textFont,
                                    noteColor = if (isNote) {
                                        strokeColor.toArgb()
                                    } else {
                                        0
                                    }
                                )
                            }
                        }
                        showTextDialog = false
                        pendingTextPosition = null
                        editingTextIndex = -1
                    }
                ) {
                    Text(if (editingTextIndex >= 0) "保存" else "插入")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showTextDialog = false
                        pendingTextPosition = null
                        editingTextIndex = -1
                    }
                ) {
                    Text("取消")
                }
            }
        )
    }

    if (showColorPicker) {
        AlertDialog(
            onDismissRequest = { showColorPicker = false },
            title = { Text("自定义颜色") },
            text = {
                Column {
                    EXTRA_COLORS.chunked(4).forEach { rowColors ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            rowColors.forEach { color ->
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(color)
                                        .then(
                                            if (pickerColor == color) {
                                                Modifier.border(
                                                    3.dp,
                                                    MaterialTheme.colorScheme.onSurface,
                                                    CircleShape
                                                )
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clickable { pickerColor = color }
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        strokeColor = pickerColor
                        showColorPicker = false
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showColorPicker = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showWidthPicker) {
        AlertDialog(
            onDismissRequest = { showWidthPicker = false },
            title = { Text("自定义线宽") },
            text = {
                Column {
                    Text("线宽 ${widthDraft.roundToInt()} dp")
                    Slider(
                        value = widthDraft,
                        onValueChange = { widthDraft = it },
                        valueRange = 1f..24f
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        strokeWidthDp = widthDraft
                        showWidthPicker = false
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWidthPicker = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("放弃标注？") },
            text = { Text("当前页有未保存的标注或签名/水印，返回将丢失。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onBack()
                    }
                ) {
                    Text("放弃")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("继续编辑")
                }
            }
        )
    }

    if (showEnhanceDialog) {
        AlertDialog(
            onDismissRequest = { showEnhanceDialog = false },
            title = { Text("增强调节") },
            text = {
                Column {
                    Text("对比度 %.2f".format(contrastDraft))
                    Slider(
                        value = contrastDraft,
                        onValueChange = { contrastDraft = it },
                        valueRange = 0.5f..2f
                    )
                    Text("亮度 %.0f".format(brightnessDraft))
                    Slider(
                        value = brightnessDraft,
                        onValueChange = { brightnessDraft = it },
                        valueRange = -60f..80f
                    )
                    TextButton(onClick = {
                        contrastDraft = 1f
                        brightnessDraft = 0f
                    }) {
                        Text("重置")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    enhanceContrast = contrastDraft
                    enhanceBrightness = brightnessDraft
                    showEnhanceDialog = false
                }) {
                    Text("应用")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEnhanceDialog = false }) {
                    Text("取消")
                }
            }
        )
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
    filter: PageFilter,
    contrast: Float = 1f,
    brightness: Float = 0f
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
    AndroidCanvas(output).apply {
        // 透视裁剪四角之外没有像素，铺白底避免保存后出现黑边
        drawColor(android.graphics.Color.WHITE)
        drawBitmap(
            source,
            matrix,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
    }
    // 透视矫正后把弯曲的左右边缘拉直
    val rectified = CurveRectifier.rectify(output)
    if (rectified !== output) output.recycle()
    val filtered = applyFilter(rectified, filter)
    if (filtered !== rectified) rectified.recycle()
    val adjusted = PhotoEnhancer.adjust(filtered, contrast, brightness)
    if (adjusted !== filtered) filtered.recycle()
    return adjusted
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

/** 只响应双指缩放/平移，单指事件留给裁剪四角拖动。 */
private suspend fun PointerInputScope.detectTwoFingerZoom(
    onGesture: (pan: Offset, zoom: Float) -> Unit
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var pastSlop = false
        while (true) {
            val event = awaitPointerEvent()
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount == 0) break
            if (pressedCount < 2) continue
            val zoomChange = event.calculateZoom()
            val panChange = event.calculatePan()
            if (!pastSlop) {
                val minSide = minOf(size.width, size.height).toFloat()
                val motion = panChange.getDistance() + abs(1f - zoomChange) * minSide
                if (motion > viewConfiguration.touchSlop) pastSlop = true
            }
            if (pastSlop) {
                onGesture(panChange, zoomChange)
                event.changes.forEach { it.consume() }
            }
        }
    }
}

/** 判断某点是否落在文字笔迹的字形框内（用于二次编辑）。 */
private fun isPointOnText(stroke: StrokeStamper.Stroke, point: Offset): Boolean {
    if (stroke.text.isEmpty()) return false
    val start = stroke.points.first()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = stroke.width
        typeface = when (stroke.fontFamily) {
            1 -> android.graphics.Typeface.SERIF
            2 -> android.graphics.Typeface.MONOSPACE
            else -> android.graphics.Typeface.DEFAULT
        }
    }
    val lines = stroke.text.split('\n')
    val lineHeight = stroke.width * 1.2f
    val textWidth = lines.maxOf { paint.measureText(it) }
    val pad = stroke.width * 0.4f
    return point.x >= start.x - pad && point.x <= start.x + textWidth + pad &&
        point.y >= start.y - pad &&
        point.y <= start.y + stroke.width + lineHeight * (lines.size - 1) + pad
}

/** 判断某点是否落在便签框内（用于编辑/拖动）。 */
private fun isPointOnNote(stroke: StrokeStamper.Stroke, point: Offset): Boolean {
    if (stroke.text.isEmpty()) return false
    val start = stroke.points.first()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = stroke.width
        typeface = when (stroke.fontFamily) {
            1 -> android.graphics.Typeface.SERIF
            2 -> android.graphics.Typeface.MONOSPACE
            else -> android.graphics.Typeface.DEFAULT
        }
    }
    val lines = stroke.text.split('\n')
    val lineHeight = stroke.width * 1.2f
    val textWidth = lines.maxOf { paint.measureText(it) }
    val pad = stroke.width * 0.45f
    return point.x >= start.x && point.x <= start.x + textWidth + pad * 2 &&
        point.y >= start.y &&
        point.y <= start.y + stroke.width + lineHeight * (lines.size - 1) + pad * 2
}

/** 直线/箭头角度吸附：接近 45° 倍数（误差 ≤8°）时吸附到 0/45/90…。 */
private fun snapEndPoint(start: Offset, end: Offset): Offset {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = sqrt(dx * dx + dy * dy)
    if (length < 1f) return end
    val angle = Math.toDegrees(atan2(dy, dx).toDouble())
    val snapped = Math.round(angle / 45.0) * 45.0
    if (abs(angle - snapped) <= 8.0) {
        val rad = Math.toRadians(snapped)
        return start + Offset(
            (length * cos(rad)).toFloat(),
            (length * sin(rad)).toFloat()
        )
    }
    return end
}

/** 可拖端点调整的形状。 */
private fun isResizableShape(shape: StrokeStamper.Shape): Boolean =
    shape == StrokeStamper.Shape.LINE ||
        shape == StrokeStamper.Shape.ARROW ||
        shape == StrokeStamper.Shape.RECT ||
        shape == StrokeStamper.Shape.OVAL ||
        shape == StrokeStamper.Shape.MOSAIC_RECT

/** 围绕 pivot 对整条笔迹做平移、缩放与旋转（文字/便签只缩放不旋转）。 */
private fun transformStroke(
    stroke: StrokeStamper.Stroke,
    pivot: Offset,
    pan: Offset,
    zoom: Float,
    rotation: Float
): StrokeStamper.Stroke {
    val allowRotation = stroke.shape != StrokeStamper.Shape.TEXT &&
        stroke.shape != StrokeStamper.Shape.NOTE &&
        stroke.shape != StrokeStamper.Shape.STAMP
    val cosR = cos(rotation)
    val sinR = sin(rotation)
    val points = stroke.points.map { point ->
        val v = point - pivot
        val rotated = if (allowRotation) {
            Offset(v.x * cosR - v.y * sinR, v.x * sinR + v.y * cosR)
        } else {
            v
        }
        pivot + rotated * zoom + pan
    }
    return stroke.copy(
        points = points,
        width = (stroke.width * zoom).coerceAtLeast(1f)
    )
}

/** 橡皮擦命中：按线宽加一点容差判断笔迹是否被擦到。 */
private fun hitTestStroke(
    stroke: StrokeStamper.Stroke,
    point: Offset,
    radius: Float
): Boolean {
    val samples = sampleStroke(stroke)
    if (samples.isEmpty()) return false
    val tolerance = radius + stroke.width / 2f
    if (samples.size == 1) return (samples[0] - point).getDistance() <= tolerance
    for (index in 0 until samples.size - 1) {
        if (distancePointToSegment(point, samples[index], samples[index + 1]) <= tolerance) {
            return true
        }
    }
    return false
}

private fun sampleStroke(stroke: StrokeStamper.Stroke): List<Offset> =
    when (stroke.shape) {
        StrokeStamper.Shape.FREEHAND,
        StrokeStamper.Shape.LINE,
        StrokeStamper.Shape.ARROW,
        StrokeStamper.Shape.MOSAIC,
        StrokeStamper.Shape.STAMP -> stroke.points
        StrokeStamper.Shape.RECT,
        StrokeStamper.Shape.MOSAIC_RECT -> {
            val start = stroke.points.first()
            val end = stroke.points.last()
            listOf(
                Offset(start.x, start.y),
                Offset(end.x, start.y),
                Offset(end.x, end.y),
                Offset(start.x, end.y),
                Offset(start.x, start.y)
            )
        }
        StrokeStamper.Shape.TEXT -> {
            val start = stroke.points.first()
            val lines = stroke.text.split('\n')
            val maxLength = lines.maxOfOrNull { it.length } ?: 0
            listOf(
                start,
                start + Offset(
                    stroke.width * maxLength * 0.6f,
                    stroke.width * 1.2f * (lines.size - 1)
                )
            )
        }
        StrokeStamper.Shape.NOTE -> {
            val start = stroke.points.first()
            val pad = stroke.width * 0.45f
            val lines = stroke.text.split('\n')
            val maxLength = lines.maxOfOrNull { it.length } ?: 0
            listOf(
                start,
                start + Offset(
                    stroke.width * maxLength * 0.6f + pad * 2,
                    stroke.width + stroke.width * 1.2f * (lines.size - 1) + pad * 2
                )
            )
        }
        StrokeStamper.Shape.OVAL -> {
            val start = stroke.points.first()
            val end = stroke.points.last()
            val cx = (start.x + end.x) / 2f
            val cy = (start.y + end.y) / 2f
            val rx = abs(end.x - start.x) / 2f
            val ry = abs(end.y - start.y) / 2f
            (0..32).map { index ->
                val angle = index / 32f * Math.PI * 2
                Offset(
                    cx + rx * cos(angle).toFloat(),
                    cy + ry * sin(angle).toFloat()
                )
            }
        }
    }

private fun distancePointToSegment(point: Offset, start: Offset, end: Offset): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= 0f) return (point - start).getDistance()
    val t = (((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared)
        .coerceIn(0f, 1f)
    val projection = Offset(start.x + t * dx, start.y + t * dy)
    return (point - projection).getDistance()
}

private fun applyFilter(bitmap: Bitmap, filter: PageFilter): Bitmap = when (filter) {
    PageFilter.ORIGINAL -> bitmap
    PageFilter.GRAYSCALE -> PhotoEnhancer.binarize(bitmap)
    PageFilter.MAGIC -> PhotoEnhancer.enhanceMagic(bitmap)
    PageFilter.WHITEBOARD -> PhotoEnhancer.enhanceWhiteboard(bitmap)
    PageFilter.DESHADOW -> ShadowRemover.removeShadow(bitmap)
}

private fun PageFilter.toComposeColorFilter(
    contrast: Float,
    brightness: Float
): ColorFilter? {
    val base = when (this) {
        PageFilter.ORIGINAL -> null
        PageFilter.GRAYSCALE -> ColorMatrix().apply { setToSaturation(0f) }.values
        PageFilter.MAGIC -> MAGIC_MATRIX
        PageFilter.WHITEBOARD -> WHITEBOARD_PREVIEW_MATRIX
        PageFilter.DESHADOW -> DESHADOW_PREVIEW_MATRIX
    }
    if (base == null && contrast == 1f && brightness == 0f) return null
    val offset = (1f - contrast) * 128f + brightness
    val adjust = floatArrayOf(
        contrast, 0f, 0f, 0f, offset,
        0f, contrast, 0f, 0f, offset,
        0f, 0f, contrast, 0f, offset,
        0f, 0f, 0f, 1f, 0f
    )
    val values = if (base == null) adjust else multiplyColorMatrix(adjust, base)
    return ColorFilter.colorMatrix(ColorMatrix(values))
}

/** 4x5 颜色矩阵相乘：先应用 b，再应用 a。 */
private fun multiplyColorMatrix(a: FloatArray, b: FloatArray): FloatArray {
    val out = FloatArray(20)
    for (row in 0 until 4) {
        for (col in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += a[row * 5 + k] * b[k * 5 + col]
            out[row * 5 + col] = sum
        }
        var offset = a[row * 5 + 4]
        for (k in 0 until 4) offset += a[row * 5 + k] * b[k * 5 + 4]
        out[row * 5 + 4] = offset
    }
    return out
}
