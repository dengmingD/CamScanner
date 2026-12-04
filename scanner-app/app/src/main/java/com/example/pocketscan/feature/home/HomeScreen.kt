package com.example.pocketscan.feature.home

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.pocketscan.PocketScanApp
import com.example.pocketscan.core.data.BackupManager
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.model.ScanDocument
import com.example.pocketscan.core.pdf.PdfImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: DocumentRepository,
    onOpenDocument: (Long) -> Unit,
    onNewScan: () -> Unit,
    onAutoImport: () -> Unit
) {
    val documents by repository.observeDocuments().collectAsState(initial = emptyList())
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var isImporting by remember { mutableStateOf(false) }
    var backupMenuExpanded by remember { mutableStateOf(false) }
    var isBackingUp by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    val app = context.applicationContext as? PocketScanApp
    var query by remember { mutableStateOf("") }
    var activeTag by remember { mutableStateOf<String?>(null) }
    val allTags = remember(documents) {
        documents.flatMap { it.tags }.distinct().sorted()
    }
    val filtered = documents.filter { document ->
        val keyword = query.trim()
        val matchesKeyword = keyword.isEmpty() ||
            document.title.contains(keyword, ignoreCase = true) ||
            document.pages.any { it.ocrText.contains(keyword, ignoreCase = true) }
        val matchesTag = activeTag == null || activeTag in document.tags
        matchesKeyword && matchesTag
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        android.util.Log.i("PocketScanPdf", "picker result uri=$uri")
        if (uri != null) {
            scope.launch {
                isImporting = true
                runCatching { PdfImporter.importPdf(context, repository, uri) }
                    .onSuccess { result ->
                        val suffix = if (result.total > result.imported) {
                            "（共 ${result.total} 页，仅导入前 ${result.imported} 页）"
                        } else {
                            ""
                        }
                        snackbar.showSnackbar("已导入 ${result.imported} 页$suffix")
                    }
                    .onFailure {
                        android.util.Log.w("PocketScanPdf", "import failed", it)
                        snackbar.showSnackbar(it.message ?: "PDF 导入失败")
                    }
                isImporting = false
            }
        }
    }

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null && app != null) {
            scope.launch {
                isBackingUp = true
                runCatching {
                    withContext(Dispatchers.IO) {
                        BackupManager.backup(context, app.database, uri)
                    }
                }.onSuccess { count ->
                    snackbar.showSnackbar("已备份 $count 页")
                }.onFailure {
                    snackbar.showSnackbar(it.message ?: "备份失败")
                }
                isBackingUp = false
            }
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
            showRestoreConfirm = true
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "PocketScan",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "本地文档扫描",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onAutoImport,
                        enabled = !isImporting
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = "自动收录")
                    }
                    IconButton(
                        onClick = { importLauncher.launch("application/pdf") },
                        enabled = !isImporting
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.PictureAsPdf, contentDescription = "导入 PDF")
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { backupMenuExpanded = true },
                            enabled = !isBackingUp
                        ) {
                            if (isBackingUp) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Outlined.MoreVert,
                                    contentDescription = "更多"
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = backupMenuExpanded,
                            onDismissRequest = { backupMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("备份到文件") },
                                onClick = {
                                    backupMenuExpanded = false
                                    val stamp = SimpleDateFormat(
                                        "yyyyMMdd_HHmm",
                                        Locale.getDefault()
                                    ).format(Date())
                                    backupLauncher.launch("PocketScan_backup_$stamp.zip")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("从备份恢复") },
                                onClick = {
                                    backupMenuExpanded = false
                                    restoreLauncher.launch(
                                        arrayOf("application/zip", "application/octet-stream")
                                    )
                                }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNewScan,
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("新建扫描") }
            )
        }
    ) { padding ->
        if (documents.isEmpty()) {
            EmptyState(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("搜索标题、内容或标签") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
                if (allTags.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        allTags.forEach { tag ->
                            FilterChip(
                                selected = activeTag == tag,
                                onClick = {
                                    activeTag = if (activeTag == tag) null else tag
                                },
                                label = { Text(tag) }
                            )
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "没有匹配的文档",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(filtered, key = { it.id }) { document ->
                            DocumentCard(
                                document = document,
                                dateText = dateFormat.format(Date(document.updatedAt)),
                                onClick = { onOpenDocument(document.id) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRestoreConfirm) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            title = { Text("从备份恢复") },
            text = { Text("恢复会覆盖当前全部文档与页面，确定继续？恢复后应用会自动重启。") },
            confirmButton = {
                TextButton(onClick = {
                    showRestoreConfirm = false
                    val uri = pendingRestoreUri ?: return@TextButton
                    if (app == null) return@TextButton
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                BackupManager.restore(context, app.database, uri)
                            }
                        }.onSuccess {
                            snackbar.showSnackbar("恢复完成，正在重启")
                            BackupManager.restart(context)
                        }.onFailure {
                            snackbar.showSnackbar(it.message ?: "恢复失败")
                        }
                    }
                }) {
                    Text("恢复")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentCard(
    document: ScanDocument,
    dateText: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.size(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = document.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${document.pages.size} 页 · $dateText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (document.tags.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = document.tags.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "还没有扫描文档",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "点击右下角按钮，开始第一次扫描",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
