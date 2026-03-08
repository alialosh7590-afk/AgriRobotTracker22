package com.agrirobot.tracker.serial

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.*
import android.util.Log
import com.agrirobot.tracker.data.ConnectionState
import com.agrirobot.tracker.data.TransmissionPacket
import com.agrirobot.tracker.data.TransmissionResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * مدير الاتصال التسلسلي بوحدة Iridium 9602
 * يدعم الاتصال عبر USB-to-Serial (CH340, FTDI, CP210x)
 *
 * ملاحظة: يتطلب مكتبة usb-serial-for-android في build.gradle
 * implementation 'com.github.mik3y:usb-serial-for-android:3.4.6'
 */
class IridiumManager(private val context: Context) {

    companion object {
        private const val TAG = "IridiumManager"
        private const val ACTION_USB_PERMISSION = "com.agrirobot.tracker.USB_PERMISSION"

        // إعدادات المنفذ التسلسلي لـ Iridium 9602
        private const val BAUD_RATE = 19200
        private const val DATA_BITS = 8
        private const val STOP_BITS = 1 // UsbSerialPort.STOPBITS_1
        private const val PARITY = 0   // UsbSerialPort.PARITY_NONE

        // إعدادات المهلة الزمنية
        private const val WRITE_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val AT_RESPONSE_TIMEOUT_MS = 15_000L

        // أوامر AT لـ Iridium 9602
        private const val CMD_AT = "AT\r"
        private const val CMD_CHECK_SIGNAL = "AT+CSQ\r"       // فحص قوة الإشارة
        private const val CMD_SBDWT = "AT+SBDWT="             // كتابة رسالة SBD نصية
        private const val CMD_SBDIX = "AT+SBDIX\r"            // بدء جلسة SBD
        private const val CMD_SBDRT = "AT+SBDRT\r"            // قراءة رسالة MT
        private const val CMD_SBDD = "AT+SBDD0\r"             // مسح المخزن المؤقت

        private const val MAX_SBD_MESSAGE_SIZE = 340           // أقصى حجم رسالة SBD بالبايت
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 5_000L
    }

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var usbDevice: UsbDevice? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var endpointIn: UsbEndpoint? = null
    private var endpointOut: UsbEndpoint? = null

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _lastTransmissionResult = MutableStateFlow<TransmissionResult?>(null)
    val lastTransmissionResult: StateFlow<TransmissionResult?> = _lastTransmissionResult.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // BroadcastReceiver لاستقبال نتيجة طلب صلاحية USB
    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == ACTION_USB_PERMISSION) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                if (granted && device != null) {
                    Log.i(TAG, "USB permission granted for: ${device.productName}")
                    scope.launch { initializeConnection(device) }
                } else {
                    Log.e(TAG, "USB permission denied")
                    _connectionState.value = ConnectionState.ERROR
                }
            }
        }
    }

    // BroadcastReceiver لاكتشاف الأجهزة المتصلة/المفصولة
    private val usbAttachReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    Log.i(TAG, "USB device attached")
                    scanAndConnect()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    Log.w(TAG, "USB device detached")
                    handleDisconnect()
                }
            }
        }
    }

    /**
     * تسجيل الـ Receivers وبدء البحث عن الأجهزة
     */
    fun initialize() {
        val permissionFilter = IntentFilter(ACTION_USB_PERMISSION)
        context.registerReceiver(usbPermissionReceiver, permissionFilter)

        val attachFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        context.registerReceiver(usbAttachReceiver, attachFilter)

        scanAndConnect()
    }

    /**
     * البحث عن أجهزة USB وطلب الصلاحية
     */
    fun scanAndConnect() {
        val deviceList = usbManager.deviceList
        if (deviceList.isEmpty()) {
            Log.w(TAG, "No USB devices found")
            return
        }

        // البحث عن محول USB-to-Serial (FTDI, CH340, CP210x)
        val targetDevice = deviceList.values.firstOrNull { device ->
            isSerialDevice(device)
        }

        targetDevice?.let { device ->
            Log.i(TAG, "Found serial device: ${device.productName} (VID:${device.vendorId})")
            if (usbManager.hasPermission(device)) {
                scope.launch { initializeConnection(device) }
            } else {
                requestPermission(device)
            }
        } ?: Log.w(TAG, "No compatible serial device found")
    }

    /**
     * التحقق من أن الجهاز هو محول USB-to-Serial
     */
    private fun isSerialDevice(device: UsbDevice): Boolean {
        // VID/PID لأشهر محولات USB-to-Serial
        val knownVendors = mapOf(
            0x0403 to "FTDI",
            0x1A86 to "CH340/CH341",
            0x10C4 to "CP210x",
            0x2341 to "Arduino",
            0x1EAF to "Maple"
        )
        return knownVendors.containsKey(device.vendorId) ||
               device.deviceClass == UsbConstants.USB_CLASS_CDC_DATA ||
               device.deviceClass == UsbConstants.USB_CLASS_COMM
    }

    /**
     * طلب صلاحية الوصول للجهاز
     */
    private fun requestPermission(device: UsbDevice) {
        val permissionIntent = android.app.PendingIntent.getBroadcast(
            context, 0,
            Intent(ACTION_USB_PERMISSION),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        usbManager.requestPermission(device, permissionIntent)
        Log.d(TAG, "Permission requested for: ${device.productName}")
    }

    /**
     * تهيئة الاتصال الفعلي مع الجهاز
     */
    private suspend fun initializeConnection(device: UsbDevice) {
        _connectionState.value = ConnectionState.CONNECTING

        try {
            usbInterface = device.getInterface(0)
            usbConnection = usbManager.openDevice(device)

            if (usbConnection == null) {
                throw Exception("Failed to open USB device")
            }

            if (!usbConnection!!.claimInterface(usbInterface, true)) {
                throw Exception("Failed to claim interface")
            }

            // تحديد نقاط النهاية IN و OUT
            for (i in 0 until usbInterface!!.endpointCount) {
                val endpoint = usbInterface!!.getEndpoint(i)
                when {
                    endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    endpoint.direction == UsbConstants.USB_DIR_IN -> endpointIn = endpoint
                    endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    endpoint.direction == UsbConstants.USB_DIR_OUT -> endpointOut = endpoint
                }
            }

            if (endpointIn == null || endpointOut == null) {
                throw Exception("Bulk endpoints not found")
            }

            usbDevice = device
            configureBaudRate()

            // التحقق من استجابة وحدة Iridium
            if (verifyIridiumResponse()) {
                _connectionState.value = ConnectionState.CONNECTED
                Log.i(TAG, "Iridium 9602 connected and verified")
            } else {
                throw Exception("Iridium 9602 not responding to AT commands")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Connection initialization failed: ${e.message}")
            _connectionState.value = ConnectionState.ERROR
            handleDisconnect()
        }
    }

    /**
     * إعداد معدل الباود للاتصال التسلسلي
     * يستخدم أوامر التحكم USB CDC
     */
    private fun configureBaudRate() {
        // إعداد Line Coding لـ CDC ACM
        val lineCoding = ByteArray(7).apply {
            // Baud rate 19200 = 0x00004B00
            this[0] = (BAUD_RATE and 0xFF).toByte()
            this[1] = ((BAUD_RATE shr 8) and 0xFF).toByte()
            this[2] = ((BAUD_RATE shr 16) and 0xFF).toByte()
            this[3] = ((BAUD_RATE shr 24) and 0xFF).toByte()
            this[4] = STOP_BITS.toByte()  // Stop bits
            this[5] = PARITY.toByte()     // Parity
            this[6] = DATA_BITS.toByte()  // Data bits
        }

        usbConnection?.controlTransfer(
            UsbConstants.USB_TYPE_CLASS or UsbConstants.USB_DIR_OUT,
            0x20, // SET_LINE_CODING
            0, 0,
            lineCoding, lineCoding.size,
            WRITE_TIMEOUT_MS
        )

        // تفعيل DTR و RTS
        usbConnection?.controlTransfer(
            UsbConstants.USB_TYPE_CLASS or UsbConstants.USB_DIR_OUT,
            0x22, // SET_CONTROL_LINE_STATE
            0x03, 0, null, 0, WRITE_TIMEOUT_MS
        )

        Log.d(TAG, "Baud rate configured: $BAUD_RATE")
    }

    /**
     * التحقق من استجابة وحدة Iridium باستخدام أمر AT
     */
    private suspend fun verifyIridiumResponse(): Boolean {
        return withTimeoutOrNull(AT_RESPONSE_TIMEOUT_MS) {
            val response = sendAtCommand(CMD_AT)
            response.contains("OK", ignoreCase = true)
        } ?: false
    }

    /**
     * إرسال أمر AT وقراءة الاستجابة
     */
    private suspend fun sendAtCommand(command: String): String {
        return withContext(Dispatchers.IO) {
            writeRaw(command.toByteArray())
            delay(500) // انتظار استجابة الوحدة
            readResponse()
        }
    }

    /**
     * كتابة بيانات خام إلى منفذ USB
     */
    private fun writeRaw(data: ByteArray): Int {
        val connection = usbConnection ?: return -1
        val endpoint = endpointOut ?: return -1
        return connection.bulkTransfer(endpoint, data, data.size, WRITE_TIMEOUT_MS)
    }

    /**
     * قراءة الاستجابة من منفذ USB
     */
    private fun readResponse(): String {
        val connection = usbConnection ?: return ""
        val endpoint = endpointIn ?: return ""
        val buffer = ByteArray(512)
        val bytesRead = connection.bulkTransfer(endpoint, buffer, buffer.size, READ_TIMEOUT_MS)
        return if (bytesRead > 0) {
            String(buffer, 0, bytesRead).trim()
        } else ""
    }

    /**
     * إرسال حزمة بيانات عبر Iridium SBD
     * يستخدم بروتوكول Short Burst Data
     */
    suspend fun transmitPacket(packet: TransmissionPacket): TransmissionResult {
        if (_connectionState.value != ConnectionState.CONNECTED) {
            return TransmissionResult.Failure("Not connected to Iridium 9602")
        }

        val message = packet.toTransmissionString()

        if (message.toByteArray().size > MAX_SBD_MESSAGE_SIZE) {
            Log.w(TAG, "Message too large: ${message.length} chars, truncating")
        }

        _lastTransmissionResult.value = TransmissionResult.InProgress

        var lastError = ""
        repeat(MAX_RETRY_ATTEMPTS) { attempt ->
            Log.d(TAG, "Transmission attempt ${attempt + 1}/$MAX_RETRY_ATTEMPTS")

            try {
                val result = performSbdTransmission(message)
                if (result is TransmissionResult.Success) {
                    _lastTransmissionResult.value = result
                    return result
                }
                lastError = (result as TransmissionResult.Failure).reason
                Log.w(TAG, "Attempt ${attempt + 1} failed: $lastError")

                if (attempt < MAX_RETRY_ATTEMPTS - 1) {
                    delay(RETRY_DELAY_MS)
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Unknown error"
                Log.e(TAG, "Exception during transmission: $lastError")
            }
        }

        val finalResult = TransmissionResult.Failure(lastError, MAX_RETRY_ATTEMPTS)
        _lastTransmissionResult.value = finalResult
        return finalResult
    }

    /**
     * تنفيذ إرسال SBD فعلياً
     */
    private suspend fun performSbdTransmission(message: String): TransmissionResult {
        // 1. فحص قوة الإشارة أولاً
        val signalResponse = sendAtCommand(CMD_CHECK_SIGNAL)
        val signalStrength = parseSignalStrength(signalResponse)
        if (signalStrength < 1) {
            return TransmissionResult.Failure("No satellite signal (CSQ=$signalStrength)")
        }
        Log.d(TAG, "Signal strength: $signalStrength/5")

        // 2. مسح المخزن المؤقت القديم
        sendAtCommand(CMD_SBDD)

        // 3. كتابة الرسالة في مخزن MO Buffer
        val writeCmd = "$CMD_SBDWT$message\r"
        val writeResponse = sendAtCommand(writeCmd)
        if (!writeResponse.contains("OK", ignoreCase = true)) {
            return TransmissionResult.Failure("Failed to write message: $writeResponse")
        }

        // 4. بدء جلسة SBD (الإرسال الفعلي)
        val sessionResponse = sendAtCommand(CMD_SBDIX)
        return parseSbdixResponse(sessionResponse)
    }

    /**
     * تحليل استجابة AT+CSQ لاستخراج قوة الإشارة
     */
    private fun parseSignalStrength(response: String): Int {
        return try {
            val match = Regex("""\+CSQ:(\d)""").find(response)
            match?.groupValues?.get(1)?.toInt() ?: 0
        } catch (e: Exception) { 0 }
    }

    /**
     * تحليل استجابة AT+SBDIX
     * الصيغة: +SBDIX:<MO status>,<MOMSN>,<MT status>,<MTMSN>,<MT length>,<MT queued>
     */
    private fun parseSbdixResponse(response: String): TransmissionResult {
        return try {
            val match = Regex("""\+SBDIX:\s*(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""")
                .find(response)

            if (match != null) {
                val moStatus = match.groupValues[1].toInt()
                // MO Status: 0,1,2 = Success; 3+ = Failure
                if (moStatus in 0..2) {
                    Log.i(TAG, "SBD transmission successful (MO Status: $moStatus)")
                    TransmissionResult.Success(messageCount = 1)
                } else {
                    TransmissionResult.Failure("SBD failed with MO status: $moStatus")
                }
            } else {
                TransmissionResult.Failure("Invalid SBDIX response: $response")
            }
        } catch (e: Exception) {
            TransmissionResult.Failure("Error parsing SBDIX: ${e.message}")
        }
    }

    /**
     * معالجة حالة قطع الاتصال
     */
    private fun handleDisconnect() {
        try {
            usbConnection?.releaseInterface(usbInterface)
            usbConnection?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error during disconnect: ${e.message}")
        } finally {
            usbDevice = null
            usbConnection = null
            usbInterface = null
            endpointIn = null
            endpointOut = null
            _connectionState.value = ConnectionState.DISCONNECTED
            Log.i(TAG, "Disconnected from Iridium 9602")
        }
    }

    /**
     * تنظيف الموارد عند إغلاق التطبيق
     */
    fun release() {
        scope.cancel()
        try {
            context.unregisterReceiver(usbPermissionReceiver)
            context.unregisterReceiver(usbAttachReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering receivers: ${e.message}")
        }
        handleDisconnect()
    }

    fun isConnected(): Boolean = _connectionState.value == ConnectionState.CONNECTED
}
