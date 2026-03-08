package com.agrirobot.tracker.scheduler

import android.util.Log
import com.agrirobot.tracker.data.LocationBuffer
import com.agrirobot.tracker.data.TransmissionResult
import com.agrirobot.tracker.serial.IridiumManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.*

/**
 * مجدول إرسال البيانات
 * يجمع عينات الموقع ويرسلها كل 30 ثانية عبر Iridium 9602
 */
class TransmissionScheduler(
    private val locationBuffer: LocationBuffer,
    private val iridiumManager: IridiumManager
) {
    companion object {
        private const val TAG = "TransmissionScheduler"
        private const val SEND_INTERVAL_MS = 30_000L  // إرسال كل 30 ثانية
    }

    data class SchedulerStats(
        val totalAttempts: Int = 0,
        val successCount: Int = 0,
        val failureCount: Int = 0,
        val lastTransmissionTime: Long? = null,
        val nextTransmissionIn: Long = SEND_INTERVAL_MS
    ) {
        val successRate: Float get() = if (totalAttempts == 0) 0f
            else successCount.toFloat() / totalAttempts * 100
    }

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    private val _lastLog = MutableStateFlow("")
    val lastLog: StateFlow<String> = _lastLog.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var schedulerJob: Job? = null

    /**
     * بدء جدولة الإرسال
     */
    fun start() {
        if (_isRunning.value) {
            Log.w(TAG, "Scheduler already running")
            return
        }

        schedulerJob = scope.launch {
            _isRunning.value = true
            log("Scheduler started — interval: ${SEND_INTERVAL_MS / 1000}s")

            while (isActive) {
                delay(SEND_INTERVAL_MS)
                if (isActive) {
                    performTransmissionCycle()
                }
            }
        }
    }

    /**
     * تنفيذ دورة إرسال واحدة
     */
    private suspend fun performTransmissionCycle() {
        if (locationBuffer.isEmpty()) {
            log("Buffer empty — skipping transmission cycle")
            return
        }

        val packet = locationBuffer.createTransmissionPacket()
        if (packet == null) {
            log("Failed to create transmission packet")
            return
        }

        log("Transmitting ${packet.samples.size} location samples (PKT:${packet.packetId})")
        log("Payload: ${packet.toTransmissionString().take(80)}...")

        val result = iridiumManager.transmitPacket(packet)

        updateStats(result)

        when (result) {
            is TransmissionResult.Success -> {
                log("✓ Transmission successful — ${packet.samples.size} samples sent")
            }
            is TransmissionResult.Failure -> {
                log("✗ Transmission failed (attempt ${result.retryCount}): ${result.reason}")
            }
            TransmissionResult.InProgress -> { /* handled elsewhere */ }
        }
    }

    /**
     * تحديث إحصائيات الإرسال
     */
    private fun updateStats(result: TransmissionResult) {
        val current = _stats.value
        _stats.value = when (result) {
            is TransmissionResult.Success -> current.copy(
                totalAttempts = current.totalAttempts + 1,
                successCount = current.successCount + 1,
                lastTransmissionTime = System.currentTimeMillis()
            )
            is TransmissionResult.Failure -> current.copy(
                totalAttempts = current.totalAttempts + 1,
                failureCount = current.failureCount + 1
            )
            else -> current
        }
    }

    private fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val fullMsg = "[$time] $message"
        Log.i(TAG, fullMsg)
        _lastLog.value = fullMsg
    }

    /**
     * إيقاف الجدولة
     */
    fun stop() {
        schedulerJob?.cancel()
        schedulerJob = null
        _isRunning.value = false
        log("Scheduler stopped")
    }

    fun release() {
        stop()
        scope.cancel()
    }
}
