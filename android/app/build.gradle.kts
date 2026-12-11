import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

fun buildConfigString(name: String): String {
    val value = providers.gradleProperty(name)
        .orElse(providers.environmentVariable(name))
        .orElse("")
        .get()
    return "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

android {
    namespace = "com.torxone.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.torxone.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "0.1.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TORX_STUN_URLS", buildConfigString("TORX_STUN_URLS"))
        buildConfigField("String", "TORX_TURN_URLS", buildConfigString("TORX_TURN_URLS"))
        buildConfigField("String", "TORX_TURN_USERNAME", buildConfigString("TORX_TURN_USERNAME"))
        buildConfigField("String", "TORX_TURN_CREDENTIAL", buildConfigString("TORX_TURN_CREDENTIAL"))
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
        release {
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            pickFirsts += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    sourceSets {
        getByName("test").assets.directories.add("$projectDir/schemas")
        getByName("androidTest").assets.directories.add("$projectDir/schemas")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.maxHeapSize = "2048m"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Both variants export the same Room schema. Concurrent writers can truncate the
// JSON while the other processor reads it when debug and release share a build.
tasks.matching { it.name == "kspReleaseKotlin" }.configureEach {
    mustRunAfter(tasks.matching { it.name == "kspDebugKotlin" })
}

dependencies {
    // â”€â”€ Compose BOM â”€â”€
    val composeBom = platform("androidx.compose:compose-bom:2026.03.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // â”€â”€ AndroidX core â”€â”€
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    // â”€â”€ Room (encrypted DB via SQLCipher) â”€â”€
    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    ksp("androidx.room:room-compiler:$roomVersion")
    implementation("net.zetetic:sqlcipher-android:4.10.0@aar")
    implementation("androidx.sqlite:sqlite:2.7.1")

    // â”€â”€ Security / Crypto â”€â”€
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.85")

    // â”€â”€ Nearby Connections â”€â”€
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // â”€â”€ Embedded Tor runtime â”€â”€
    implementation("info.guardianproject:tor-android:0.4.9.13")
    implementation("info.guardianproject:jtorctl:0.4.5.7")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")

    // â”€â”€ Coroutines â”€â”€
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // â”€â”€ Serialization â”€â”€
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // â”€â”€ CameraX (QR scanning) â”€â”€
    val cameraxVersion = "1.6.0"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.exifinterface:exifinterface:1.4.2")

    // â”€â”€ ZXing (QR gen/scan) â”€â”€
    implementation("com.google.zxing:core:3.5.3")

    // â”€â”€ Biometric â”€â”€
    implementation("androidx.biometric:biometric:1.1.0")

    // â”€â”€ DataStore â”€â”€
    implementation("androidx.datastore:datastore-preferences:1.2.1")

    // â”€â”€ WebRTC (media engine for voice/video calls) â”€â”€
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Mitigates GHSA-xxph-c9ww-hj94 uncontrolled memory allocation in Guava deserialization")
        }
    }

    // â”€â”€ Testing â”€â”€
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("app.cash.turbine:turbine:1.2.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

// Resolve the actual release graph and hash the selected Tor Android artifact.
tasks.register("securityInventory") {
    val inventoryDir = layout.buildDirectory.dir("reports/security")
    outputs.dir(inventoryDir)
    outputs.upToDateWhen { false }
    doLast {
        val destination = inventoryDir.get().asFile.apply { mkdirs() }
        val artifacts = configurations.getByName("releaseRuntimeClasspath")
            .resolvedConfiguration.resolvedArtifacts
        val modules = artifacts.map { it.moduleVersion.id }
            .distinctBy { "${it.group}:${it.name}:${it.version}" }
            .sortedBy { "${it.group}:${it.name}:${it.version}" }
        fun escaped(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
        val torArtifact = artifacts.single {
            it.moduleVersion.id.group == "info.guardianproject" && it.name == "tor-android"
        }
        val torVersion = torArtifact.moduleVersion.id.version
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(torArtifact.file.readBytes()).joinToString("") { "%02x".format(it) }
        val components = modules.map { id ->
            val purl = "pkg:maven/${id.group}/${id.name}@${id.version}"
            val hashes = if (id == torArtifact.moduleVersion.id)
                """, "hashes":[{"alg":"SHA-256","content":"$hash"}]""" else ""
            """{"type":"library","group":"${escaped(id.group)}","name":"${escaped(id.name)}","version":"${escaped(id.version)}","purl":"${escaped(purl)}"$hashes}"""
        }.toMutableList()
        components += """{"type":"library","name":"tor","version":"${escaped(torVersion)}","purl":"pkg:generic/tor@${escaped(torVersion)}"}"""
        destination.resolve("sbom.cdx.json").writeText(
            """{"bomFormat":"CycloneDX","specVersion":"1.5","version":1,"components":[${components.joinToString(",")}]}"""
        )
        destination.resolve("dependencies.txt").writeText(
            modules.joinToString("\n") { "${it.group}:${it.name}:${it.version}" } +
                "\ntor-android:$torVersion SHA-256=$hash\n"
        )
    }
}
