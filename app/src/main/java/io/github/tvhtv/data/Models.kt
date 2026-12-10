package io.github.tvhtv.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class GridResponse<T>(
    val entries: List<T> = emptyList(),
    val total: Int = 0,
    val totalCount: Int = 0,
) {
    val count: Int get() = maxOf(total, totalCount)
}

@Serializable
data class ServerInfo(
    @SerialName("sw_version") val swVersion: String = "",
    @SerialName("api_version") val apiVersion: Int = 0,
    val name: String = "",
)

@Serializable
data class Channel(
    val uuid: String,
    val enabled: Boolean = true,
    val name: String = "",
    // tvheadend may send this as a number (1) or a string ("1.2")
    val number: JsonPrimitive? = null,
    @SerialName("icon_public_url") val icon: String? = null,
) {
    private val numberValue: Double? get() = number?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0 }

    val displayNumber: String
        get() = numberValue?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: ""

    val sortKey: Double get() = numberValue ?: Double.MAX_VALUE
}

@Serializable
data class EpgEvent(
    val eventId: Long,
    val channelUuid: String = "",
    val channelName: String = "",
    val start: Long = 0,
    val stop: Long = 0,
    val title: String = "",
    val subtitle: String = "",
    val summary: String = "",
    val description: String = "",
    val episodeOnscreen: String = "",
    val image: String? = null,
    val dvrUuid: String? = null,
    val dvrState: String? = null,
) {
    val isRecordingScheduled: Boolean get() = dvrUuid != null
    val bestDescription: String get() = description.ifBlank { summary.ifBlank { subtitle } }
}

@Serializable
data class DvrEntry(
    val uuid: String,
    @SerialName("disp_title") val title: String = "",
    @SerialName("disp_subtitle") val subtitle: String = "",
    @SerialName("disp_summary") val summary: String = "",
    @SerialName("disp_description") val description: String = "",
    val channel: String = "",
    @SerialName("channelname") val channelName: String = "",
    val start: Long = 0,
    val stop: Long = 0,
    val duration: Long = 0,
    val filesize: Long = 0,
    @SerialName("sched_status") val schedStatus: String = "",
    val status: String = "",
    val url: String = "",
) {
    val isRecording: Boolean get() = schedStatus == "recording"
    val bestDescription: String get() = description.ifBlank { summary.ifBlank { subtitle } }
}

@Serializable
data class ProfileEntry(
    val key: String = "",
    @SerialName("val") val name: String = "",
)

class TvhException(val code: Int, message: String) : Exception(message)
