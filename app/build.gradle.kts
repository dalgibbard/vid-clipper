import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("jacoco")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secretOrProp(env: String, prop: String): String? =
    System.getenv(env) ?: keystoreProps.getProperty(prop)
val releaseStorePath = secretOrProp("KEYSTORE_PATH", "storeFile")
val releaseStorePassword = secretOrProp("KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = secretOrProp("KEY_ALIAS", "keyAlias")
val releaseKeyPassword = secretOrProp("KEY_PASSWORD", "keyPassword")
val canSignRelease = releaseStorePath != null && File(releaseStorePath).isFile

android {
    namespace = "info.fingaz.vidclipper"
    compileSdk = 34

    defaultConfig {
        applicationId = "info.fingaz.vidclipper"
        minSdk = 24
        targetSdk = 34
        versionCode = 45
        versionName = "1.0.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        if (canSignRelease) {
            create("release") {
                storeFile = File(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (canSignRelease) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("com.google.android.material:material:1.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

tasks.withType<Test>().configureEach {
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
    configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    group = "verification"
    description = "Unit test coverage report (text + xml + html)"
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    val buildDir = layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile
    classDirectories.setFrom(
        fileTree(buildDir) {
            exclude(
                "**/R.class",
                "**/R$*.class",
                "**/BuildConfig.*",
                // thin adapter over Media3 Transformer; needs real codecs, exercised on-device
                "**/TransformerClipExporter*.class"
            )
        }
    )
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(
        fileTree(layout.buildDirectory) { include("jacoco/testDebugUnitTest.exec") }
    )
}

