import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Issue #41: versionCode is derived from versionName as
// major*10000 + minor*100 + patch (1.0.0 -> 10000), never hand-edited.
// Minor/patch >= 100 would overflow the scheme, so the build fails.
fun deriveVersionCode(versionName: String): Int {
    val parts = versionName.split(".")
    val numbers = parts.map { it.toIntOrNull() }
    if (parts.size != 3 || numbers.any { it == null || it < 0 }) {
        throw GradleException(
            "versionName '$versionName' must be MAJOR.MINOR.PATCH with numeric, non-negative components"
        )
    }
    val (major, minor, patch) = numbers.map { it!! }
    if (minor >= 100 || patch >= 100) {
        throw GradleException(
            "versionName '$versionName' is invalid for versionCode derivation " +
                "(major*10000 + minor*100 + patch): minor and patch must be < 100"
        )
    }
    return major * 10000 + minor * 100 + patch
}

// Issue #41: fail-closed release signing. Gradle decodes
// KEMON_RELEASE_KEYSTORE_BASE64 to a temp file under build/ (gitignored)
// and reads the password from KEMON_RELEASE_KEYSTORE_PASSWORD; the W4
// Android job (issue #37) only passes the environment through. Decoding
// happens here, at configuration time, only when the secret is present -
// absent env vars never fail configuration (debug builds and unit tests
// must keep working).
val releaseKeystoreBase64Env = "KEMON_RELEASE_KEYSTORE_BASE64"
val releaseKeystorePasswordEnv = "KEMON_RELEASE_KEYSTORE_PASSWORD"
val releaseKeystoreBase64 = providers.environmentVariable(releaseKeystoreBase64Env)
    .orNull?.trim()?.takeIf { it.isNotEmpty() }
val releaseKeystorePassword = providers.environmentVariable(releaseKeystorePasswordEnv)
    .orNull?.takeIf { it.isNotEmpty() }
var releaseKeystoreDecodeError: String? = null
val releaseKeystoreFile: File? = if (releaseKeystoreBase64 != null) {
    val file = layout.buildDirectory.file("release-signing/kemon-release.keystore").get().asFile
    file.parentFile.mkdirs()
    try {
        // Mime decoder tolerates the newlines a wrapped secret may carry.
        file.writeBytes(Base64.getMimeDecoder().decode(releaseKeystoreBase64))
        file
    } catch (e: IllegalArgumentException) {
        // Captured, not thrown here: an undecodable secret must not break
        // configuration for debug builds. The task-graph guard below
        // reports it when (and only when) a release artifact is requested.
        releaseKeystoreDecodeError = "$releaseKeystoreBase64Env is not valid Base64"
        null
    }
} else {
    null
}

// Fail closed: only a task that packages the release APK/AAB is gated, so
// debug builds, unit tests and lint keep working with no secrets present.
val releasePackagingTasks = setOf(
    "assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle",
    "installRelease",
)
gradle.taskGraph.whenReady {
    if (allTasks.any { it.name in releasePackagingTasks }) {
        val missing = mutableListOf<String>()
        if (releaseKeystoreBase64 == null) missing += releaseKeystoreBase64Env
        if (releaseKeystorePassword == null) missing += releaseKeystorePasswordEnv
        val problems = missing.map { "$it is missing or empty" } +
            listOfNotNull(releaseKeystoreDecodeError)
        if (problems.isNotEmpty() || releaseKeystoreFile == null) {
            throw GradleException(
                "Release signing is not configured (${problems.joinToString("; ")}). " +
                    "assembleRelease/bundleRelease fail closed rather than producing an " +
                    "unsigned or debug-signed APK; set the KEMON_RELEASE_KEYSTORE_* " +
                    "environment variables (see issue #41) or build the debug variant."
            )
        }
    }
}

android {
    namespace = "id.kemon"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.kemon"
        minSdk = 26
        targetSdk = 36
        versionName = "0.1.0"
        // Derived from versionName above - the single source of truth.
        // (release-verify.sh greps the versionName line, so it stays a
        // plain literal; versionCode itself is never hand-edited.)
        versionCode = deriveVersionCode(versionName!!)
    }

    signingConfigs {
        create("release") {
            if (releaseKeystoreFile != null && releaseKeystorePassword != null) {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = "kemon"
                keyPassword = releaseKeystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // FR-03: QR scanning (CameraX + ML Kit) and the Phone's self-signed identity.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    // Issue #26: A1 onboarding QR for the agent-download link (ZXing encode).
    implementation(libs.zxing.core)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    // TLS 1.3 on API 26-28, where the platform stack has no TLS 1.3.
    implementation(libs.conscrypt.android)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
