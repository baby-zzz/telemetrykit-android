import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.dokka)
    // For the :androidx and :r8check subprojects (loaded here once so the modules share one plugin classpath)
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// A plain Kotlin/JVM library: nothing here needs the Android SDK (OkHttp, kotlinx and java.io only), and it runs on
// Android (JVM 17 bytecode; java.time needs API 26+ or core library desugaring).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-Xjsr305=strict")
    }
}

dependencies {
    // In the public API: CoroutineScope, Json, the @Serializable payload types
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    // Not in the public API: the transport keeps its own client
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
    systemProperty("telemetrykit.version", project.version.toString())
}

// Maven Central (Central Portal) through the vanniktech plugin: sources jar, a javadoc jar with the Dokka HTML of the
// public API (javadoc.io shows it), signed
// POM. Credentials and the signing key come from ORG_GRADLE_PROJECT_* variables in the release workflow.
mavenPublishing {
    publishToMavenCentral()
    // Signed only when the release job provides the key, so publishToMavenLocal works without one (Central rejects an
    // unsigned upload, so a release can never go out unsigned)
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }
    coordinates(group.toString(), "telemetrykit", version.toString())
    configure(KotlinJvm(javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"), sourcesJar = true))
    pom {
        name.set("TelemetryKit for Android")
        description.set("A minimal Grafana Faro receiver client for Kotlin/JVM and Android, without OpenTelemetry")
        inceptionYear.set("2026")
        url.set("https://babyzzz.app/open-source")
        licenses {
            license {
                name.set("ISC License")
                url.set("https://opensource.org/license/isc-license-txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("baby-zzz")
                name.set("Baby Zzz's LLC")
                url.set("https://babyzzz.app")
            }
        }
        scm {
            url.set("https://github.com/baby-zzz/telemetrykit-android")
            connection.set("scm:git:git://github.com/baby-zzz/telemetrykit-android.git")
            developerConnection.set("scm:git:ssh://git@github.com/baby-zzz/telemetrykit-android.git")
        }
    }
}
