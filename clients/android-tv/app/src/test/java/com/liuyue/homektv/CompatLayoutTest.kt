package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatLayoutTest {
    @Test
    fun detectsPhoneScreensInBothOrientations() {
        // 常见手机：竖屏 360x800dp、横屏 800x360dp
        assertTrue(CompatLayout.isCompactScreen(360f, 800f))
        assertTrue(CompatLayout.isCompactScreen(800f, 360f))
        assertTrue(CompatLayout.isCompactScreen(411f, 891f))
        // 电视盒子 / 平板：短边 >= 480dp
        assertFalse(CompatLayout.isCompactScreen(960f, 540f))
        assertFalse(CompatLayout.isCompactScreen(800f, 1280f))
        // 异常输入不判定为小屏
        assertFalse(CompatLayout.isCompactScreen(0f, 0f))
    }

    @Test
    fun resolvesCompatModeByPriority() {
        // 未指定时按屏幕自动判断：手机开、电视关
        assertEquals(true, CompatLayout.resolveCompatMode(null, null, compactScreen = true))
        assertEquals(false, CompatLayout.resolveCompatMode(null, null, compactScreen = false))
        // 本地保存的开关优先于自动判断
        assertEquals(true, CompatLayout.resolveCompatMode(null, stored = true, compactScreen = false))
        assertEquals(false, CompatLayout.resolveCompatMode(null, stored = false, compactScreen = true))
        // 启动参数优先级最高
        assertEquals(false, CompatLayout.resolveCompatMode(explicit = false, stored = true, compactScreen = true))
        assertEquals(true, CompatLayout.resolveCompatMode(explicit = true, stored = false, compactScreen = false))
    }

    @Test
    fun qrSizeFitsWithinScreenForPhonePortrait() {
        // 1080x1920 @3x -> 360x640dp
        val px = CompatLayout.qrSizePx(1080, 1920, 3f)
        val sizeDp = px / 3f
        assertTrue("竖屏二维码应受宽度约束", sizeDp <= 360f * CompatLayout.QR_WIDTH_RATIO + 1f)
        assertTrue("二维码不能小于最小可扫码尺寸", sizeDp >= CompatLayout.MIN_QR_DP - 1f)
        assertTrue("二维码不能超过最大尺寸", sizeDp <= CompatLayout.MAX_QR_DP + 1f)
    }

    @Test
    fun qrSizeShrinksInPhoneLandscapeToFitShortHeight() {
        // 1920x1080 @3x -> 640x360dp，横屏高度只有 360dp
        val px = CompatLayout.qrSizePx(1920, 1080, 3f)
        val sizeDp = px / 3f
        assertTrue("横屏二维码应受高度约束", sizeDp <= 360f * CompatLayout.QR_HEIGHT_RATIO + 1f)
        assertTrue("横屏二维码仍要可扫码", sizeDp >= CompatLayout.MIN_QR_DP - 1f)
    }

    @Test
    fun qrSizeStaysUsableOnTinyScreens() {
        val px = CompatLayout.qrSizePx(480, 800, 1.5f)
        assertTrue(px >= 48)
        // 极端尺寸也不能抛异常
        assertTrue(CompatLayout.qrSizePx(0, 0, 1f) > 0)
        assertTrue(CompatLayout.qrSizePx(100, 100, 0f) > 0)
    }
}
