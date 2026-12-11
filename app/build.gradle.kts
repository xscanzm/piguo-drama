import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val releaseKeystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}
val releaseStorePath = System.getenv("PIGUO_KEYSTORE_PATH")
    ?: releaseKeystoreProps.getProperty("storeFile")
val releaseStorePassword = System.getenv("PIGUO_KEYSTORE_PASSWORD")
    ?: releaseKeystoreProps.getProperty("storePassword")
val releaseKeyAlias = System.getenv("PIGUO_KEY_ALIAS")
    ?: releaseKeystoreProps.getProperty("keyAlias")
val releaseKeyPassword = System.getenv("PIGUO_KEY_PASSWORD")
    ?: releaseKeystoreProps.getProperty("keyPassword")
val hasCustomReleaseSigning = !releaseStorePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    rootProject.file(releaseStorePath).isFile

android {
    namespace = "io.github.hongguo.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.hongguo.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = 21
        versionName = "1.7.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasCustomReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (hasCustomReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.jvmArgs("-Dfile.encoding=UTF-8")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.database)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.ui.tooling)
}

fun runDexRegisterBudgetAudit(variantName: String, candidateDirs: List<File>) {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val dexdumpName = if (isWin) "dexdump.exe" else "dexdump"
    val dexdumpFile = File(android.sdkDirectory, "build-tools/${android.buildToolsRevision}/$dexdumpName")
    if (!dexdumpFile.exists()) {
        logger.warn("Skipping $variantName DEX register budget check: dexdump not found at ${dexdumpFile.absolutePath}")
        return
    }
    val dexFiles = candidateDirs
        .filter { it.exists() }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "dex" }.toList() }
    if (dexFiles.isEmpty()) {
        logger.warn("Skipping $variantName DEX register budget check: no .dex files found")
        return
    }

    val tempDir = File(System.getProperty("java.io.tmpdir"), "hongguo_dex_audit_$variantName").apply { mkdirs() }
    val warnAbove = 180
    val maxAllowed = 234
    val findings = mutableListOf<Triple<Int, String, String>>()
    val classRegex = Regex("""Class descriptor\s*:\s*'([^']+)'""")
    val methodRegex = Regex("""^\s*name\s*:\s*'([^']+)'""")
    val regRegex = Regex("""registers\s*:\s*(\d+)""")

    dexFiles.forEachIndexed { idx, dex ->
        val tmpDex = File(tempDir, "${variantName}_$idx.dex")
        dex.copyTo(tmpDex, overwrite = true)
        val proc = ProcessBuilder(dexdumpFile.absolutePath, "-d", tmpDex.absolutePath)
            .redirectErrorStream(true)
            .start()
        var inProjectClass = false
        var currentClass = ""
        var currentMethod = ""
        proc.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val clsMatch = classRegex.find(line)
                if (clsMatch != null) {
                    currentClass = clsMatch.groupValues[1]
                    inProjectClass = currentClass.startsWith("Lio/github/hongguo/mobile/")
                } else if (inProjectClass) {
                    val mMatch = methodRegex.find(line)
                    if (mMatch != null) {
                        currentMethod = mMatch.groupValues[1]
                    } else {
                        val rMatch = regRegex.find(line)
                        if (rMatch != null) {
                            findings.add(Triple(rMatch.groupValues[1].toInt(), currentClass, currentMethod))
                        }
                    }
                }
            }
        }
        val exitCode = proc.waitFor()
        if (exitCode != 0) {
            throw GradleException("dexdump failed with exit code $exitCode on ${tmpDex.absolutePath}")
        }
    }

    val sorted = findings.sortedByDescending { it.first }
    println("DEX register budget audit [$variantName] (top 5, warn>$warnAbove, max=$maxAllowed):")
    sorted.take(5).forEach { (regs, cls, m) ->
        println("  $regs regs: $cls.$m")
    }
    val highRegs = sorted.filter { it.first > warnAbove && it.first <= maxAllowed }
    if (highRegs.isNotEmpty()) {
        logger.warn("Methods approaching DEX register limit (>$warnAbove): ${highRegs.joinToString { "${it.first}:${it.second}.${it.third}" }}")
    }
    val violations = sorted.filter { it.first > maxAllowed }
    if (violations.isNotEmpty()) {
        val details = violations.joinToString("\n") { (regs, cls, m) -> "  - $regs regs: $cls.$m" }
        throw GradleException(
            "DEX register budget exceeded [$variantName] (> $maxAllowed, risky near 256 ART VerifyError limit):\n$details\n" +
                "Extract sub-composables or helper functions (or group parameters into holder classes) to reduce stack-frame registers."
        )
    }
}

tasks.register("verifyDebugDexRegisterBudget") {
    group = "verification"
    description = "Fails if any debug project method uses >= 235 Dalvik registers"
    doLast {
        runDexRegisterBudgetAudit(
            "debug",
            listOf(layout.buildDirectory.dir("intermediates/dex/debug/mergeProjectDexDebug").get().asFile)
        )
    }
}

tasks.register("verifyReleaseDexRegisterBudget") {
    group = "verification"
    description = "Fails if any release method uses >= 235 Dalvik registers"
    doLast {
        runDexRegisterBudgetAudit(
            "release",
            listOf(
                layout.buildDirectory.dir("intermediates/dex/release/minifyReleaseWithR8").get().asFile,
                layout.buildDirectory.dir("intermediates/dex/release").get().asFile
            )
        )
    }
}

afterEvaluate {
    tasks.findByName("assembleDebug")?.finalizedBy("verifyDebugDexRegisterBudget")
    tasks.findByName("assembleRelease")?.finalizedBy("verifyReleaseDexRegisterBudget")
}
