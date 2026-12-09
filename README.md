# J-Driver PRO — Clean Modular Architecture (Jetpack Compose + Kotlin + C++)

مشروع **J-Driver PRO** مقسّم بالكامل إلى وحدات صغيرة ومستقلة حسب الوظيفة لسهولة التحليل وتعديل أو إصلاح أي مشكلة مباشرة على GitHub خلال ثوانٍ، مع واجهة **Jetpack Compose (Material 3)** ودعم أعلى معدل تحديث للشاشة (**90Hz / 120Hz / 144Hz**).

## خريطة الملفات (أين تعدّل كل ميزة؟)

### 1. واجهة تطبيق J-Driver (`app/src/main/java/dev/saned/assistant/ui/`)
| الملف | المسؤولية |
|---|---|
| `compose/JDriverComposeChrome.kt` | الشريط العلوي وشريط التنقل السفلي بواجهة Jetpack Compose Material 3. |
| `MainActivity.kt` | نواة التطبيق، دورة الحياة، تثبيت أعلى معدل إطارات، حفظ الإعدادات، واستقبال تحديثات Saned. |
| `MainActivityOrdersTab.kt` | تبويب الطلبات، بطاقات الطلبات النشطة والفائتة، الترتيب والحذف. |
| `MainActivityMapRoute.kt` | تبويب الخريطة، محاكاة المسار، اختيار النقطتين والسرعة، وإعداد Google Maps WebView. |
| `MainActivitySettingsTab.kt` | تبويب الإعدادات، الفلاتر، الاتصال (Ping)، وتغيير Android ID. |
| `MainActivityLogsTab.kt` | تبويب السجلات التشخيصية (Logs) الخفيفة. |
| `MainActivityLicense.kt` | التراخيص، شريط العدّ التنازلي، شاشة القفل، والتحقق عن بُعد وروابط التواصل. |

### 2. محرك الاعتراض داخل Saned (`app/src/main/java/dev/saned/assistant/`)
| الملف | المسؤولية |
|---|---|
| `OrderInterceptor.kt` | النواة الرئيسية، ربط الـ Hooks، التقاط الطلبات والقبول الصامت عبر API/HTTP. |
| `OrderFloatingOverlay.kt` | الأيقونة العائمة، القائمة السريعة، الفلاتر السريعة، وزر `Floating Hold-Accept`. |
| `OrderAutoDeliverAndHold.kt` | نظام التسليم التلقائي (Auto-Deliver)، السحب، وكبسولة تعليق القبول (`Hold-Accept`). |
| `OrderTokenAndPrefsSync.kt` | مزامنة الإعدادات، استخراج وفحص التوكن (JWT)، وقراءة تفضيلات Saned المشفرة. |
| `OrderMapPins.kt` | إضافة دبوس موقع العميل على خريطة Saned. |
| `OrderLicenseGuard.kt` | التحقق من الترخيص والميزات داخل عملية Saned. |
| `LocationEngine.kt` | تزييف GPS ومزامنة المسار والسرعة المخصصة بدقة. |
| `SecurityBridge.kt` + `app/src/main/cpp/jdriver_sec.cpp` | التشفير الأصلي (`libjdriver_sec.so`) وتوقيع `ECDSA P-256`. |
| `DiagnosticLogger.kt` | سجل تشخيصي خفيف (180 سطراً بدون ضغط على المعالج). |

### 3. توليد المفاتيح والبناء
- `keygen/src/main/java/dev/jing/jdriver/keygen/KeyGenActivity.kt` — تطبيق KeyGen Admin (**Master PIN**: `202699`).
- `.github/workflows/build.yml` — بناء سريع جداً ومخزّن مؤقتاً (`Gradle Build Cache + Parallel`).
