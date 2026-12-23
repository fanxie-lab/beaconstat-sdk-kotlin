plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

kotlin {
    explicitApi()
    // Compile with the current Kotlin, but emit metadata and depend on a stdlib that a host on Kotlin 2.0 can read.
    coreLibrariesVersion = libs.versions.kotlinStdlib.get()
    compilerOptions {
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    }
}

android {
    namespace = "com.fanxielab.beaconstat"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

tasks.withType<Test>().configureEach {
    // Robolectric on recent SDKs reaches into JDK internals; needed on JDK 17+.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}

dependencies {
    implementation(libs.androidx.lifecycle.process)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
}

mavenPublishing {
    // Central Portal. Signing runs only when keys are supplied (CI sets ORG_GRADLE_PROJECT_signingInMemoryKey
    // from the SIGNING_IN_MEMORY_KEY secret), so `publishToMavenLocal` works on any machine.
    publishToMavenCentral()
    if (providers.gradleProperty("signingInMemoryKey").isPresent ||
        providers.gradleProperty("signing.keyId").isPresent
    ) {
        signAllPublications()
    }

    coordinates("com.fanxielab", "beaconstat-android", "1.0.0")

    pom {
        name.set("Beaconstat for Android")
        description.set("Usage analytics for Android apps. Lightweight, offline-first, no third-party dependencies.")
        inceptionYear.set("2026")
        url.set("https://github.com/fanxie-lab/beaconstat-sdk-kotlin")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("fanxie-lab")
                name.set("Fanxie Lab")
                url.set("https://github.com/fanxie-lab")
            }
        }
        scm {
            url.set("https://github.com/fanxie-lab/beaconstat-sdk-kotlin")
            connection.set("scm:git:git://github.com/fanxie-lab/beaconstat-sdk-kotlin.git")
            developerConnection.set("scm:git:ssh://git@github.com/fanxie-lab/beaconstat-sdk-kotlin.git")
        }
    }
}
