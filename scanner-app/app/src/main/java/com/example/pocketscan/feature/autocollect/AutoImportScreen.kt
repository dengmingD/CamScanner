package com.example.pocketscan.feature.autocollect

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.pocketscan.core.autocollect.AutoImportCandidate
import com.example.pocketscan.core.autocollect.AutoImportScanner
import com.example.pocketscan.core.data.DocumentRepository
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoImportScreen(
    repository: DocumentRepository,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var candidates by remember { mutableStateOf<List<AutoImportCandidate>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var choosing by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var skipped by remember { mutableStateOf(0) }
    var importProgress by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            choosing = true
            runCatching { AutoImportScanner.resolve(context, uris) }
                .onSuccess { found ->
                    val done = AutoImportScanner.loadDoneKeys(context)
                    val fresh = found.filter { it.dedupeKey !in done }
                    skipped = found.size - fresh.size
                    candidates = fresh
                    selected = fresh.map { it.dedupeKey }.toSet()
                    if (fresh.isEmpty()) {
                        val message = if (skipped > 0) {
                            "选中的文件都已收录过"
                        } else {
                            "没有可收录的 PDF 或图片"
                        }
                        snackbar.showSnackbar(message)
                    }
                }
                .onFailure { snackbar.showSnackbar(it.message ?: "读取文件失败") }
            choosing = false
        }
    }

    fun pickFiles() {
        filePicker.launch(arrayOf("application/pdf", "image/*"))
    }

    fun importSelected() {
        val targets = candidates.filter { it.dedupeKey in selected }
        if (targets.isEmpty() || importing) return
        scope.launch {
            importing = true
            var success = 0
            var failed = 0
            val doneKeys = mutableListOf<String>()
            targets.forEachIndexed { index, candidate ->
                importProgress = "${index + 1}/${targets.size}"
                val ok = runCatching {
                    AutoImportScanner.import(context, repository, candidate)
                }.getOrDefault(false)
                if (ok) {
                    success++
                    doneKeys += candidate.dedupeKey
                } else {
                    failed++
                }
            }
            AutoImportScanner.markDone(context, doneKeys)
            candidates = candidates.filterNot { it.dedupeKey in doneKeys }
            selected = emptySet()
            importing = false
            importProgress = ""
            val suffix = if (failed > 0) "，失败 $failed 个" else ""
            snackbar.showSnackbar("已收录 $success 个文件$suffix")
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("本机文档收录") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { pickFiles() },
                        enabled = !choosing && !importing
                    ) {
                        if (choosing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.Add, contentDescription = "选择文件")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            if (candidates.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                selected = if (selected.size == candidates.size) {
                                    emptySet()
                                } else {
                                    candidates.map { it.dedupeKey }.toSet()
                                }
                            },
                            enabled = !importing
                        ) {
                            Text(if (selected.size == candidates.size) "取消全选" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = { importSelected() },
                            enabled = selected.isNotEmpty() && !importing
                        ) {
                            Text("收录选中 (${selected.size})")
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (candidates.isEmpty()) {
                SelectPrompt(
                    skipped = skipped,
                    onPick = { pickFiles() }
                )
            } else {
                if (importing) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "正在收录 $importProgress",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                Text(
                    text = if (skipped > 0) {
                        "已选择 ${candidates.size} 个新文件，跳过 $skipped 个已收录文件"
                    } else {
                        "已选择 ${candidates.size} 个文件"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(candidates, key = { it.dedupeKey }) { candidate ->
                        CandidateRow(
                            candidate = candidate,
                            checked = candidate.dedupeKey in selected,
                            onToggle = {
                                selected = if (candidate.dedupeKey in selected) {
                                    selected - candidate.dedupeKey
                                } else {
                                    selected + candidate.dedupeKey
                                }
                            }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectPrompt(skipped: Int, onPick: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            )
            Spacer(Modifier.height(16.dp))
            Text("选择要收录的文件", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "支持 PDF 和图片，已收录的文件会自动跳过。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (skipped > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "上次选择中已跳过 $skipped 个文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(20.dp))
            Button(onClick = onPick) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("选择文件")
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: AutoImportCandidate,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = if (candidate.isPdf) {
                Icons.Outlined.PictureAsPdf
            } else {
                Icons.Outlined.Image
            },
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${if (candidate.isPdf) "PDF" else "图片"} · ${formatSize(candidate.size)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "未知大小"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.getDefault(), "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.getDefault(), "%.1f MB", mb)
}
