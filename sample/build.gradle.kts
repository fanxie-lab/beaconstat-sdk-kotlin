plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.fanxielab.beaconstat.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fanxielab.beaconstat.sample"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // The release build is only a check that R8 plus the library's consumer rules work.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":beaconstat"))
}
