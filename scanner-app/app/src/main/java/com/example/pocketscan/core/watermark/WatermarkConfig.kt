package com.example.pocketscan.core.watermark

/** 九宫格位置。 */
enum class WatermarkPosition(val label: String) {
    TOP_LEFT("左上"), TOP_CENTER("上"), TOP_RIGHT("右上"),
    CENTER_LEFT("左"), CENTER("中"), CENTER_RIGHT("右"),
    BOTTOM_LEFT("左下"), BOTTOM_CENTER("下"), BOTTOM_RIGHT("右下")
}

data class WatermarkConfig(
    val text: String,
    val position: WatermarkPosition = WatermarkPosition.CENTER,
    /** 0.1 ~ 1.0 */
    val alpha: Float = 0.25f,
    /** 文字大小相对页面宽度的比例 */
    val textSizeRatio: Float = 0.05f,
    val color: Int = 0xFF000000.toInt(),
    /** 平铺整页 */
    val tiled: Boolean = false
)
