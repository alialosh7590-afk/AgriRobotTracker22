package com.agrirobot.tracker.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agrirobot.tracker.data.ConnectionState
import com.agrirobot.tracker.data.LocationSample
import com.agrirobot.tracker.data.TransmissionResult
import com.agrirobot.tracker.scheduler.TransmissionScheduler
import com.agrirobot.tracker.service.TrackerService
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * ViewModel للشاشة الرئيسية
 * يتوسط بين الـ Service والـ UI
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private var trackerService: TrackerService? = null

    // حالة UI المجمعة
    data class UiState(
        val isTracking: Boolean = false,
        val lastLocation: LocationSample? = null,
        val bufferSize: Int = 0,
        val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
        val lastTransmission: TransmissionResult? = null,
        val schedulerRunning: Boolean = false,
        val lastLog: String = "Ready",
        val stats: TransmissionScheduler.SchedulerStats = TransmissionScheduler.SchedulerStats()
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _isServiceBound = MutableStateFlow(false)
    val isServiceBound: StateFlow<Boolean> = _isServiceBound.asStateFlow()

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TrackerService.TrackerBinder
            trackerService = binder.getService()
            _isServiceBound.value = true
            observeServiceData()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            trackerService = null
            _isServiceBound.value = false
        }
    }

    /**
     * ربط الـ ViewModel بالخدمة
     */
    fun bindService() {
        val intent = Intent(getApplication(), TrackerService::class.java)
        getApplication<Application>().bindService(
            intent, serviceConnection, Context.BIND_AUTO_CREATE
        )
    }

    /**
     * بدء الخدمة والتتبع
     */
    fun startTracking() {
        val app = getApplication<Application>()
        val intent = Intent(app, TrackerService::class.java).apply {
            action = TrackerService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            app.startForegroundService(intent)
        } else {
            app.startService(intent)
        }
        bindService()
    }

    /**
     * إيقاف التتبع
     */
    fun stopTracking() {
        val app = getApplication<Application>()
        val intent = Intent(app, TrackerService::class.java).apply {
            action = TrackerService.ACTION_STOP
        }
        app.stopService(intent)
        if (_isServiceBound.value) {
            app.unbindService(serviceConnection)
            _isServiceBound.value = false
        }
        trackerService = null
        _uiState.update { it.copy(isTracking = false) }
    }

    /**
     * مراقبة بيانات الخدمة وتحديث الـ UI
     */
    private fun observeServiceData() {
        val service = trackerService ?: return

        viewModelScope.launch {
            service.locationManager.isTracking.collectLatest { tracking ->
                _uiState.update { it.copy(isTracking = tracking) }
            }
        }

        viewModelScope.launch {
            service.locationManager.lastLocation.collectLatest { location ->
                _uiState.update {
                    it.copy(
                        lastLocation = location,
                        bufferSize = service.locationManager.locationBuffer.size()
                    )
                }
            }
        }

        viewModelScope.launch {
            service.iridiumManager.connectionState.collectLatest { state ->
                _uiState.update { it.copy(connectionState = state) }
            }
        }

        viewModelScope.launch {
            service.iridiumManager.lastTransmissionResult.collectLatest { result ->
                _uiState.update { it.copy(lastTransmission = result) }
            }
        }

        viewModelScope.launch {
            service.scheduler.isRunning.collectLatest { running ->
                _uiState.update { it.copy(schedulerRunning = running) }
            }
        }

        viewModelScope.launch {
            service.scheduler.lastLog.collectLatest { log ->
                _uiState.update { it.copy(lastLog = log) }
            }
        }

        viewModelScope.launch {
            service.scheduler.stats.collectLatest { stats ->
                _uiState.update { it.copy(stats = stats) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (_isServiceBound.value) {
            try {
                getApplication<Application>().unbindService(serviceConnection)
            } catch (e: Exception) { /* ignore */ }
        }
    }
}
