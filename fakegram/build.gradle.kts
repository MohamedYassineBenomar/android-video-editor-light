// A stand-in for Instagram: only for the tests, never published.
plugins { id("com.android.application") }
android {
    namespace = "com.instagram.android"
    compileSdk = 36
    defaultConfig { applicationId = "com.instagram.android"; minSdk = 29; targetSdk = 36; versionCode = 1; versionName = "fake" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
