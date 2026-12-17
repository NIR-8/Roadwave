plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val releaseDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))
val firebaseApiKey = providers.gradleProperty("FIREBASE_API_KEY").orElse("").get()
android {
    buildFeatures { buildConfig = true }
    namespace = "com.signalfinder.app"
    signingConfigs { getByName("debug") { storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android" } }
    compileSdk = 36
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("String", "RELEASE_DATE", "\"$releaseDate\"") applicationId = "com.signalfinder.app"; minSdk = 26; targetSdk = 36; versionCode = 1000 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0); versionName = "2.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0") }
    buildTypes { getByName("debug") { buildConfigField("String", "FIREBASE_API_KEY", "\"$firebaseApiKey\"") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("androidx.core:core-ktx:1.13.1"); implementation("androidx.webkit:webkit:1.12.1") }
