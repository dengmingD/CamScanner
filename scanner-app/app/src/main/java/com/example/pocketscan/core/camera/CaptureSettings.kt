package com.example.pocketscan.core.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Size
import kotlin.math.abs
import java.util.Locale

/** 拍摄页的闪光模式与像素档位，持久化到独立 SharedPreferences。 */
object CaptureSettings {

    enum class Flash {
        OFF,
        AUTO,
        ON,
        TORCH;

        fun next(): Flash = entries[(ordinal + 1) % entries.size]

        val label: String
            get() = when (this) {
                OFF -> "关闭"
                AUTO -> "自动"
                ON -> "开启"
                TORCH -> "常亮"
            }
    }

    data class PixelOption(val size: Size, val isMax: Boolean = false) {
        val key: String get() = "${size.width}x${size.height}"
        val megaPixels: Double get() = size.width.toDouble() * size.height / 1_000_000.0
        val label: String get() = if (isMax) "最高" else String.format(Locale.US, "%.0fMP", megaPixels)
        val description: String get() = "${size.width}×${size.height}"
    }

    private const val PREFS = "capture_settings"
    private const val KEY_FLASH = "flash_mode"
    private const val KEY_PIXEL = "pixel_size"
    private const val KEY_PIXEL_AUTO = "auto"

    fun loadFlash(context: Context): Flash {
        val name = prefs(context).getString(KEY_FLASH, Flash.OFF.name) ?: Flash.OFF.name
        return runCatching { Flash.valueOf(name) }.getOrDefault(Flash.OFF)
    }

    fun saveFlash(context: Context, flash: Flash) {
        prefs(context).edit().putString(KEY_FLASH, flash.name).apply()
    }

    fun loadPixelKey(context: Context): String =
        prefs(context).getString(KEY_PIXEL, KEY_PIXEL_AUTO) ?: KEY_PIXEL_AUTO

    fun savePixelKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_PIXEL, key).apply()
    }

    /**
     * 后摄 JPEG 输出尺寸里挑 4 档：2MP / 5MP / 8MP / 最高。
     * 过滤规则与扫描全能王一致：宽高比 1.0~1.8、宽度至少 1024、按分辨率去重。
     */
    fun pixelOptions(context: Context): List<PixelOption> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return emptyList()
        val cameraId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull() ?: return emptyList()
        val characteristics = runCatching {
            manager.getCameraCharacteristics(cameraId)
        }.getOrNull() ?: return emptyList()
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return emptyList()
        val sizes = map.getOutputSizes(ImageFormat.JPEG)
            ?.asSequence()
            ?.filter { it.width >= 1024 && it.height > 0 }
            ?.filter {
                // 只保留 4:3 档位，避免与预览比例冲突导致 CameraX 回退到更小尺寸
                val ratio = maxOf(it.width, it.height).toFloat() / minOf(it.width, it.height)
                ratio in 1.30f..1.40f
            }
            ?.distinctBy { "${it.width}x${it.height}" }
            ?.toList()
            .orEmpty()
        if (sizes.isEmpty()) return emptyList()

        val maxSize = sizes.maxByOrNull { it.width.toLong() * it.height } ?: return emptyList()
        val chosen = LinkedHashSet<Size>()
        listOf(2_000_000, 5_000_000, 8_000_000).forEach { target ->
            sizes.minByOrNull { abs(it.width.toLong() * it.height - target) }
                ?.let { chosen.add(it) }
        }
        chosen.add(maxSize)
        return chosen
            .sortedByDescending { it.width.toLong() * it.height }
            .map { PixelOption(it, isMax = it == maxSize) }
    }

    fun resolve(options: List<PixelOption>, key: String): PixelOption? {
        if (options.isEmpty()) return null
        val fallback = options.minByOrNull {
            abs(it.size.width.toLong() * it.size.height - 8_000_000L)
        } ?: options.first()
        if (key == KEY_PIXEL_AUTO) return fallback
        return options.firstOrNull { it.key == key } ?: fallback
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
