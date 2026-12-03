package com.example.pocketscan.feature.document

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.model.ReceiptInfo
import com.example.pocketscan.core.model.ScanDocument
import com.example.pocketscan.core.ocr.OcrEngine
import com.example.pocketscan.core.receipt.ReceiptExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 票据要素表单：打开时对每页做本地抽取（没有 OCR 缓存则先识别），
 * 允许手工修正后保存，并可导出 CSV。
 */
@Composable
fun ReceiptFieldsDialog(
    repository: DocumentRepository,
    document: ScanDocument,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drafts = remember(document.id) { mutableStateListOf<ReceiptInfo>() }
    var loading by remember(document.id) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(document.id) {
        val pages = document.pages.sortedBy { it.orderIndex }
        val initial = withContext(Dispatchers.IO) {
            val saved = repository.getReceipts(document.id).associateBy { it.pageId }
            pages.map { page ->
                val existing = saved[page.id]
                if (existing != null && existing.hasContent()) {
                    existing
                } else {
                    val text = page.ocrText.ifBlank { recognize(repository, page.id, context) }
                    val extracted = ReceiptExtractor.extract(text)
                    ReceiptInfo(
                        pageId = page.id,
                        documentId = document.id,
                        date = extracted.date,
                        merchant = extracted.merchant,
                        amount = extracted.amount,
                        currency = extracted.currency,
                        category = extracted.category
                    )
                }
            }
        }
        drafts.clear()
        drafts.addAll(initial)
        loading = false
    }

    fun update(index: Int, transform: (ReceiptInfo) -> ReceiptInfo) {
        if (index in drafts.indices) drafts[index] = transform(drafts[index])
    }

    val save: (Boolean) -> Unit = { export ->
        busy = true
        scope.launch {
            runCatching {
                repository.saveReceipts(drafts.toList())
                if (export) {
                    val file = repository.exportReceiptsCsv(document.id)
                    shareCsv(context, file)
                    "已导出 ${file.name}"
                } else {
                    "已保存票据信息"
                }
            }.onSuccess(onMessage)
                .onFailure { onMessage(it.message ?: "操作失败") }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("票据信息") },
        text = {
            Box(modifier = Modifier.heightIn(max = 460.dp)) {
                if (loading) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "正在识别票据…",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        drafts.forEachIndexed { index, receipt ->
                            ReceiptCard(
                                index = index,
                                receipt = receipt,
                                onChange = { transform -> update(index, transform) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { save(true) },
                    enabled = !loading && !busy && drafts.isNotEmpty()
                ) {
                    Text("导出 CSV")
                }
                TextButton(
                    onClick = { save(false) },
                    enabled = !loading && !busy && drafts.isNotEmpty()
                ) {
                    Text(if (busy) "保存中…" else "保存")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun ReceiptCard(
    index: Int,
    receipt: ReceiptInfo,
    onChange: ((ReceiptInfo) -> ReceiptInfo) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "第 ${index + 1} 页",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactField(
                    value = receipt.date,
                    label = "日期",
                    modifier = Modifier.weight(1f),
                    onValueChange = { v -> onChange { info -> info.copy(date = v) } }
                )
                CompactField(
                    value = receipt.amount,
                    label = "金额",
                    modifier = Modifier.weight(1f),
                    keyboardType = KeyboardType.Decimal,
                    onValueChange = { v -> onChange { info -> info.copy(amount = v) } }
                )
            }
            CompactField(
                value = receipt.merchant,
                label = "商家",
                modifier = Modifier.fillMaxWidth(),
                onValueChange = { v -> onChange { info -> info.copy(merchant = v) } }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactField(
                    value = receipt.currency,
                    label = "币种",
                    modifier = Modifier.weight(1f),
                    onValueChange = { v -> onChange { info -> info.copy(currency = v) } }
                )
                CompactField(
                    value = receipt.category,
                    label = "分类",
                    modifier = Modifier.weight(1f),
                    onValueChange = { v -> onChange { info -> info.copy(category = v) } }
                )
            }
            CompactField(
                value = receipt.note,
                label = "备注",
                modifier = Modifier.fillMaxWidth(),
                onValueChange = { v -> onChange { info -> info.copy(note = v) } }
            )
        }
    }
}

@Composable
private fun CompactField(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier
    )
}

private suspend fun recognize(
    repository: DocumentRepository,
    pageId: Long,
    context: Context
): String = withContext(Dispatchers.Default) {
    val bitmap = repository.loadPageBitmap(pageId) ?: return@withContext ""
    try {
        val text = OcrEngine.recognize(context, bitmap).joinToString("\n") { it.text }
        if (text.isNotBlank()) repository.updatePageOcr(pageId, text)
        text
    } finally {
        bitmap.recycle()
    }
}

private fun ReceiptInfo.hasContent(): Boolean =
    date.isNotBlank() || merchant.isNotBlank() || amount.isNotBlank() ||
        currency.isNotBlank() || note.isNotBlank() || category.isNotBlank()

private fun shareCsv(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "分享 CSV"))
}
