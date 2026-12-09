plugins { alias(libs.plugins.android.application) }

android {
    namespace = "com.sidpatchy.sparrow.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.sidpatchy.sparrow.player"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies { implementation(project(":composeApp")) }
