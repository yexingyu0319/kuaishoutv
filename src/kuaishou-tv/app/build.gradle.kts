plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kstv.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kstv.player"
        minSdk = 21
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        val catalogUrl = providers.gradleProperty("kstv.catalogUrl").orElse("").get()
        // 目录地址：https 任意域名；http 仅允许私网/回环（局域网自建推荐源）
        val privateHttp = Regex("""http://(127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)[^\s"\\]*""")
        require(
            catalogUrl.isEmpty() ||
                Regex("""https://[^\s"\\]+""").matches(catalogUrl) ||
                privateHttp.matches(catalogUrl)
        ) {
            "kstv.catalogUrl must be HTTPS, or HTTP on a private/loopback host"
        }
        buildConfigField("String", "CATALOG_URL", "\"$catalogUrl\"")
    }

    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = false
            // 用 debug 签名，保证 release 包能在电视盒子上直接 install（无需自签证书）
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            // 渠道：-Pkstv.channel=preview|feedqa 显式指定，兼容旧的 -Pkstv.preview=true。
            // 三种包名互不覆盖，所以推荐页验收 / 正式壳 / QA 可以同时装在盒子上。
            val legacyPreview = providers.gradleProperty("kstv.preview").orNull == "true"
            val channel = providers.gradleProperty("kstv.channel").orNull
                ?: if (legacyPreview) "preview" else "debug"
            applicationIdSuffix = when (channel) {
                "preview" -> ".preview"
                "feedqa" -> ".feedqa"
                else -> ".debug"
            }
            manifestPlaceholders["appLabel"] = when (channel) {
                "preview" -> "快手TV 预览"
                "feedqa" -> "快手TV QA"
                else -> "快手TV"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.3.1")
}
