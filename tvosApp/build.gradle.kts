import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    id("org.jetbrains.compose") version "1.13.0"
}

val shared = layout.projectDirectory.dir("../composeApp/src")

kotlin {
    val framework = XCFramework("SparrowTheater")
    listOf(tvosArm64(), tvosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "SparrowTheater"
            framework.add(this)
        }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir(shared.dir("playerMain/kotlin"))
            kotlin.srcDir(shared.dir("theaterMain/kotlin"))
            dependencies {
                implementation("com.sidpatchy.sparrow:sparrow-extensions:0.1.0-SNAPSHOT")
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.animation)
                implementation("org.jetbrains.compose.material3:material3:1.13.0")
                implementation(compose.components.resources)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            }
        }
        tvosMain {
            kotlin.srcDir(shared.dir("applePlaybackMain/kotlin"))
            kotlin.srcDir(shared.dir("mobileStorageMain/kotlin"))
            kotlin.srcDir(shared.dir("nativeTransferMain/kotlin"))
            dependencies {
                implementation("com.squareup.okio:okio:3.17.0")
                implementation("com.russhwolf:multiplatform-settings:1.3.0")
            }
        }
    }
}

compose.resources {
    packageOfResClass = "com.sidpatchy.sparrow.sparrow_player.generated.resources"
    customDirectory("commonMain", provider { shared.dir("commonMain/composeResources") })
}
