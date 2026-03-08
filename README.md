# 🌾 AgriRobotTracker — Android Application

تطبيق أندرويد متكامل لتتبع الروبوت الزراعي عبر GPS وإرسال البيانات عبر الأقمار الصناعية (Iridium 9602).

---

## 🏗️ هيكل المشروع

```
AgriRobotTracker/
├── app/src/main/
│   ├── java/com/agrirobot/tracker/
│   │   ├── data/
│   │   │   ├── LocationSample.kt       ← نماذج البيانات (data classes)
│   │   │   └── LocationBuffer.kt       ← البفر المؤقت Thread-Safe
│   │   ├── location/
│   │   │   └── LocationManager.kt      ← FusedLocationProviderClient
│   │   ├── serial/
│   │   │   └── IridiumManager.kt       ← USB/RS-232 + أوامر AT
│   │   ├── scheduler/
│   │   │   └── TransmissionScheduler.kt ← جدولة الإرسال كل 30 ثانية
│   │   ├── service/
│   │   │   └── TrackerService.kt       ← Foreground Service
│   │   └── ui/
│   │       ├── MainActivity.kt         ← الشاشة الرئيسية
│   │       └── MainViewModel.kt        ← ViewModel
│   ├── res/
│   │   ├── layout/activity_main.xml
│   │   ├── values/{strings,colors}.xml
│   │   └── xml/usb_device_filter.xml   ← فلتر أجهزة USB
│   └── AndroidManifest.xml
├── build.gradle
└── settings.gradle
```

---

## ⚙️ المكونات الرئيسية

### 1. LocationSample & LocationBuffer
```kotlin
// نموذج عينة الموقع
data class LocationSample(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val accuracy: Float,
    val timestamp: Long
)

// البفر يستخدم CopyOnWriteArrayList لأمان الخيوط
val buffer = LocationBuffer(maxSize = 100)
buffer.add(sample)
val batch = buffer.peekLast(5)  // آخر 5 عينات
```

### 2. LocationManager (GPS — تحديث كل 6 ثوانٍ)
```kotlin
val locationManager = LocationManager(context)
locationManager.startTracking()  // يبدأ FusedLocationProviderClient

// مراقبة التحديثات
lifecycleScope.launch {
    locationManager.lastLocation.collect { sample ->
        // sample.latitude, sample.longitude, sample.altitude
    }
}
```

### 3. IridiumManager (USB/RS-232 — بروتوكول SBD)
```kotlin
val iridiumManager = IridiumManager(context)
iridiumManager.initialize()  // يبحث عن الجهاز تلقائياً

val result = iridiumManager.transmitPacket(packet)
when (result) {
    is TransmissionResult.Success -> { /* تم الإرسال */ }
    is TransmissionResult.Failure -> { /* فشل — سيُعيد المحاولة */ }
}
```

**تسلسل أوامر AT للإرسال:**
```
AT              ← فحص الاتصال
AT+CSQ          ← فحص قوة الإشارة (0-5)
AT+SBDD0        ← مسح المخزن المؤقت
AT+SBDWT=<msg> ← كتابة الرسالة (max 340 bytes)
AT+SBDIX        ← بدء جلسة SBD (الإرسال الفعلي)
+SBDIX: 0,...  ← MO Status 0-2 = نجاح
```

### 4. TransmissionScheduler (30 ثانية)
```kotlin
val scheduler = TransmissionScheduler(locationBuffer, iridiumManager)
scheduler.start()  // يجمع 5 عينات ويرسلها كل 30 ثانية
```

**صيغة الحزمة المُرسلة:**
```
PKT:a1b2c3d4|5|LAT,LON,ALT,ACC,TIMESTAMP;LAT,LON,...
```
مثال:
```
PKT:3f7e21ab|5|33.123456,44.654321,120.5,3.2,20240315143022;...
```

### 5. TrackerService (Foreground Service)
- يعمل في الخلفية حتى عند إغلاق التطبيق
- `START_STICKY` — يُعيد النظام تشغيله تلقائياً عند الإيقاف
- يعرض إشعاراً مستمراً بالموقع الحالي

---

## 🔌 الاتصال بـ Iridium 9602

### التوصيل الفيزيائي
```
Iridium 9602 ── RS-232 ── محول USB-to-Serial ── Android USB OTG
                          (FTDI / CH340 / CP210x)
```

### محولات مدعومة
| VID    | الشركة     | الشريحة         |
|--------|-----------|-----------------|
| 0x0403 | FTDI      | FT232R, FT2232  |
| 0x1A86 | QinHeng   | CH340, CH341    |
| 0x10C4 | SiLabs    | CP2102, CP2104  |

### إعدادات المنفذ التسلسلي
```
Baud Rate : 19200
Data Bits : 8
Stop Bits : 1
Parity    : None
Flow Ctrl : Hardware (RTS/CTS)
```

---

## 📦 المكتبات المستخدمة

```gradle
// موقع GPS دقيق وكفء
implementation 'com.google.android.gms:play-services-location:21.1.0'

// USB Serial (FTDI, CH340, CP210x)
implementation 'com.github.mik3y:usb-serial-for-android:3.4.6'

// Kotlin Coroutines
implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3'
```

---

## 🔐 الصلاحيات المطلوبة

```xml
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
```

> **ملاحظة:** صلاحية `ACCESS_BACKGROUND_LOCATION` على Android 11+ تتطلب توجيه المستخدم إلى إعدادات الجهاز يدوياً.

---

## 🔄 آلية إعادة المحاولة عند الفشل

```
محاولة 1 ── فشل ── انتظار 5 ثوانٍ ──
محاولة 2 ── فشل ── انتظار 5 ثوانٍ ──
محاولة 3 ── فشل ── تسجيل الخطأ + الانتظار للدورة القادمة (30 ثانية)
```

---

## 🚀 كيفية الاستخدام

1. افتح المشروع في **Android Studio**
2. أضف JitPack في `settings.gradle` (موجود بالفعل)
3. شغّل `Sync Project with Gradle Files`
4. صِل محوّل USB-to-Serial بالجهاز عبر **USB OTG**
5. صِل محوّل RS-232 بوحدة **Iridium 9602**
6. اضغط **▶ START** في التطبيق
7. منح صلاحية الموقع عند الطلب
8. التطبيق سيكتشف الجهاز تلقائياً ويطلب صلاحية USB

---

## 💡 اعتبارات الأداء

| الجانب | الحل المُطبَّق |
|--------|---------------|
| استهلاك البطارية | `PRIORITY_HIGH_ACCURACY` مع interval 6s فقط عند التتبع |
| أمان الخيوط | `CopyOnWriteArrayList` + `Dispatchers.IO` |
| استمرارية الخدمة | `Foreground Service` + `START_STICKY` |
| معالجة الأخطاء | Retry 3x مع تأخير 5 ثوانٍ بين المحاولات |
| حجم الرسالة | تحقق تلقائي من حد 340 بايت لـ SBD |
