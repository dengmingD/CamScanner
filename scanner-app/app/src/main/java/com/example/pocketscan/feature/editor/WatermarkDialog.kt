package com.example.pocketscan.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.pocketscan.core.watermark.WatermarkConfig
import com.example.pocketscan.core.watermark.WatermarkPosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val COLOR_OPTIONS = listOf(
    "黑色" to 0xFF000000.toInt(),
    "灰色" to 0xFF757575.toInt(),
    "红色" to 0xFFD32F2F.toInt(),
    "蓝色" to 0xFF1565C0.toInt()
)

private val POSITION_ROWS = listOf(
    listOf(
        WatermarkPosition.TOP_LEFT to "↖",
        WatermarkPosition.TOP_CENTER to "↑",
        WatermarkPosition.TOP_RIGHT to "↗"
    ),
    listOf(
        WatermarkPosition.CENTER_LEFT to "←",
        WatermarkPosition.CENTER to "·",
        WatermarkPosition.CENTER_RIGHT to "→"
    ),
    listOf(
        WatermarkPosition.BOTTOM_LEFT to "↙",
        WatermarkPosition.BOTTOM_CENTER to "↓",
        WatermarkPosition.BOTTOM_RIGHT to "↘"
    )
)

@Composable
fun WatermarkDialog(
    onDismiss: () -> Unit,
    onConfirm: (WatermarkConfig) -> Unit
) {
    val defaultText = remember {
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
    }
    var text by remember { mutableStateOf(defaultText) }
    var position by remember { mutableStateOf(WatermarkPosition.CENTER) }
    var alpha by remember { mutableStateOf(0.25f) }
    var sizeRatio by remember { mutableStateOf(0.05f) }
    var color by remember { mutableStateOf(COLOR_OPTIONS.first().second) }
    var tiled by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("文字水印") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("水印文字") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("位置", style = MaterialTheme.typography.labelLarge)
                POSITION_ROWS.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEach { (item, label) ->
                            FilterChip(
                                selected = position == item,
                                onClick = { position = item },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Text("颜色", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    COLOR_OPTIONS.forEach { (name, value) ->
                        FilterChip(
                            selected = color == value,
                            onClick = { color = value },
                            label = { Text(name) }
                        )
                    }
                }

                Text(
                    "不透明度 ${(alpha * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = alpha,
                    onValueChange = { alpha = it },
                    valueRange = 0.1f..1f
                )

                Text(
                    "字号 ${(sizeRatio * 100).roundToInt()}% 页宽",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = sizeRatio,
                    onValueChange = { sizeRatio = it },
                    valueRange = 0.02f..0.12f
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("平铺整页", style = MaterialTheme.typography.labelLarge)
                    Switch(checked = tiled, onCheckedChange = { tiled = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        WatermarkConfig(
                            text = text.trim(),
                            position = position,
                            alpha = alpha,
                            textSizeRatio = sizeRatio,
                            color = color,
                            tiled = tiled
                        )
                    )
                },
                enabled = text.isNotBlank()
            ) {
                Text("应用")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
