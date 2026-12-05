plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mostafa.smartvision"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mostafa.smartvision"
        minSdk = 26
        targetSdk = 35
        // رقم الإصدار يزيد تلقائيًا مع كل بناء على GitHub، حتى يقبله أندرويد كتحديث
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1
        versionName = "0.1-alpha"
        // مكتبة التعرف بدون إنترنت كبيرة: نكتفي بالموبايلات 64-بت (arm64) عشان حجم التطبيق
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }
    // مفتاح توقيع ثابت: كل نسخة تُبنى بنفس التوقيع، فتتثبت فوق النسخة السابقة بدون مسح
    // كلمة سر المفتاح لا تُكتب هنا: تُقرأ من سر GitHub باسم SV_KEY_PASSWORD
    signingConfigs {
        create("fixed") {
            val pw = System.getenv("SV_KEY_PASSWORD")
            if (pw != null && pw.isNotEmpty()) {
                storeFile = file("smartvision-release.p12")
                storePassword = pw
                keyAlias = "smartvision"
                keyPassword = pw
                storeType = "pkcs12"
            }
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
        }
    }
    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    // مشغّل الراديو والقنوات: ExoPlayer (يدعم HLS وOGG) وخدمة التشغيل في الخلفية
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // تشغيل نموذج التعرف على العملات على الجهاز نفسه بدون إنترنت (ONNX Runtime)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // المحادثة الصوتية الحية: اتصال WebSocket مع Gemini Live
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // قارئ الباركود: نموذج ML Kit مدمج في التطبيق فيشتغل بدون إنترنت (مجاني، بدون مفتاح)
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // قراءة بطاقات البنك والعضوية: التعرف على النص اللاتيني على الجهاز نفسه (النموذج مدمج، بدون إنترنت)
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
