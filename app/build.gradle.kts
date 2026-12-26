@file:Suppress("UnstableApiUsage")

import com.android.build.api.dsl.ApplicationExtension
import java.io.FileInputStream
import java.util.Properties
import java.security.MessageDigest
import java.util.UUID

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.protobuf)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesFile = rootProject.file("local.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

val modVersionCode = 30
val modVersionName = "1.3.8"

// Fingerprint tracked source inputs, including uncommitted fixes. A template-only Sync
// task would otherwise preserve its old UUID when Kotlin/native code changed.
val runtimeBuildInputs = rootProject.fileTree(rootProject.projectDir) {
    include("app/src/main/**", "annotation/src/main/**", "processor/src/main/**", "qqinterface/src/main/**")
    include("app/libs/**", "gradle/**", "*.gradle.kts", "*/build.gradle.kts", "gradle.properties")
}
val runtimeBuildId = MessageDigest.getInstance("SHA-256").run {
    runtimeBuildInputs.files.sortedBy { it.relativeTo(rootProject.projectDir).invariantSeparatorsPath }
        .forEach { source ->
            update(source.relativeTo(rootProject.projectDir).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            update(0.toByte())
            update(source.readBytes())
            update(0.toByte())
        }
    digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
val runtimeUuid = UUID.nameUUIDFromBytes(runtimeBuildId.toByteArray(Charsets.UTF_8)).toString()
val zygiskOutputDir = layout.buildDirectory.dir("generated/zygisk-resources")

val processZygiskTemplate = tasks.register<Sync>("processZygiskTemplate") {
    description = "Generate Zygisk resources with a source-sensitive runtime identity"
    inputs.files(runtimeBuildInputs).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("runtimeBuildId", runtimeBuildId)
    inputs.property("versionName", modVersionName)
    inputs.property("versionCode", modVersionCode)
    from(file("src/main/zygisk-template"))
    into(zygiskOutputDir)
    filteringCharset = "UTF-8"
    inputs.property("uuid", runtimeUuid)
    filesMatching("module.prop") {
        expand(
            mapOf(
                "version" to modVersionName,
                "versionName" to modVersionName,
                "versionCode" to modVersionCode,
                "uuid" to runtimeUuid,
                "buildId" to runtimeBuildId
            )
        )
    }
    doLast {
        val carriageReturn = '\r'.code.toByte()
        zygiskOutputDir.get().asFile.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val bytes = file.readBytes()
                if (bytes.contains(carriageReturn)) {
                    file.writeBytes(bytes.filter { it != carriageReturn }.toByteArray())
                    logger.lifecycle("processZygiskTemplate: normalize CRLF -> LF  ${file.name}")
                }
            }
    }
}

tasks.named("preBuild").configure {
    dependsOn(processZygiskTemplate)
}

extensions.configure<ApplicationExtension> {
    namespace = "me.yxp.qfun"
    ndkVersion = "30.0.16248370"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "me.yxp.qfun"
        minSdk = 26
        targetSdk = 37
        versionCode = modVersionCode
        versionName = modVersionName
        buildConfigField("String", "RUNTIME_BUILD_ID", "\"$runtimeBuildId\"")

        ndk {
            abiFilters.add("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=none",
                    "-DLSPLANT_STANDALONE=ON",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    sourceSets {
        named("main") {
            resources.srcDir(zygiskOutputDir.get().asFile)
        }
    }

    signingConfigs {
        create("release") {
            keyAlias = keystoreProperties.getProperty("keyAlias") ?: ""
            keyPassword = keystoreProperties.getProperty("keyPassword") ?: ""
            storePassword = keystoreProperties.getProperty("storePassword") ?: ""
            val storeFileName = keystoreProperties.getProperty("storeFile") ?: ""
            if (storeFileName.isNotEmpty()) {
                storeFile = file(storeFileName)
            }
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
        prefab = true
    }

    buildTypes {
        debug {
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
            // Keep debug builds upgrade-compatible with the installed companion app.
            signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.28.0+"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    androidResources {
        additionalParameters += listOf(
            "--allow-reserved-package-id",
            "--package-id",
            "0x44",
        )
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF*.proto"
            )
            pickFirsts += setOf(
                "META-INF/services/**",
                "customize.sh",
                "action.sh",
                "uninstall.sh",
                "module.prop",
                "webroot/**",
                "META-INF/com/google/android/update-binary",
                "META-INF/com/google/android/updater-script"
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.core.ktx)
    implementation(libs.bsh)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.dalvik.dx)
    implementation(projects.annotation)
    implementation(libs.dexkit)
    implementation(libs.protobuf.java)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.activity)
    implementation(libs.compose.animation)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kyant0.backdrop)
    implementation(libs.kyant0.shapes)

    implementation(libs.dobby)
    implementation(libs.libcxx)

    ksp(projects.processor)

    compileOnly(projects.qqinterface)

    testImplementation(libs.junit)
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.37.1"
    }

    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
            }
        }
    }
}

val adb: String = androidComponents.sdkComponents.adb.get().asFile.absolutePath
val packageName = "com.tencent.mobileqq"
// adb shell am force-stop com.tencent.mobileqq
val killQQ = tasks.register<Exec>("killQQ") {
    description = ""
    group = "qfun"
    commandLine(adb, "shell", "am", "force-stop", packageName)
    isIgnoreExitValue = true
}
