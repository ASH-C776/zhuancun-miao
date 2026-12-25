plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.ashchan.cloudsaver"
    compileSdk = 34

    /**
     * 鐗堟湰鍙风粺涓€鍙ｅ緞锛氫笁娈垫暟瀛楋紝versionCode = major*10000 + minor*100 + patch銆?
     * 瀹㈡埛绔洿鏂版娴嬭В鏋?Release tag 鐢ㄧ殑鏄?*鍚屼竴鍏紡**锛圲pdateRules.parseVersionCode锛夛紝
     * 涓よ竟蹇呴』涓€瀛椾笉宸紝鍚﹀垯浼氬嚭鐜般€屾彁绀洪檷绾с€嶆垨銆屾案杩滄彁绀烘湁鏂扮増銆嶃€?
     */
    val appVersionName = "0.18.3"
    val appVersionCode = appVersionName
        .split(".")
        .map { it.toInt() }
        .let { it.getOrElse(0) { 0 } * 10000 + it.getOrElse(1) { 0 } * 100 + it.getOrElse(2) { 0 } }

    defaultConfig {
        applicationId = "com.ashchan.cloudsaver"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            // 澶嶇敤 debug 绛惧悕锛歳elease 鍖呭彲鐩存帴瑕嗙洊瀹夎锛堟棤闇€鍗歌浇銆佹暟鎹笉涓級锛?
            // 涔熷厤鍘婚澶栧瘑閽ョ鐞嗐€備釜浜轰晶杞藉簲鐢ㄨ冻澶燂紱灏嗘潵涓婃灦搴旂敤鍟嗗簵鍐嶆崲姝ｅ紡瀵嗛挜銆?
            storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "AndroidDebugKey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // R8 浠ｇ爜瑁佸壀 + 璧勬簮鏀剁缉锛氫綋绉粠 ~11.6MB(debug) 澶у箙涓嬮檷
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // 璋冭瘯鍖呬笉娣锋穯锛屼究浜庢帓鏌ユ帴鍙ｉ棶棰?
            // 鐗堟湰鍚嶅姞 -debug 鍚庣紑锛氬叧浜庨〉涓€鐪煎尯鍒嗚皟璇曠増 / 姝ｅ紡鐗堬紙浠嶆槸鍚屼竴 App锛屼細浜掔浉瑕嗙洊锛?
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // 渚?BuildConfig.DEBUG 浣跨敤锛氳皟璇曞叆鍙?璋冭瘯鏃ュ織鍙湪 debug 鍖呯敓鏁?
        buildConfig = true
    }

    lint {
        // 绂荤嚎鐜鏃?lint-gradle 缂撳瓨锛屼笖涓汉搴旂敤鏃犻渶鍙戝竷鍓?lint 闃绘柇鏋勫缓
        checkReleaseBuilds = false
    }
}

dependencies {
    // AndroidX 鍩虹
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    // Jetpack Compose
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")

    // 鍔犲瘑瀛樺偍锛圱oken / Cookie 涓嶆槑鏂囪惤鐩橈級
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // 缃戠粶锛歊etrofit + OkHttp
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 宸茬Щ闄?logging-interceptor锛氬叏椤圭洰鏈娇鐢紝鍑瘉鏃ュ織鏀圭敱 GuangYaAdapter 鍐呮寜 BuildConfig.DEBUG 闂ㄦ帶

    // 鍚庡彴璋冨害锛歐orkManager锛堣嚜鍔ㄥ埛鏂扮敤锛?
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // 鍗忕▼
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Room锛氫换鍔?/ 蹇収 / 鎵ц璁板綍涓夊紶琛?
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // 璋冭瘯 UI 棰勮
    debugImplementation("androidx.compose.ui:ui-tooling")

    // 鍗曞厓娴嬭瘯锛堢函 JVM 閫昏緫锛氱洰褰曟爲銆佽嚜鐒跺簭銆佹敼鍚嶈鍒欙級
    testImplementation("junit:junit:4.13.2")
}

ksp {
    // 瀵煎嚭 Room schema锛岄厤鍚堝崟娴嬬洴浣忚縼绉婚摼涓嶆柇妗?
    arg("room.schemaLocation", "$projectDir/schemas")
}
