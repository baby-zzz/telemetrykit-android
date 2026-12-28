import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// An app minified like a real release build, with no keep rules of its own: what the capture needs from Compose must come
// from androidx/consumer-rules.pro. The unit tests run unminified, so they cannot see R8 remove or rename it.
android {
    namespace = "app.babyzzz.telemetrykit.r8check"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.babyzzz.telemetrykit.r8check"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint { checkReleaseBuilds = false }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":androidx"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
}

// What a device is not needed for: R8 kept the members and the package the capture looks for (androidx/consumer-rules.pro)
val verifyR8 by tasks.registering {
    val mapping = layout.buildDirectory.file("outputs/mapping/release/mapping.txt")
    dependsOn("minifyReleaseWithR8", "mergeReleaseComposeMapping")
    inputs.file(mapping)
    doLast {
        val members = HashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        val classes = HashMap<String, String>()
        mapping.get().asFile.forEachLine { line ->
            if (line.startsWith("#") || line.isBlank()) return@forEachLine
            if (!line.startsWith(" ")) {
                val (from, to) = line.removeSuffix(":").split(" -> ")
                classes[from] = to
                current = members.getOrPut(from) { ArrayList() }
            } else {
                current?.add(line.trim())
            }
        }
        val background = members["androidx.compose.foundation.BackgroundElement"].orEmpty()
        check(background.any { it.startsWith("androidx.compose.ui.graphics.Brush brush -> ") }) { "R8 removed BackgroundElement.brush: replays lose every background" }
        val painter = members["androidx.compose.ui.graphics.vector.VectorPainter"].orEmpty()
        check(painter.any { it.substringAfter(" -> ").startsWith("getName") }) { "R8 removed or renamed VectorPainter.getName: replays lose their icons" }
        val lambdas = classes.filterKeys { Regex("androidx\\.compose\\.material3\\.[A-Z].*Lambda.*").matches(it) }.values
        check(lambdas.isNotEmpty() && lambdas.all { it.startsWith("androidx.compose.material3.") || it.startsWith("R8$$") }) { "R8 moved Material 3's lambdas: replays lose the top app bar and the drawer scrim" }
    }
}
tasks.named("check") { dependsOn(verifyR8) }
