plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.hongguo.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.hongguo.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "1.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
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
            it.jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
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

tasks.register("verifyDebugDexRegisterBudget") {
    group = "verification"
    description = "Fails if any project method uses >= 235 Dalvik registers (guarding against Android ART VerifyError >256 registers)"
    doLast {
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val dexdumpName = if (isWin) "dexdump.exe" else "dexdump"
        val dexdumpFile = File(android.sdkDirectory, "build-tools/${android.buildToolsRevision}/$dexdumpName")
        if (!dexdumpFile.exists()) {
            logger.warn("Skipping DEX register budget check: dexdump not found at ${dexdumpFile.absolutePath}")
            return@doLast
        }
        val dexDir = layout.buildDirectory.dir("intermediates/dex/debug/mergeProjectDexDebug").get().asFile
        val dexFiles = dexDir.walkTopDown().filter { it.isFile && it.extension == "dex" }.toList()
        if (dexFiles.isEmpty()) {
            logger.warn("Skipping DEX register budget check: no project .dex files in ${dexDir.absolutePath}")
            return@doLast
        }

        val tempDir = File(System.getProperty("java.io.tmpdir"), "hongguo_dex_audit").apply { mkdirs() }
        val maxAllowed = 234
        val findings = mutableListOf<Triple<Int, String, String>>()
        val classRegex = Regex("""Class descriptor\s*:\s*'([^']+)'""")
        val methodRegex = Regex("""^\s*name\s*:\s*'([^']+)'""")
        val regRegex = Regex("""registers\s*:\s*(\d+)""")

        dexFiles.forEachIndexed { idx, dex ->
            val tmpDex = File(tempDir, "proj_${idx}.dex")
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
        println("DEX register budget audit (top 5 in io.github.hongguo.mobile, max allowed=$maxAllowed):")
        sorted.take(5).forEach { (regs, cls, m) ->
            println("  $regs regs: $cls.$m")
        }
        val violations = sorted.filter { it.first > maxAllowed }
        if (violations.isNotEmpty()) {
            val details = violations.joinToString("\n") { (regs, cls, m) -> "  - $regs regs: $cls.$m" }
            throw GradleException(
                "DEX register budget exceeded (> $maxAllowed, risky near 256 ART VerifyError limit):\n$details\n" +
                    "Extract sub-composables or helper functions (or group parameters into holder classes) to reduce stack-frame registers."
            )
        }
    }
}

afterEvaluate {
    tasks.findByName("assembleDebug")?.finalizedBy("verifyDebugDexRegisterBudget")
}
