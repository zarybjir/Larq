plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val env: Map<String, String> = System.getenv()

android {
    namespace = "cz.hladina.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "cz.hladina.app"
        minSdk = 31
        targetSdk = 34
        versionCode = (env["GITHUB_RUN_NUMBER"] ?: "1").toInt()
        versionName = env["GITHUB_RUN_NUMBER"] ?: "1"
        buildConfigField("String", "REPO", "\"${env["GITHUB_REPOSITORY"] ?: ""}\"")
        // Aplikace se dřív jmenovala Hladina. Označení balíčku, jméno APK a klíč podpisu se nemění, jinak by se starší verze neaktualizovala.
        buildConfigField("String", "APK_NAME", "\"hladina.apk\"")
        resValue("string", "app_name", "Kondice")
        resValue("color", "brand", "#0b6b78")
    }
    buildFeatures { buildConfig = true }
    val keystore = env["KEYSTORE_FILE"]
    if (keystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = env["KEYSTORE_PASSWORD"]
                keyAlias = "hladina"
                keyPassword = env["KEYSTORE_PASSWORD"]
            }
        }
        buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("release") } }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

// Krokoměr telefonu přes služby Google Play, viz Counter.kt. Jiné knihovny aplikace nemá.
dependencies { implementation("com.google.android.gms:play-services-fitness:21.2.0") }
