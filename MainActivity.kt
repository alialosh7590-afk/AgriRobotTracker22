package com.agrirobot.tracker.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.agrirobot.tracker.R
import com.agrirobot.tracker.data.ConnectionState
import com.agrirobot.tracker.data.TransmissionResult
import com.agrirobot.tracker.databinding.ActivityMainBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * الشاشة الرئيسية للتطبيق
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    // طلب صلاحيات الموقع
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false

        if (fineGranted || coarseGranted) {
            viewModel.startTracking()
        } else {
            Toast.makeText(this,
                "Location permission required for robot tracking",
                Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClickListeners()
        observeViewModel()
    }

    private fun setupClickListeners() {
        binding.btnStartTracking.setOnClickListener {
            checkAndRequestPermissions()
        }

        binding.btnStopTracking.setOnClickListener {
            viewModel.stopTracking()
        }

        binding.btnConnectIridium.setOnClickListener {
            // سيتم الاتصال تلقائياً عند إيجاد جهاز USB
            Toast.makeText(this, "Scanning for Iridium 9602...", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * التحقق من الصلاحيات وطلبها إذا لزم
     */
    private fun checkAndRequestPermissions() {
        val permissionsToRequest = mutableListOf<String>()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        if (permissionsToRequest.isEmpty()) {
            viewModel.startTracking()
        } else {
            locationPermissionLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }

    /**
     * مراقبة حالة الـ ViewModel وتحديث الـ UI
     */
    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.uiState.collectLatest { state ->
                updateLocationUI(state)
                updateConnectionUI(state)
                updateStatsUI(state)
                updateButtonStates(state)
            }
        }
    }

    private fun updateLocationUI(state: MainViewModel.UiState) {
        binding.apply {
            tvTrackingStatus.text = if (state.isTracking) "● TRACKING" else "○ STOPPED"
            tvTrackingStatus.setTextColor(
                ContextCompat.getColor(this@MainActivity,
                    if (state.isTracking) R.color.green else R.color.red)
            )

            state.lastLocation?.let { loc ->
                tvLatitude.text = "%.6f°".format(loc.latitude)
                tvLongitude.text = "%.6f°".format(loc.longitude)
                tvAltitude.text = "%.1f m".format(loc.altitude)
                tvAccuracy.text = "± %.1f m".format(loc.accuracy)
            }

            tvBufferSize.text = "${state.bufferSize} samples"
            tvLastLog.text = state.lastLog
        }
    }

    private fun updateConnectionUI(state: MainViewModel.UiState) {
        binding.apply {
            val (text, color) = when (state.connectionState) {
                ConnectionState.CONNECTED -> "● CONNECTED" to R.color.green
                ConnectionState.CONNECTING -> "◌ CONNECTING" to R.color.orange
                ConnectionState.ERROR -> "✗ ERROR" to R.color.red
                ConnectionState.DISCONNECTED -> "○ DISCONNECTED" to R.color.gray
            }
            tvIridiumStatus.text = text
            tvIridiumStatus.setTextColor(ContextCompat.getColor(this@MainActivity, color))

            state.lastTransmission?.let { result ->
                tvLastTransmission.text = when (result) {
                    is TransmissionResult.Success -> "✓ Sent at ${
                        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                            .format(java.util.Date(result.timestamp))}"
                    is TransmissionResult.Failure -> "✗ ${result.reason}"
                    TransmissionResult.InProgress -> "⟳ Transmitting..."
                }
            }
        }
    }

    private fun updateStatsUI(state: MainViewModel.UiState) {
        binding.apply {
            tvSuccessRate.text = "${"%.0f".format(state.stats.successRate)}%"
            tvTotalAttempts.text = "${state.stats.totalAttempts}"
            tvSchedulerStatus.text = if (state.schedulerRunning) "● ACTIVE" else "○ IDLE"
        }
    }

    private fun updateButtonStates(state: MainViewModel.UiState) {
        binding.apply {
            btnStartTracking.isEnabled = !state.isTracking
            btnStopTracking.isEnabled = state.isTracking
        }
    }
}
