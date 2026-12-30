import java.util.Properties
import java.io.FileInputStream

val releasePropsFile = rootProject.file("keystore.properties")
val releaseProps = Properties().apply {
    if (releasePropsFile.exists()) FileInputStream(releasePropsFile).use { load(it) }
}

plugins {
    id("com.android.application")
}

android {
    namespace = "com.crystaladb.keeper"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.crystaladb.keeper"
        minSdk = 21
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (releasePropsFile.exists()) {
            create("officialRelease") {
                storeFile = file(releaseProps.getProperty("storeFile"))
                storePassword = releaseProps.getProperty("storePassword")
                keyAlias = releaseProps.getProperty("keyAlias")
                keyPassword = releaseProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releasePropsFile.exists()) signingConfigs.getByName("officialRelease") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
    }
}
