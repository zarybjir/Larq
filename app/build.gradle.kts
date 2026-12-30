plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val env: Map<String, String> = System.getenv()
// Samsung Health Data SDK se nesmí šířit, v repozitáři proto není. Bez souboru vznikne běžná verze bez čtení ze Samsung Health.
val samsung = file("libs/samsung-health-data-api-1.1.0.aar").takeIf { it.exists() && env["BEZ_SAMSUNG"] == null }
// Zkušební verze se nainstaluje vedle běžné a její data nemění.
val trial = env["ZKUSEBNI"] != null

android {
    namespace = "cz.hladina.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "cz.hladina.app"
        minSdk = 31
        targetSdk = 34
        // VERZE nastavuje osobní sestavení, aby mělo vyšší číslo než veřejná verze.
        val number = env["VERZE"] ?: env["GITHUB_RUN_NUMBER"] ?: "1"
        versionCode = number.toInt()
        versionName = number
        if (trial) applicationIdSuffix = ".zkouska"
        buildConfigField("String", "REPO", "\"${env["GITHUB_REPOSITORY"] ?: ""}\"")
        // Aplikace se dřív jmenovala Hladina. Označení balíčku, jméno APK a klíč podpisu se nemění, jinak by se starší verze neaktualizovala.
        buildConfigField("String", "APK_NAME", "\"hladina.apk\"")
        resValue("string", "app_name", if (trial) "Kondice zkouška" else "Kondice")
        buildConfigField("boolean", "SAMSUNG", "${samsung != null}")
        resValue("color", "brand", "#0b6b78")
    }
    buildFeatures { buildConfig = true }
    sourceSets { getByName("main") { java.srcDir(if (samsung != null) "src/samsung/java" else "src/bezsamsung/java") } }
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

// Krokoměr telefonu přes služby Google Play, viz Counter.kt. Jiné knihovny veřejná verze nemá.
dependencies {
    implementation("com.google.android.gms:play-services-fitness:21.2.0")
    if (samsung != null) {
        implementation(files(samsung))
        // Soubor .aar závislosti neuvádí, tyto SDK potřebuje za běhu.
        implementation("com.google.code.gson:gson:2.13.2")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
        implementation("org.jetbrains.kotlin:kotlin-parcelize-runtime:2.0.21")
    }
}
