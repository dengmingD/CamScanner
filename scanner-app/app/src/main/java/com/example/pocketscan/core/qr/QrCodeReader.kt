package com.example.pocketscan.core.qr

import android.graphics.Bitmap
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 基于 ZXing 的二维码/条码识别，对应扫描全能王的 ZXingUtils。
 *
 * 先按原图解码一次，失败后再用反相像素重试，适配深色背景的码。
 */
object QrCodeReader {

    private const val TAG = "PocketScanQr"

    /** 解码前把长边压到该尺寸，兼顾速度与识别率。 */
    private const val MAX_SIDE = 1600

    data class Result(val text: String, val format: String)

    private val hints: Map<DecodeHintType, Any> = hashMapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(
            BarcodeFormat.AZTEC,
            BarcodeFormat.CODABAR,
            BarcodeFormat.CODE_39,
            BarcodeFormat.CODE_93,
            BarcodeFormat.CODE_128,
            BarcodeFormat.DATA_MATRIX,
            BarcodeFormat.EAN_8,
            BarcodeFormat.EAN_13,
            BarcodeFormat.ITF,
            BarcodeFormat.MAXICODE,
            BarcodeFormat.PDF_417,
            BarcodeFormat.QR_CODE,
            BarcodeFormat.RSS_14,
            BarcodeFormat.RSS_EXPANDED,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.UPC_EAN_EXTENSION
        ),
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true
    )

    fun decode(source: Bitmap): Result? {
        val bitmap = scaleIfNeeded(source)
        try {
            decodeOnce(bitmap, inverted = false)?.let { return it }
            return decodeOnce(bitmap, inverted = true)
        } finally {
            if (bitmap !== source) bitmap.recycle()
        }
    }

    private fun decodeOnce(bitmap: Bitmap, inverted: Boolean): Result? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val data = if (inverted) IntArray(pixels.size) { pixels[it].inv() } else pixels
        return runCatching {
            val source = RGBLuminanceSource(width, height, data)
            val binary = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply { setHints(hints) }
            val result = reader.decode(binary)
            Result(result.text, result.barcodeFormat.name)
        }.getOrElse { error ->
            Log.d(TAG, "解码失败 inverted=$inverted: ${error.message}")
            null
        }
    }

    private fun scaleIfNeeded(source: Bitmap): Bitmap {
        val maxSide = max(source.width, source.height)
        if (maxSide <= MAX_SIDE) return source
        val scale = MAX_SIDE.toFloat() / maxSide
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).roundToInt().coerceAtLeast(1),
            (source.height * scale).roundToInt().coerceAtLeast(1),
            true
        )
    }
}
