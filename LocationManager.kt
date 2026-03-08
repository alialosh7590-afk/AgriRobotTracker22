package com.agrirobot.tracker.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import android.util.Log
import com.agrirobot.tracker.data.LocationBuffer
import com.agrirobot.tracker.data.LocationSample
import com.google.android.gms.location.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * مدير الموقع الجغرافي
 * يستخدم FusedLocationProviderClient للحصول على موقع دقيق بكفاءة عالية
 */
class LocationManager(private val context: Context) {

    companion object {
        private const val TAG = "LocationManager"
        private const val UPDATE_INTERVAL_MS = 6_000L      // تحديث كل 6 ثوانٍ
        private const val FASTEST_INTERVAL_MS = 3_000L     // أسرع تحديث ممكن
        private const val SMALLEST_DISPLACEMENT_M = 1f     // أدنى مسافة للتحديث (متر)
    }

    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    val locationBuffer = LocationBuffer(maxSize = 100)

    // StateFlow لمشاركة آخر موقع مع الـ UI
    private val _lastLocation = MutableStateFlow<LocationSample?>(null)
    val lastLocation: StateFlow<LocationSample?> = _lastLocation.asStateFlow()

    // StateFlow لحالة التتبع
    private val _isTracking = MutableStateFlow(false)
    val isTracking: StateFlow<Boolean> = _isTracking.asStateFlow()

    private var locationCallback: LocationCallback? = null

    /**
     * إعداد طلب الموقع بدقة عالية
     */
    private fun buildLocationRequest(): LocationRequest {
        return LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            UPDATE_INTERVAL_MS
        ).apply {
            setMinUpdateIntervalMillis(FASTEST_INTERVAL_MS)
            setMinUpdateDistanceMeters(SMALLEST_DISPLACEMENT_M)
            setWaitForAccurateLocation(false) // لا ننتظر دقة عالية جداً لتجنب التأخير
            setMaxUpdateAgeMillis(UPDATE_INTERVAL_MS * 2)
        }.build()
    }

    /**
     * بدء تتبع الموقع
     * يتطلب صلاحية ACCESS_FINE_LOCATION
     */
    @SuppressLint("MissingPermission")
    fun startTracking() {
        if (_isTracking.value) {
            Log.w(TAG, "Tracking already active")
            return
        }

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { location ->
                    processLocation(location)
                }
            }

            override fun onLocationAvailability(availability: LocationAvailability) {
                if (!availability.isLocationAvailable) {
                    Log.w(TAG, "Location unavailable - GPS signal lost")
                }
            }
        }

        fusedClient.requestLocationUpdates(
            buildLocationRequest(),
            locationCallback!!,
            Looper.getMainLooper()
        ).addOnSuccessListener {
            _isTracking.value = true
            Log.i(TAG, "Location tracking started")
        }.addOnFailureListener { e ->
            Log.e(TAG, "Failed to start location tracking: ${e.message}")
        }
    }

    /**
     * معالجة موقع جديد وإضافته للبفر
     */
    private fun processLocation(location: Location) {
        val sample = LocationSample(
            latitude = location.latitude,
            longitude = location.longitude,
            altitude = if (location.hasAltitude()) location.altitude else 0.0,
            accuracy = if (location.hasAccuracy()) location.accuracy else -1f,
            timestamp = location.time
        )

        locationBuffer.add(sample)
        _lastLocation.value = sample

        Log.d(TAG, "New location: $sample | Buffer size: ${locationBuffer.size()}")
    }

    /**
     * إيقاف تتبع الموقع وتحرير الموارد
     */
    fun stopTracking() {
        locationCallback?.let { callback ->
            fusedClient.removeLocationUpdates(callback)
                .addOnCompleteListener {
                    _isTracking.value = false
                    locationCallback = null
                    Log.i(TAG, "Location tracking stopped")
                }
        }
    }

    /**
     * الحصول على آخر موقع معروف بدون انتظار (للبدء السريع)
     */
    @SuppressLint("MissingPermission")
    fun fetchLastKnownLocation(onResult: (LocationSample?) -> Unit) {
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                val sample = location?.let {
                    LocationSample(it.latitude, it.longitude,
                        it.altitude, it.accuracy, it.time)
                }
                onResult(sample)
            }
            .addOnFailureListener {
                onResult(null)
            }
    }
}
