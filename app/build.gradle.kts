import java.util.Properties

plugins {
    id("com.android.application")
}

// 签名信息从 keystore.properties 或环境变量读取，绝不写死在仓库里。
// keystore.properties 已被 .gitignore 忽略；CI 可用环境变量：
//   KEYSTORE_PATH / KEYSTORE_STORE_PASSWORD / KEYSTORE_KEY_ALIAS / KEYSTORE_KEY_PASSWORD
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signProp(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(name)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.autoclick.app"
    compileSdk { version = release(36) }

    defaultConfig {
        applicationId = "com.autoclick.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.4.0"
    }

    signingConfigs {
        create("release") {
            val path = signProp("KEYSTORE_PATH")
            val storePwd = signProp("KEYSTORE_STORE_PASSWORD")
            if (path != null && storePwd != null) {
                storeFile = rootProject.file(path)
                storePassword = storePwd
                keyAlias = signProp("KEYSTORE_KEY_ALIAS")
                keyPassword = signProp("KEYSTORE_KEY_PASSWORD")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 未配置签名时保持未签名（不会因缺少 keystore 而构建失败）
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core:1.13.1")
    // Shizuku：通过 ADB 级权限执行 shell 命令（无线调试 / Root 均可启动）
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
