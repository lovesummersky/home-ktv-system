package com.liuyue.homektv

data class AudioTrackOption(
    val id: Int,
    val name: String?,
)

const val AUDIO_TRACK_UNLOADED_TEXT = "音轨未加载"
const val AUDIO_TRACK_LOADING_TEXT = "正在读取音轨"
const val AUDIO_TRACK_DEFAULT_TEXT = "默认音轨"

fun selectableAudioTracks(rawTracks: List<AudioTrackOption>?): List<AudioTrackOption> {
    return rawTracks.orEmpty().filter { it.id >= 0 }
}

fun describeAudioTrackState(rawTracks: List<AudioTrackOption>?, currentTrackId: Int, vocalMode: String? = null): String {
    val tracks = selectableAudioTracks(rawTracks)
    if (tracks.isEmpty()) {
        return AUDIO_TRACK_UNLOADED_TEXT
    }

    val currentIndex = tracks.indexOfFirst { it.id == currentTrackId }
    val trackText = if (currentIndex >= 0) {
        "音轨 ${currentIndex + 1}/${tracks.size}"
    } else {
        "音轨 ${tracks.size} 条"
    }
    return vocalMode.displayVocalModePrefix()?.let { "$it · $trackText" } ?: trackText
}

/**
 * HUD 音轨文案：读到轨道就显示数量/当前轨；正在播放但 libVLC 一直不给轨道列表时，
 * 先显示「正在读取音轨」，超过等待时间后回落为「默认音轨」，避免永远卡在读取中。
 */
fun describeAudioTrackDisplay(
    rawTracks: List<AudioTrackOption>?,
    currentTrackId: Int,
    hasMedia: Boolean,
    timedOut: Boolean,
    vocalMode: String? = null,
): String {
    val label = describeAudioTrackState(rawTracks, currentTrackId, vocalMode)
    return when {
        label != AUDIO_TRACK_UNLOADED_TEXT -> label
        !hasMedia -> AUDIO_TRACK_UNLOADED_TEXT
        timedOut -> AUDIO_TRACK_DEFAULT_TEXT
        else -> AUDIO_TRACK_LOADING_TEXT
    }
}

fun chooseAudioTrackForRef(tracks: List<AudioTrackOption>, trackRef: TrackRef): AudioTrackOption? {
    val selectable = selectableAudioTracks(tracks)
    if (selectable.isEmpty()) {
        return null
    }

    if (trackRef.index > 0) {
        selectable.getOrNull(trackRef.index - 1)?.let { return it }
    }

    selectable.getOrNull(trackRef.index)?.let { return it }

    val numericId = trackRef.id.toIntFromTrackId()
    if (numericId != null) {
        selectable.firstOrNull { it.id == numericId }?.let { return it }
    }

    val label = trackRef.label.trim()
    return if (label.isNotEmpty()) {
        selectable.firstOrNull { it.name?.contains(label, ignoreCase = true) == true }
    } else {
        null
    }
}

fun AudioTrackOption.displayName(index: Int): String {
    val cleanName = name?.trim()?.takeIf { it.isNotEmpty() && it != "Track ${index + 1}" }
    return cleanName ?: "音轨 ${index + 1}"
}

private fun String.toIntFromTrackId(): Int? {
    val value = trim()
    if (value.isEmpty()) {
        return null
    }
    return if (value.startsWith("0x", ignoreCase = true)) {
        value.drop(2).toIntOrNull(16)
    } else {
        value.toIntOrNull()
    }
}

private fun String?.displayVocalModePrefix(): String? {
    return when (this) {
        "original" -> "原唱"
        "instrumental" -> "伴唱"
        else -> null
    }
}
