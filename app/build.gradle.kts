import com.android.build.api.variant.DeviceTestBuilder

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// CI stamps the commit it built from into BuildConfig.BUILD_SHA (see the build job
// in .github/workflows/android.yml). The version name deliberately stays the plain
// release version even for a `dev` build: the APK built for a commit is the APK
// that gets published when that commit is tagged, so its versionName has to match
// the tag. About/Diagnostics show the stamped sha, which is what tells a dev build
// and a released build apart on a phone.
val buildSha =
    providers
        .gradleProperty("buildSha")
        .getOrElse("")
        .takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) }
        .orEmpty()

android {
    // The application id is what the Xposed module repository keys everything on:
    // repo name, module identity and the update chain all follow it, so it cannot
    // change after the first published release.
    namespace = "io.github.tophtab.lspstore"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }

    defaultConfig {
        applicationId = "io.github.tophtab.lspstore"
        // Android 10 (API 29) is the floor: downloads are exported to the
        // public Downloads collection through MediaStore, which needs API 29
        // and needs no storage permission from there on.
        minSdk = 29
        targetSdk = 36
        // versionCode = major * 10000 + minor * 100 + patch, so 1.0.0 is 10000,
        // 1.1.0 is 10100 and 12.0.0 is 120000. Android compares the integer, so a
        // wider major just means more digits; there is nothing to zero-pad.
        // minor and patch must stay below 100 for this to remain monotonic.
        versionCode = 11702
        versionName = "1.17.2"
        buildConfigField("String", "BUILD_SHA", "\"$buildSha\"")
    }

    androidResources {
        // Keep resource tables aligned with res/xml/locales_config.xml so
        // unused AndroidX/Material translations do not bloat resources.arsc.
        localeFilters +=
            listOf(
                "en",
                "ar",
                "bn",
                "es",
                "fr",
                "hi",
                "it",
                "ja",
                "ko",
                "pl",
                "ru",
                "tr",
                "zh-rCN",
                "zh-rTW",
            )
    }

    signingConfigs {
        // Release APKs are self-signed: the module repository serves them as-is,
        // there is no store that re-signs on our behalf. The keystore is supplied
        // by CI through the environment, never committed.
        create("release") {
            val keystoreFile = System.getenv("KEYSTORE_FILE")
            if (!keystoreFile.isNullOrEmpty()) {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // A locally built debug APK is sideloaded over the released app, so
            // it has to carry the release signature or the install is rejected
            // as incompatible. Without the keystore in the environment it stays
            // on the default debug key, which is enough for CI pull requests.
            signingConfig =
                if (System.getenv("KEYSTORE_FILE").isNullOrEmpty()) {
                    signingConfigs.getByName("debug")
                } else {
                    signingConfigs.getByName("release")
                }
        }
        release {
            // Without KEYSTORE_FILE the APK stays unsigned, so a local
            // `assembleRelease` works without the release key; publishing jobs
            // verify the signature separately.
            signingConfig =
                if (System.getenv("KEYSTORE_FILE").isNullOrEmpty()) {
                    null
                } else {
                    signingConfigs.getByName("release")
                }
            isMinifyEnabled = true
            // Off by measurement (CI A/B on 1.1.0): resource shrinking saved 361 KB
            // (10.3%) of the APK but cost ~50s of every release build - it is an R8
            // input, so switching it off speeds R8 itself up (~76s -> ~20s for the
            // minify step). R8's code shrinking stays on; only unused resources are
            // kept now.
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    packaging {
        resources.excludes +=
            setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/androidx/**",
                "DebugProbesKt.bin",
            )
        // LSPosed reads the module declaration from the APK itself; keep the
        // resource merger from dropping META-INF/xposed/*.
        resources.merges += "META-INF/xposed/*"
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
        // A missing or stale translation fails the build instead of silently
        // shipping English text in a localized UI. Promoted to `fatal` as well so
        // that `lintVitalRelease` - which CI runs as part of `assembleRelease`,
        // and which only reports fatal checks - enforces the same rule. Without
        // the promotion CI would have to run the full ~150s lint on every push to
        // catch a missing translation; with it the release build itself is the
        // gate, in ~40s.
        error += setOf("MissingTranslation", "ExtraTranslation")
        fatal += setOf("MissingTranslation", "ExtraTranslation")
    }
}

androidComponents {
    beforeVariants { variantBuilder ->
        // No instrumented tests exist under app/src/androidTest/; disabling the
        // unused androidTest component avoids generating and analyzing an empty
        // DebugAndroidTest lint model on every PR checks run. Re-enable this
        // block when adding the first androidTest source.
        variantBuilder.deviceTests[DeviceTestBuilder.ANDROID_TEST_TYPE]?.enable = false
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

dependencies {
    // Compile-time only: the framework provides this API at runtime, so no code
    // from it is packaged into the APK.
    compileOnly(libs.libxposed.api)
    // Ships the `io.github.libxposed.service.XposedProvider` provider through the
    // manifest merge. That provider is how Xposed tooling - this store's own
    // "installed modules" scan included - recognises a modern module, so without
    // it the store cannot see (and therefore cannot update) itself.
    implementation(libs.libxposed.service)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    // currentWindowAdaptiveInfo() for the explicit navigation suite type.
    implementation(libs.androidx.material3.adaptive)
    // Picks navigation bar, rail or drawer from the current window size class.
    implementation(libs.androidx.material3.adaptive.navigation.suite)
    implementation(libs.androidx.material.icons.core)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)
    implementation(libs.coil.svg)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
