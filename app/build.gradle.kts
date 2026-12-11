plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

// Подписът на release (APK-то за телефона). build-project.sh ги подава: ключът е извън git, а
// паролата е в macOS Keychain, както в itdrivesme. Чете се през providers, за да ги вижда
// configuration cache като вход.
val releaseKeystore = providers.environmentVariable("SUPACODE_REMOTE_KEYSTORE")
val releaseKeystorePassword = providers.environmentVariable("SUPACODE_REMOTE_KEYSTORE_PASSWORD")
val releaseSigningPresent = releaseKeystore.isPresent && releaseKeystorePassword.isPresent

// Стойностите идват от build-project.sh. Не се смятат тук: configuration cache
// иначе би показал час от предишен билд.
val buildTimeUtc = providers.gradleProperty("supacodeRemoteBuildTimeUtc").orElse("unknown")
val gitShortSha = providers.gradleProperty("supacodeRemoteGitShortSha").orElse("unknown")

android {
  namespace = "com.idachev.supacoderemote"
  // Template-ът иска 37, но platform 37 не е инсталирана; 36 е като в другите приложения.
  compileSdk = 36
  defaultConfig {
    applicationId = "com.idachev.supacoderemote"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
    buildConfigField("String", "BUILD_TIME_UTC", "\"${buildTimeUtc.get()}\"")
    buildConfigField("String", "GIT_SHORT_SHA", "\"${gitShortSha.get()}\"")
  }

  signingConfigs {
    if (releaseSigningPresent) {
      create("release") {
        storeFile = file(releaseKeystore.get().replaceFirst(Regex("^~"), System.getProperty("user.home")))
        storePassword = releaseKeystorePassword.get()
        keyAlias = "supacode-remote"
        keyPassword = releaseKeystorePassword.get()
      }
    }
  }

  buildTypes {
    release {
      // R8 не е пускан: JS мостът на WebView-то и serialization биха искали правила, а
      // приложението не отива в магазин.
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Никога с debug ключа: друг подпис не се инсталира върху приложението и би искал
      // uninstall, който трие ключа за връзка. Без ключ задачите долу спират.
      if (releaseSigningPresent) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  testOptions {
    unitTests.all {
      // Класовете не делят състояние. Над 4 JVM-а стартът им изяжда спечеленото.
      it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    }
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

tasks.configureEach {
  // Всяка задача, която прави release APK или bundle.
  if (name in setOf("assembleRelease", "packageRelease", "validateSigningRelease", "bundleRelease", "signReleaseBundle", "packageReleaseBundle")) {
    val present = releaseSigningPresent
    doFirst {
      if (!present) {
        throw GradleException(
          "Няма ключ за release: липсват SUPACODE_REMOTE_KEYSTORE и SUPACODE_REMOTE_KEYSTORE_PASSWORD. " +
            "Строй с ./build-project.sh (чете Keychain: supacode-remote / supacode-remote-android-keystore).",
        )
      }
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // Връзката живее, докато приложението е на преден план. ProcessLifecycleOwner не
  // реагира на завъртане на екрана, за разлика от onStop на Activity.
  implementation(libs.androidx.lifecycle.process)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  // Истински WebSocket сървър за теста на RelayClient (401, hello, ping).
  testImplementation(libs.okhttp.mockwebserver)
  // Самоподписан сертификат за LAN сървъра в теста (TLS 1.3 със заковани отпечатък).
  testImplementation(libs.okhttp.tls)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Протоколът към relay-а е JSON по WebSocket.
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)
}

// Navigation 3 носи serialization-core 1.7.3, а JSON-ът е 1.8.1. Смесени версии дават
// AbstractMethodError още при първото четене, затова целият проект минава на 1.8.1.
configurations.configureEach {
  resolutionStrategy.force(
    "org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1",
    "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.8.1",
    "org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1",
    "org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.8.1",
  )
}
