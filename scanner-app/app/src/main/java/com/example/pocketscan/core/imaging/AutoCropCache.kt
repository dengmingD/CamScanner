package com.example.pocketscan.core.imaging

import android.graphics.PointF

/**
 * 拍照后到进入编辑页之间的临时缓存：把自动检测出的角点按 pageId 带给 EditorScreen。
 * 只保留一次，EditorScreen 读取后立即移除。
 */
object AutoCropCache {

    private val cache = LinkedHashMap<Long, List<PointF>>()

    @Synchronized
    fun put(pageId: Long, corners: List<PointF>) {
        cache[pageId] = corners
    }

    @Synchronized
    fun consume(pageId: Long): List<PointF>? = cache.remove(pageId)

    @Synchronized
    fun clear() {
        cache.clear()
    }
}
