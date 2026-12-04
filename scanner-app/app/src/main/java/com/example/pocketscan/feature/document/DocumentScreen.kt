package com.example.pocketscan.feature.document

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import androidx.core.content.FileProvider
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.export.LongImageExporter
import com.example.pocketscan.core.export.PageImageExporter
import com.example.pocketscan.core.export.PdfEncryptor
import com.example.pocketscan.core.export.PdfPrintAdapter
import com.example.pocketscan.core.imaging.LongImageStitcher
import com.example.pocketscan.core.imaging.OrientationCorrector
import com.example.pocketscan.core.model.ScanPage
import com.example.pocketscan.core.ocr.OcrEngine
import com.example.pocketscan.core.ocr.SmartTitle
import com.example.pocketscan.core.qr.QrCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    repository: DocumentRepository,
    documentId: Long,
    onBack: () -> Unit,
    onOpenPage: (Long) -> Unit,
    onAddPage: () -> Unit,
    onRetakePage: (Long) -> Unit = {}
) {
    val document by repository.observeDocument(documentId).collectAsState(initial = null)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var isExporting by remember { mutableStateOf(false) }
    var isRecognizing by remember { mutableStateOf(false) }
    var isStitching by remember { mutableStateOf(false) }
    var isRotating by remember { mutableStateOf(false) }
    var isScanningQr by remember { mutableStateOf(false) }
    var isSplitting by remember { mutableStateOf(false) }
    var isExportingLong by remember { mutableStateOf(false) }
    var isExportingImages by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showReceipts by remember { mutableStateOf(false) }
    var qrResult by remember { mutableStateOf<QrCodeReader.Result?>(null) }
    var ocrResult by remember { mutableStateOf<String?>(null) }
    var isManaging by remember { mutableStateOf(false) }
    var selectedPageIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var draggingPageId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    var dragStartIndex by remember { mutableStateOf(-1) }
    var dragTargetIndex by remember { mutableStateOf(-1) }
    var isPageActionRunning by remember { mutableStateOf(false) }
    var showDeletePagesDialog by remember { mutableStateOf(false) }
    var showPdfPassword by remember { mutableStateOf(false) }
    var pdfPassword by remember { mutableStateOf("") }
    var showTrash by remember { mutableStateOf(false) }
    var trashPages by remember { mutableStateOf<List<ScanPage>>(emptyList()) }
    var trashBusy by remember { mutableStateOf(false) }
    var showTagsDialog by remember { mutableStateOf(false) }
    var tagsInput by remember { mutableStateOf("") }
    val pageOrder = remember { mutableStateListOf<Long>() }
    val rowStepPx = with(LocalDensity.current) { 128.dp.toPx() }

    val pages = document?.pages.orEmpty()
    LaunchedEffect(pages, draggingPageId) {
        if (draggingPageId == null) {
            pageOrder.clear()
            pageOrder.addAll(pages.map { it.id })
        }
    }
    LaunchedEffect(showTrash) {
        if (showTrash) {
            trashPages = withContext(Dispatchers.IO) {
                repository.getDeletedPages(documentId)
            }
        }
    }
    val orderMap = pageOrder.withIndex().associate { it.value to it.index }
    val orderedPages = if (orderMap.isEmpty()) {
        pages
    } else {
        pages.sortedBy { orderMap[it.id] ?: Int.MAX_VALUE }
    }

    fun exitManageMode() {
        isManaging = false
        selectedPageIds = emptySet()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (isManaging) {
                            if (selectedPageIds.isEmpty()) "页面管理" else "已选 ${selectedPageIds.size} 页"
                        } else {
                            document?.title ?: "文档"
                        },
                        maxLines = 1,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isManaging) exitManageMode() else onBack()
                    }) {
                        Icon(
                            if (isManaging) Icons.Outlined.Close else Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = if (isManaging) "退出管理" else "返回"
                        )
                    }
                },
                actions = {
                    if (isManaging) {
                        TextButton(onClick = { exitManageMode() }) {
                            Text("完成")
                        }
                    } else {
                    IconButton(
                        onClick = {
                            val pages = document?.pages ?: return@IconButton
                            if (pages.isEmpty()) return@IconButton
                            scope.launch {
                                isRotating = true
                                var changed = 0
                                withContext(Dispatchers.Default) {
                                    pages.forEach { page ->
                                        val bitmap = repository.loadPageBitmap(page.id)
                                            ?: return@forEach
                                        try {
                                            val rotation = OrientationCorrector.detectRotation(
                                                context,
                                                bitmap
                                            )
                                            if (rotation != 0) {
                                                val rotated = OrientationCorrector.rotate(
                                                    bitmap,
                                                    rotation
                                                )
                                                try {
                                                    repository.updatePageBitmap(
                                                        page.id,
                                                        rotated,
                                                        page.filter
                                                    )
                                                    changed++
                                                } finally {
                                                    if (rotated !== bitmap) rotated.recycle()
                                                }
                                            }
                                        } finally {
                                            bitmap.recycle()
                                        }
                                    }
                                }
                                isRotating = false
                                snackbar.showSnackbar(
                                    if (changed > 0) "已纠正 $changed 页方向" else "页面方向已正确"
                                )
                            }
                        },
                        enabled = !isRotating && !isRecognizing && !isStitching &&
                            !document?.pages.isNullOrEmpty()
                    ) {
                        if (isRotating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.ScreenRotation, contentDescription = "自动旋转")
                        }
                    }
                    IconButton(
                        onClick = {
                            val pages = document?.pages ?: return@IconButton
                            if (pages.size < 2) return@IconButton
                            scope.launch {
                                isStitching = true
                                val stitched = withContext(Dispatchers.Default) {
                                    val bitmaps = mutableListOf<Bitmap>()
                                    try {
                                        pages.forEach { page ->
                                            repository.loadPageBitmap(page.id)?.let { bitmaps.add(it) }
                                        }
                                        if (bitmaps.size < 2) null else LongImageStitcher.stitch(bitmaps)
                                    } finally {
                                        bitmaps.forEach { it.recycle() }
                                    }
                                }
                                if (stitched != null) {
                                    runCatching {
                                        val newId = repository.createDocument(
                                            "${document?.title ?: "文档"} 长图"
                                        )
                                        repository.addPage(newId, stitched)
                                    }.onSuccess {
                                        snackbar.showSnackbar("已生成长图文档")
                                    }.onFailure {
                                        snackbar.showSnackbar(it.message ?: "保存长图失败")
                                    }
                                    stitched.recycle()
                                } else {
                                    snackbar.showSnackbar("可用页面不足，无法拼接")
                                }
                                isStitching = false
                            }
                        },
                        enabled = !isStitching && !isRotating && !isRecognizing &&
                            (document?.pages?.size ?: 0) >= 2
                    ) {
                        if (isStitching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.VerticalSplit, contentDescription = "拼接长图")
                        }
                    }
                    IconButton(
                        onClick = {
                            val pages = document?.pages ?: return@IconButton
                            if (pages.isEmpty()) return@IconButton
                            scope.launch {
                                isRecognizing = true
                                val text = withContext(Dispatchers.Default) {
                                    buildString {
                                        pages.forEachIndexed { index, page ->
                                            // 有缓存直接复用，避免每次重跑识别
                                            val content = if (page.ocrText.isNotBlank()) {
                                                page.ocrText
                                            } else {
                                                val bitmap = repository.loadPageBitmap(page.id)
                                                    ?: return@forEachIndexed
                                                val lines = OcrEngine.recognize(context, bitmap)
                                                bitmap.recycle()
                                                val recognized = lines.joinToString("\n") { it.text }
                                                if (recognized.isNotBlank()) {
                                                    repository.updatePageOcr(page.id, recognized)
                                                }
                                                recognized
                                            }
                                            if (isNotEmpty()) append("\n\n")
                                            if (pages.size > 1) append("— 第 ${index + 1} 页 —\n")
                                            append(content)
                                        }
                                    }
                                }
                                isRecognizing = false
                                if (text.isBlank()) {
                                    snackbar.showSnackbar("未识别到文字")
                                } else {
                                    val currentTitle = document?.title.orEmpty()
                                    if (currentTitle.startsWith("扫描 ")) {
                                        val suggestion = SmartTitle.fromOcrText(text)
                                        if (suggestion != null && suggestion != currentTitle) {
                                            repository.updateDocumentTitle(documentId, suggestion)
                                            snackbar.showSnackbar("已重命名为「$suggestion」")
                                        }
                                    }
                                    ocrResult = text
                                }
                            }
                        },
                        enabled = !isRecognizing && !isRotating && !isStitching &&
                            !document?.pages.isNullOrEmpty()
                    ) {
                        if (isRecognizing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.TextSnippet, contentDescription = "识别文字")
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            enabled = !isScanningQr && !isSplitting && !isExportingLong &&
                                !isExportingImages && !isRecognizing && !isStitching &&
                                !isRotating && !document?.pages.isNullOrEmpty()
                        ) {
                            if (isScanningQr || isSplitting || isExportingLong || isExportingImages) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
                            }
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("管理页面") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.GridView, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    isManaging = true
                                    selectedPageIds = emptySet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("标签") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Sell, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    tagsInput = document?.tags.orEmpty().joinToString(",")
                                    showTagsDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("最近删除") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.RestoreFromTrash,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    showTrash = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("拆分双页") },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.CallSplit,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    val pages = document?.pages ?: return@DropdownMenuItem
                                    if (pages.isEmpty()) return@DropdownMenuItem
                                    scope.launch {
                                        isSplitting = true
                                        val count = withContext(Dispatchers.IO) {
                                            runCatching { repository.splitDoublePages(documentId) }
                                                .getOrDefault(0)
                                        }
                                        isSplitting = false
                                        snackbar.showSnackbar(
                                            if (count > 0) "已拆分 $count 页双页" else "未检测到双页"
                                        )
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("导出长图") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Photo, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    val pages = document?.pages ?: return@DropdownMenuItem
                                    if (pages.size < 2) {
                                        scope.launch {
                                            snackbar.showSnackbar("可用页面不足，无法导出长图")
                                        }
                                        return@DropdownMenuItem
                                    }
                                    val title = document?.title ?: "文档"
                                    scope.launch {
                                        isExportingLong = true
                                        val file = withContext(Dispatchers.Default) {
                                            val bitmaps = mutableListOf<Bitmap>()
                                            try {
                                                pages.forEach { page ->
                                                    repository.loadPageBitmap(page.id)
                                                        ?.let { bitmaps.add(it) }
                                                }
                                                if (bitmaps.size < 2) {
                                                    null
                                                } else {
                                                    runCatching {
                                                        LongImageExporter.export(
                                                            context,
                                                            title,
                                                            bitmaps
                                                        )
                                                    }.getOrNull()
                                                }
                                            } finally {
                                                bitmaps.forEach {
                                                    if (!it.isRecycled) it.recycle()
                                                }
                                            }
                                        }
                                        isExportingLong = false
                                        if (file != null) {
                                            snackbar.showSnackbar("已导出长图")
                                            LongImageExporter.share(context, file)
                                        } else {
                                            snackbar.showSnackbar("导出长图失败")
                                        }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("导出 JPG") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.SaveAlt, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    val pages = document?.pages ?: return@DropdownMenuItem
                                    if (pages.isEmpty()) return@DropdownMenuItem
                                    val title = document?.title ?: "文档"
                                    scope.launch {
                                        isExportingImages = true
                                        val count = withContext(Dispatchers.IO) {
                                            val bitmaps = mutableListOf<Bitmap>()
                                            try {
                                                pages.forEach { page ->
                                                    repository.loadPageBitmap(page.id)
                                                        ?.let { bitmaps.add(it) }
                                                }
                                                runCatching {
                                                    PageImageExporter.exportToGallery(
                                                        context,
                                                        title,
                                                        bitmaps
                                                    )
                                                }.getOrDefault(0)
                                            } finally {
                                                bitmaps.forEach {
                                                    if (!it.isRecycled) it.recycle()
                                                }
                                            }
                                        }
                                        isExportingImages = false
                                        snackbar.showSnackbar(
                                            if (count > 0) {
                                                "已导出 $count 张到相册"
                                            } else {
                                                "导出失败"
                                            }
                                        )
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("打印") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Print, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    if (document?.pages.isNullOrEmpty()) {
                                        return@DropdownMenuItem
                                    }
                                    scope.launch {
                                        isExporting = true
                                        runCatching { repository.exportPdf(documentId) }
                                            .onSuccess { pdf ->
                                                isExporting = false
                                                val printManager = context.getSystemService(
                                                    Context.PRINT_SERVICE
                                                ) as PrintManager
                                                printManager.print(
                                                    document?.title ?: "PocketScan",
                                                    PdfPrintAdapter(
                                                        pdf,
                                                        document?.title ?: "PocketScan"
                                                    ),
                                                    PrintAttributes.Builder().build()
                                                )
                                            }
                                            .onFailure {
                                                isExporting = false
                                                snackbar.showSnackbar(
                                                    it.message ?: "打印失败"
                                                )
                                            }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("加密导出 PDF") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Lock, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    if (document?.pages.isNullOrEmpty()) {
                                        return@DropdownMenuItem
                                    }
                                    pdfPassword = ""
                                    showPdfPassword = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("票据信息") },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.ReceiptLong,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    showReceipts = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("识别二维码") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.QrCodeScanner, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    val pages = document?.pages ?: return@DropdownMenuItem
                                    if (pages.isEmpty()) return@DropdownMenuItem
                                    scope.launch {
                                        isScanningQr = true
                                        val found = withContext(Dispatchers.Default) {
                                            var result: QrCodeReader.Result? = null
                                            for (page in pages) {
                                                val bitmap = repository.loadPageBitmap(page.id)
                                                    ?: continue
                                                try {
                                                    result = QrCodeReader.decode(bitmap)
                                                } finally {
                                                    bitmap.recycle()
                                                }
                                                if (result != null) break
                                            }
                                            result
                                        }
                                        isScanningQr = false
                                        if (found == null) {
                                            snackbar.showSnackbar("未识别到二维码/条码")
                                        } else {
                                            qrResult = found
                                        }
                                    }
                                }
                            )
                        }
                    }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            if (isManaging) {
                BottomAppBar {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = {
                            selectedPageIds = if (
                                selectedPageIds.size == orderedPages.size
                            ) {
                                emptySet()
                            } else {
                                orderedPages.map { it.id }.toSet()
                            }
                        }) {
                            Text(
                                if (selectedPageIds.size == orderedPages.size && orderedPages.isNotEmpty()) {
                                    "取消全选"
                                } else {
                                    "全选"
                                }
                            )
                        }
                        IconButton(
                            onClick = {
                                val ids = selectedPageIds.toList()
                                if (ids.isEmpty()) return@IconButton
                                scope.launch {
                                    isPageActionRunning = true
                                    val count = withContext(Dispatchers.IO) {
                                        repository.rotatePages(ids, -90)
                                    }
                                    isPageActionRunning = false
                                    snackbar.showSnackbar("已旋转 $count 页")
                                }
                            },
                            enabled = selectedPageIds.isNotEmpty() && !isPageActionRunning
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.RotateLeft,
                                contentDescription = "左转"
                            )
                        }
                        IconButton(
                            onClick = {
                                val ids = selectedPageIds.toList()
                                if (ids.isEmpty()) return@IconButton
                                scope.launch {
                                    isPageActionRunning = true
                                    val count = withContext(Dispatchers.IO) {
                                        repository.rotatePages(ids, 90)
                                    }
                                    isPageActionRunning = false
                                    snackbar.showSnackbar("已旋转 $count 页")
                                }
                            },
                            enabled = selectedPageIds.isNotEmpty() && !isPageActionRunning
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.RotateRight,
                                contentDescription = "右转"
                            )
                        }
                        IconButton(
                            onClick = {
                                val orderedIds = orderedPages.map { it.id }
                                    .filter { it in selectedPageIds }
                                if (orderedIds.isEmpty()) return@IconButton
                                scope.launch {
                                    isPageActionRunning = true
                                    val count = withContext(Dispatchers.IO) {
                                        repository.copyPages(orderedIds)
                                    }
                                    isPageActionRunning = false
                                    selectedPageIds = emptySet()
                                    snackbar.showSnackbar("已复制 $count 页")
                                }
                            },
                            enabled = selectedPageIds.isNotEmpty() && !isPageActionRunning
                        ) {
                            Icon(
                                Icons.Outlined.ContentCopy,
                                contentDescription = "复制"
                            )
                        }
                        IconButton(
                            onClick = { showDeletePagesDialog = true },
                            enabled = selectedPageIds.isNotEmpty() && !isPageActionRunning
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = "删除")
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onAddPage,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("添加页面")
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                isExporting = true
                                runCatching { repository.exportPdf(documentId) }
                                    .onSuccess { sharePdf(context, it) }
                                    .onFailure { snackbar.showSnackbar(it.message ?: "导出失败") }
                                isExporting = false
                            }
                        },
                        enabled = !isExporting && !document?.pages.isNullOrEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.PictureAsPdf, contentDescription = null)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isExporting) "导出中" else "导出 PDF")
                    }
                }
            }
        }
    ) { padding ->
        if (pages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "还没有页面，点击下方“添加页面”开始扫描",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(orderedPages, key = { it.id }) { page ->
                    val index = orderedPages.indexOfFirst { it.id == page.id }
                    PageRow(
                        page = page,
                        index = index + 1,
                        isManaging = isManaging,
                        selected = page.id in selectedPageIds,
                        isDragging = draggingPageId == page.id,
                        dragOffset = if (draggingPageId == page.id) dragOffset else 0f,
                        onClick = {
                            if (isManaging) {
                                selectedPageIds = if (page.id in selectedPageIds) {
                                    selectedPageIds - page.id
                                } else {
                                    selectedPageIds + page.id
                                }
                            } else {
                                onOpenPage(page.id)
                            }
                        },
                        onDragStart = {
                            draggingPageId = page.id
                            dragStartIndex = index
                            dragTargetIndex = index
                            dragOffset = 0f
                        },
                        onDrag = { delta ->
                            dragOffset += delta
                            if (dragStartIndex >= 0) {
                                dragTargetIndex = (
                                    dragStartIndex + (dragOffset / rowStepPx).roundToInt()
                                ).coerceIn(0, pageOrder.lastIndex.coerceAtLeast(0))
                            }
                        },
                        onDragEnd = {
                            val movingId = draggingPageId
                            val from = dragStartIndex
                            val to = dragTargetIndex
                            dragOffset = 0f
                            if (movingId != null && from >= 0 && to >= 0 &&
                                from != to && from < pageOrder.size
                            ) {
                                val newOrder = pageOrder.toMutableList()
                                newOrder.removeAt(from)
                                newOrder.add(to, movingId)
                                pageOrder.clear()
                                pageOrder.addAll(newOrder)
                                scope.launch {
                                    repository.reorderPages(documentId, newOrder)
                                    draggingPageId = null
                                    dragStartIndex = -1
                                    dragTargetIndex = -1
                                }
                            } else {
                                draggingPageId = null
                                dragStartIndex = -1
                                dragTargetIndex = -1
                            }
                        },
                        onDragCancel = {
                            draggingPageId = null
                            dragStartIndex = -1
                            dragTargetIndex = -1
                            dragOffset = 0f
                        },
                        onRotateLeft = {
                            if (!isPageActionRunning) scope.launch {
                                isPageActionRunning = true
                                val count = withContext(Dispatchers.IO) {
                                    repository.rotatePages(listOf(page.id), -90)
                                }
                                isPageActionRunning = false
                                snackbar.showSnackbar("已旋转 $count 页")
                            }
                        },
                        onRotateRight = {
                            if (!isPageActionRunning) scope.launch {
                                isPageActionRunning = true
                                val count = withContext(Dispatchers.IO) {
                                    repository.rotatePages(listOf(page.id), 90)
                                }
                                isPageActionRunning = false
                                snackbar.showSnackbar("已旋转 $count 页")
                            }
                        },
                        onCopy = {
                            if (!isPageActionRunning) scope.launch {
                                isPageActionRunning = true
                                val count = withContext(Dispatchers.IO) {
                                    repository.copyPages(listOf(page.id))
                                }
                                isPageActionRunning = false
                                snackbar.showSnackbar("已复制 $count 页")
                            }
                        },
                        onDelete = {
                            selectedPageIds = setOf(page.id)
                            showDeletePagesDialog = true
                        },
                        onRetake = { onRetakePage(page.id) }
                    )
                }
            }
        }
    }

    val result = ocrResult
    if (result != null) {
        AlertDialog(
            onDismissRequest = { ocrResult = null },
            title = { Text("识别结果") },
            text = {
                SelectionContainer {
                    Text(
                        text = result,
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        runCatching {
                            val file = File(
                                context.cacheDir,
                                "ocr_${System.currentTimeMillis()}.txt"
                            )
                            file.writeText(result)
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(intent, "导出 OCR 文本")
                            )
                        }.onFailure {
                            scope.launch { snackbar.showSnackbar("导出失败") }
                        }
                    }) {
                        Text("导出 TXT")
                    }
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("OCR 结果", result))
                        ocrResult = null
                        scope.launch { snackbar.showSnackbar("已复制到剪贴板") }
                    }) {
                        Text("复制")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { ocrResult = null }) {
                    Text("关闭")
                }
            }
        )
    }

    val qr = qrResult
    if (qr != null) {
        val isLink = qr.text.startsWith("http://") || qr.text.startsWith("https://")
        AlertDialog(
            onDismissRequest = { qrResult = null },
            title = { Text("扫码结果") },
            text = {
                Column {
                    Text(
                        text = qr.format,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            text = qr.text,
                            modifier = Modifier.verticalScroll(rememberScrollState())
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isLink) {
                        TextButton(onClick = {
                            val target = qr.text
                            qrResult = null
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                            }.onFailure {
                                scope.launch { snackbar.showSnackbar("无法打开链接") }
                            }
                        }) {
                            Text("打开")
                        }
                    }
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("扫码结果", qr.text))
                        qrResult = null
                        scope.launch { snackbar.showSnackbar("已复制到剪贴板") }
                    }) {
                        Text("复制")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { qrResult = null }) {
                    Text("关闭")
                }
            }
        )
    }
    val receiptDocument = document
    if (showReceipts && receiptDocument != null) {
        ReceiptFieldsDialog(
            repository = repository,
            document = receiptDocument,
            onDismiss = { showReceipts = false },
            onMessage = { message -> scope.launch { snackbar.showSnackbar(message) } }
        )
    }

    if (showTagsDialog) {
        AlertDialog(
            onDismissRequest = { showTagsDialog = false },
            title = { Text("文档标签") },
            text = {
                Column {
                    Text("多个标签用逗号分隔，例如：工作,合同。")
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = tagsInput,
                        onValueChange = { tagsInput = it.take(120) },
                        singleLine = true,
                        label = { Text("标签") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showTagsDialog = false
                    scope.launch {
                        repository.updateDocumentTags(documentId, tagsInput)
                        snackbar.showSnackbar("标签已更新")
                    }
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTagsDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showTrash) {
        AlertDialog(
            onDismissRequest = { if (!trashBusy) showTrash = false },
            title = { Text("最近删除") },
            text = {
                if (trashPages.isEmpty()) {
                    Text("暂无已删除页面")
                } else {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        trashPages.forEachIndexed { index, page ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "第 ${index + 1} 页",
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    enabled = !trashBusy,
                                    onClick = {
                                        scope.launch {
                                            trashBusy = true
                                            val count = withContext(Dispatchers.IO) {
                                                repository.restorePages(listOf(page.id))
                                            }
                                            trashPages = withContext(Dispatchers.IO) {
                                                repository.getDeletedPages(documentId)
                                            }
                                            trashBusy = false
                                            snackbar.showSnackbar("已恢复 $count 页")
                                        }
                                    }
                                ) {
                                    Text("恢复")
                                }
                                TextButton(
                                    enabled = !trashBusy,
                                    onClick = {
                                        scope.launch {
                                            trashBusy = true
                                            withContext(Dispatchers.IO) {
                                                repository.purgePages(listOf(page.id))
                                            }
                                            trashPages = withContext(Dispatchers.IO) {
                                                repository.getDeletedPages(documentId)
                                            }
                                            trashBusy = false
                                            snackbar.showSnackbar("已彻底删除")
                                        }
                                    }
                                ) {
                                    Text("彻底删除")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = trashPages.isNotEmpty() && !trashBusy,
                    onClick = {
                        scope.launch {
                            trashBusy = true
                            val count = withContext(Dispatchers.IO) {
                                repository.emptyTrash(documentId)
                            }
                            trashPages = emptyList()
                            trashBusy = false
                            snackbar.showSnackbar("已清空 $count 页")
                        }
                    }
                ) {
                    Text("清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTrash = false }) {
                    Text("关闭")
                }
            }
        )
    }

    if (showPdfPassword) {
        AlertDialog(
            onDismissRequest = { showPdfPassword = false },
            title = { Text("加密导出 PDF") },
            text = {
                Column {
                    Text("设置打开密码（至少 4 位），导出后分享加密 PDF。")
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = pdfPassword,
                        onValueChange = { pdfPassword = it.take(32) },
                        singleLine = true,
                        label = { Text("密码") }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pdfPassword.length >= 4,
                    onClick = {
                        val password = pdfPassword
                        showPdfPassword = false
                        if (password.length < 4) return@TextButton
                        scope.launch {
                            isExporting = true
                            runCatching {
                                val pdf = repository.exportPdf(documentId)
                                PdfEncryptor.encrypt(context, pdf, password)
                            }.onSuccess { encrypted ->
                                isExporting = false
                                sharePdf(context, encrypted)
                            }.onFailure {
                                isExporting = false
                                snackbar.showSnackbar(it.message ?: "加密导出失败")
                            }
                        }
                    }
                ) {
                    Text("导出")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPdfPassword = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showDeletePagesDialog) {
        AlertDialog(
            onDismissRequest = { showDeletePagesDialog = false },
            title = { Text("删除页面") },
            text = { Text("确定删除选中的 ${selectedPageIds.size} 页？删除后可在“最近删除”中恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeletePagesDialog = false
                    val ids = selectedPageIds.toList()
                    if (ids.isEmpty()) return@TextButton
                    scope.launch {
                        isPageActionRunning = true
                        val deleted = withContext(Dispatchers.IO) {
                            repository.deletePages(ids)
                        }
                        isPageActionRunning = false
                        selectedPageIds = emptySet()
                        snackbar.showSnackbar("已删除 $deleted 页")
                        if (pages.size <= deleted) exitManageMode()
                    }
                }) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeletePagesDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageRow(
    page: ScanPage,
    index: Int,
    isManaging: Boolean,
    selected: Boolean,
    isDragging: Boolean,
    dragOffset: Float,
    onClick: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onRotateLeft: () -> Unit,
    onRotateRight: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onRetake: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(116.dp)
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer { translationY = dragOffset }
            .pointerInput(page.id, isManaging, index) {
                if (!isManaging) return@pointerInput
                detectDragGesturesAfterLongPress(
                    onDragStart = { onDragStart() },
                    onDrag = { change, amount ->
                        change.consume()
                        onDrag(amount.y)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() }
                )
            }
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = if (isDragging) 8.dp else 0.dp
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = File(page.imagePath),
                contentDescription = "第 $index 页",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width = 72.dp, height = 96.dp)
                    .clip(RoundedCornerShape(6.dp))
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "第 $index 页",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = page.filter.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isManaging) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
                Icon(
                    Icons.Outlined.DragHandle,
                    contentDescription = "拖动排序",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = "页面操作"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("左转 90°") },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Outlined.RotateLeft,
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRotateLeft()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("右转 90°") },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Outlined.RotateRight,
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRotateRight()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("复制页面") },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.ContentCopy,
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onCopy()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("重拍") },
                            leadingIcon = {
                                Icon(Icons.Outlined.PhotoCamera, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onRetake()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("删除页面") },
                            leadingIcon = {
                                Icon(Icons.Outlined.Delete, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun sharePdf(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "分享 PDF"))
}
