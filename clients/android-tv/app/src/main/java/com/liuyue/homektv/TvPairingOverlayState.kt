package com.liuyue.homektv

data class TvPairingOverlayState(
    val showIdlePairing: Boolean,
    val showStandaloneHome: Boolean,
    val showIdleBackground: Boolean,
    val showPlayingQr: Boolean,
    val showPlaybackHud: Boolean,
    val qrPayload: String?,
) {
    companion object {
        fun from(
            roomModeActive: Boolean,
            snapshot: RoomSnapshot?,
            standaloneIdle: Boolean = false,
        ): TvPairingOverlayState {
            if (!roomModeActive) {
                if (standaloneIdle) {
                    return TvPairingOverlayState(
                        showIdlePairing = false,
                        showStandaloneHome = true,
                        showIdleBackground = true,
                        showPlayingQr = false,
                        showPlaybackHud = false,
                        qrPayload = null,
                    )
                }
                return TvPairingOverlayState(
                    showIdlePairing = false,
                    showStandaloneHome = false,
                    showIdleBackground = false,
                    showPlayingQr = false,
                    showPlaybackHud = true,
                    qrPayload = null,
                )
            }

            val qrPayload = snapshot?.pairing?.qrPayload?.takeIf { it.isNotBlank() }
            val isPlaying = snapshot?.currentTarget != null
            return TvPairingOverlayState(
                showIdlePairing = !isPlaying,
                showStandaloneHome = false,
                showIdleBackground = !isPlaying,
                showPlayingQr = isPlaying && qrPayload != null,
                showPlaybackHud = isPlaying,
                qrPayload = qrPayload,
            )
        }
    }
}
