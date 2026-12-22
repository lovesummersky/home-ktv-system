package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchConfigTest {
    @Test
    fun usesDefaultsWhenLaunchValuesAreBlank() {
        val config = LaunchConfig.from(
            rawApiBaseUrl = null,
            rawRoom = "",
            rawMediaUrl = "   ",
        )

        assertEquals("https://ktv-api.shaolongfei.com", config.apiBaseUrl)
        assertEquals("living-room", config.roomSlug)
        assertNull(config.mediaUrl)
        assertEquals(false, config.roomConnectEnabled)
    }

    @Test
    fun roomConnectIsOptInOnly() {
        assertEquals(
            true,
            LaunchConfig.from(
                rawApiBaseUrl = null,
                rawRoom = null,
                rawMediaUrl = null,
                rawRoomConnect = "true",
            ).roomConnectEnabled,
        )
        assertEquals(
            true,
            LaunchConfig.from(
                rawApiBaseUrl = null,
                rawRoom = null,
                rawMediaUrl = null,
                rawRoomConnect = " 1 ",
            ).roomConnectEnabled,
        )
        assertEquals(
            false,
            LaunchConfig.from(
                rawApiBaseUrl = null,
                rawRoom = null,
                rawMediaUrl = null,
                rawRoomConnect = "false",
            ).roomConnectEnabled,
        )
        assertEquals(
            false,
            LaunchConfig.from(
                rawApiBaseUrl = null,
                rawRoom = null,
                rawMediaUrl = null,
                rawRoomConnect = "unknown",
            ).roomConnectEnabled,
        )
    }

    @Test
    fun trimsExplicitLaunchValuesAndIgnoresRoomOverride() {
        val config = LaunchConfig.from(
            rawApiBaseUrl = " http://192.168.5.64:4000/ ",
            rawRoom = " game-room ",
            rawMediaUrl = " http://192.168.5.64:4000/media/raw/sample.mkv ",
            rawDeviceId = " android-tv-existing ",
            rawDeviceName = " 客厅电视 ",
        )

        assertEquals("http://192.168.5.64:4000", config.apiBaseUrl)
        assertEquals("living-room", config.roomSlug)
        assertEquals("http://192.168.5.64:4000/media/raw/sample.mkv", config.mediaUrl)
        assertEquals("android-tv-existing", config.deviceId)
        assertEquals("客厅电视", config.deviceName)
    }

    @Test
    fun parsesOptionalCompatModeFlag() {
        assertNull(LaunchConfig.from(null, null, null).compatMode)
        assertEquals(
            true,
            LaunchConfig.from(null, null, null, rawCompatMode = "true").compatMode,
        )
        assertEquals(
            false,
            LaunchConfig.from(null, null, null, rawCompatMode = "0").compatMode,
        )
        assertNull(LaunchConfig.from(null, null, null, rawCompatMode = "maybe").compatMode)
    }
}
