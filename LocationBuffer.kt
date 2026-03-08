package com.agrirobot.tracker.data

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * مدير البفر المؤقت لتخزين عينات الموقع
 * يستخدم CopyOnWriteArrayList لضمان أمان الخيوط (Thread-Safety)
 */
class LocationBuffer(private val maxSize: Int = 100) {

    companion object {
        private const val TAG = "LocationBuffer"
        const val BATCH_SIZE = 5
    }

    // استخدام CopyOnWriteArrayList لضمان thread-safety عند القراءة/الكتابة من خيوط متعددة
    private val buffer: CopyOnWriteArrayList<LocationSample> = CopyOnWriteArrayList()

    /**
     * إضافة عينة موقع جديدة إلى البفر
     * إذا امتلأ البفر، يتم حذف العينة الأقدم
     */
    fun add(sample: LocationSample) {
        synchronized(this) {
            if (buffer.size >= maxSize) {
                buffer.removeAt(0) // FIFO: حذف الأقدم
                Log.d(TAG, "Buffer full, removed oldest sample")
            }
            buffer.add(sample)
            Log.d(TAG, "Sample added. Buffer size: ${buffer.size}")
        }
    }

    /**
     * استرجاع آخر N عينة من البفر بدون حذف
     */
    fun peekLast(count: Int = BATCH_SIZE): List<LocationSample> {
        val currentBuffer = buffer.toList()
        return if (currentBuffer.size <= count) {
            currentBuffer.toList()
        } else {
            currentBuffer.takeLast(count)
        }
    }

    /**
     * استرجاع آخر N عينة وحذفها من البفر (للإرسال)
     */
    fun pollBatch(count: Int = BATCH_SIZE): List<LocationSample> {
        synchronized(this) {
            val available = buffer.size
            val toTake = minOf(count, available)
            if (toTake == 0) return emptyList()

            val batch = buffer.takeLast(toTake).toList()
            // حذف العناصر المأخوذة
            repeat(toTake) {
                if (buffer.isNotEmpty()) buffer.removeAt(buffer.size - 1)
            }
            Log.d(TAG, "Polled $toTake samples. Remaining: ${buffer.size}")
            return batch
        }
    }

    /**
     * إنشاء حزمة إرسال من آخر العينات (بدون حذف)
     */
    fun createTransmissionPacket(): TransmissionPacket? {
        val samples = peekLast(BATCH_SIZE)
        return if (samples.isNotEmpty()) {
            TransmissionPacket(samples)
        } else {
            Log.w(TAG, "Buffer is empty, cannot create packet")
            null
        }
    }

    fun size(): Int = buffer.size
    fun isEmpty(): Boolean = buffer.isEmpty()
    fun clear() { buffer.clear() }

    fun getAllSamples(): List<LocationSample> = buffer.toList()
}
