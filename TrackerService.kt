package com.agrirobot.tracker.service

import android.app.*
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.agrirobot.tracker.R
import com.agrirobot.tracker.location.LocationManager
import com.agrirobot.tracker.scheduler.TransmissionScheduler
import com.agrirobot.tracker.serial.IridiumManager
import com.agrirobot.tracker.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * خدمة المقدمة (Foreground Service) لضمان استمرارية التتبع
 * حتى عند إغلاق التطبيق من قِبل المستخدم أو قطع الاتصال
 */
class TrackerService : Service() {

    companion object {
        private const val TAG = "TrackerService"
        private const val CHANNEL_ID = "agri_tracker_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START_TRACKING"
        const val ACTION_STOP = "ACTION_STOP_TRACKING"
    }

    // Binder للسماح للـ Activity بالاتصال بالخدمة
    inner class TrackerBinder : Binder() {
        fun getService(): TrackerService = this@TrackerService
    }

    private val binder = TrackerBinder()

    lateinit var locationManager: LocationManager
        private set
    lateinit var iridiumManager: IridiumManager
        private set
    lateinit var scheduler: TransmissionScheduler
        private set

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "TrackerService created")

        locationManager = LocationManager(applicationContext)
        iridiumManager = IridiumManager(applicationContext)
        scheduler = TransmissionScheduler(locationManager.locationBuffer, iridiumManager)

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTracking()
            ACTION_STOP -> stopSelf()
        }
        return START_STICKY // إعادة تشغيل الخدمة تلقائياً إذا أوقفها النظام
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /**
     * بدء جميع مكونات التتبع
     */
    private fun startTracking() {
        startForeground(NOTIFICATION_ID, buildNotification("Initializing..."))

        // تهيئة وحدة Iridium
        iridiumManager.initialize()

        // بدء تتبع الموقع
        locationManager.startTracking()

        // بدء جدولة الإرسال
        scheduler.start()

        // مراقبة تغييرات الحالة لتحديث الإشعار
        serviceScope.launch {
            locationManager.lastLocation.collectLatest { sample ->
                sample?.let {
                    val msg = "Lat: ${"%.4f".format(it.latitude)}, " +
                              "Lon: ${"%.4f".format(it.longitude)} | " +
                              "Buffer: ${locationManager.locationBuffer.size()}"
                    updateNotification(msg)
                }
            }
        }

        Log.i(TAG, "Tracking started")
    }

    /**
     * إنشاء قناة الإشعارات (مطلوب لـ Android 8.0+)
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Agri Robot Tracker",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Robot location tracking service"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * بناء إشعار الخدمة
     */
    private fun buildNotification(contentText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TrackerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("🌾 Agri Robot Tracker")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_robot_tracker)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_stop, "Stop", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        scheduler.release()
        locationManager.stopTracking()
        iridiumManager.release()
        Log.i(TAG, "TrackerService destroyed")
    }
}
