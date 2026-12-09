plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ar.tv.canales"
    compileSdk = 35

    defaultConfig {
        applicationId = "ar.tv.canalesar"
        // Version de celular: otro identificador (Android la trata como una app nueva) y su propio APK para actualizarse.
        System.getenv("SUFIJO_ID")?.takeIf { it.isNotBlank() }?.let { applicationIdSuffix = it }
        minSdk = 21
        targetSdk = 35
        // Cada compilacion de GitHub sube el numero: la app compara con version.json para actualizarse.
        val numero = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = numero
        versionName = "1.$numero"
        // Datos que vienen de los secrets / variables de GitHub (no quedan escritos en el codigo).
        fun campo(nombre: String, valor: String?) = buildConfigField("String", nombre, "\"${valor ?: ""}\"")
        campo("SERVIDOR_TELES", System.getenv("SERVIDOR_TELES"))
        campo("RAIZ_TELES", System.getenv("RAIZ_TELES"))
        campo("APK", System.getenv("NOMBRE_APK") ?: "CanalesAR.apk")
        campo("REPO", System.getenv("GITHUB_REPOSITORY") ?: "frand-bit/prueba")
    }

    buildFeatures { buildConfig = true }

    // Firma fija para que cada version se instale encima de la anterior.
    // firma.p12 esta cifrado (AES-256); la contraseña esta solo en el secret FIRMA_CLAVE.
    val claveFirma = System.getenv("FIRMA_CLAVE")
    signingConfigs {
        create("canales") {
            storeFile = file(System.getenv("FIRMA_ARCHIVO") ?: "firma.p12")  // el celular usa firma_celular.p12 (RSA 2048)
            storeType = "PKCS12"
            storePassword = claveFirma
            keyAlias = "canales"
            keyPassword = claveFirma
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (claveFirma.isNullOrEmpty() || System.getenv("FIRMA_PRUEBA") == "1") "debug" else "canales")
        }
    }

    // La lista verificada (playlist/canales.m3u) se empaqueta como respaldo offline.
    sourceSets["main"].assets.srcDir(rootProject.file("playlist"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core:1.13.1")
}
