package com.liuyue.homektv

data class LaunchConfig(
    val apiBaseUrl: String,
    val roomSlug: String,
    val mediaUrl: String?,
    val deviceId: String?,
    val deviceName: String,
    val roomConnectEnabled: Boolean = DEFAULT_ROOM_CONNECT,
    val compatMode: Boolean? = null,
) {
    companion object {
        // 默认关闭房间连接：打开 APP 直接进入本地主界面。
        // 需要恢复房间注册/点歌联动时，改为 true，或启动时传入 --ez roomConnect true。
        const val DEFAULT_ROOM_CONNECT = false
        private const val DEFAULT_API_BASE_URL = "https://ktv-api.shaolongfei.com"
        private const val DEFAULT_ROOM_SLUG = "living-room"
        private const val DEFAULT_DEVICE_NAME = "HomeKTV Android TV"

        fun from(
            rawApiBaseUrl: String?,
            rawRoom: String?,
            rawMediaUrl: String?,
            rawDeviceId: String? = null,
            rawDeviceName: String? = null,
            rawRoomConnect: String? = null,
            rawCompatMode: String? = null,
        ): LaunchConfig {
            return LaunchConfig(
                apiBaseUrl = rawApiBaseUrl.cleanUrl() ?: DEFAULT_API_BASE_URL,
                roomSlug = DEFAULT_ROOM_SLUG,
                mediaUrl = rawMediaUrl.cleanUrl(),
                deviceId = rawDeviceId.cleanValue(),
                deviceName = rawDeviceName.cleanValue() ?: DEFAULT_DEVICE_NAME,
                roomConnectEnabled = parseFlag(rawRoomConnect) ?: DEFAULT_ROOM_CONNECT,
                compatMode = parseFlag(rawCompatMode),
            )
        }

        private fun parseFlag(raw: String?): Boolean? {
            return when (raw?.cleanValue()?.lowercase()) {
                null -> null
                "1", "true", "yes", "on" -> true
                "0", "false", "no", "off" -> false
                else -> null
            }
        }

        private fun String?.cleanValue(): String? {
            val value = this?.trim()
            return value?.takeIf { it.isNotEmpty() }
        }

        private fun String?.cleanUrl(): String? {
            return cleanValue()?.trimEnd('/')
        }
    }
}
