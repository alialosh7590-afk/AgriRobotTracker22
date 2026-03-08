package com.agrirobot.tracker.data

import java.text.SimpleDateFormat
import java.util.*

/**
 * نموذج بيانات لعينة موقع واحدة
 */
data class LocationSample(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val accuracy: Float,
    val timestamp: Long = System.currentTimeMillis()
) {
    /**
     * تحويل العينة إلى صيغة CSV للإرسال عبر Iridium
     * الصيغة: LAT,LON,ALT,ACC,TIMESTAMP
     */
    fun toCsvString(): String {
        val dateFormat = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        val formattedTime = dateFormat.format(Date(timestamp))
        return "%.6f,%.6f,%.1f,%.1f,%s".format(
            latitude, longitude, altitude, accuracy, formattedTime
        )
    }

    override fun toString(): String =
        "Lat: ${"%.6f".format(latitude)}, Lon: ${"%.6f".format(longitude)}, " +
        "Alt: ${"%.1f".format(altitude)}m, Acc: ${"%.1f".format(accuracy)}m"
}

/**
 * نتيجة إرسال البيانات عبر Iridium
 */
sealed class TransmissionResult {
    data class Success(val messageCount: Int, val timestamp: Long = System.currentTimeMillis()) : TransmissionResult()
    data class Failure(val reason: String, val retryCount: Int = 0) : TransmissionResult()
    object InProgress : TransmissionResult()
}

/**
 * حالة الاتصال بوحدة Iridium
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

/**
 * حزمة بيانات للإرسال (تحتوي على 5 عينات)
 */
data class TransmissionPacket(
    val samples: List<LocationSample>,
    val packetId: String = UUID.randomUUID().toString().take(8),
    val createdAt: Long = System.currentTimeMillis()
) {
    /**
     * تحويل الحزمة كاملة إلى سلسلة نصية قابلة للإرسال
     * الصيغة: PKT:ID|عدد_العينات|عينة1;عينة2;...عينة5
     */
    fun toTransmissionString(): String {
        val samplesStr = samples.joinToString(";") { it.toCsvString() }
        return "PKT:$packetId|${samples.size}|$samplesStr"
    }

    fun getSizeInBytes(): Int = toTransmissionString().toByteArray().size
}
