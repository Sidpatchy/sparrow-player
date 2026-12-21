import java.security.MessageDigest
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.compose.web.tasks.UnpackSkikoWasmRuntimeTask
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

// CMP-10986 / WebKit 329421: Safari 27.2 can paint a white canvas when Skiko
// calls Wasm in tail position. Keep the call inside try so minification cannot
// turn it back into a tail call. Only modify the web build's extracted copy.
tasks.withType<UnpackSkikoWasmRuntimeTask>().configureEach {
    doLast {
        val glue = outputDir.file("skiko.mjs").get().asFile
        val source = glue.readText()
        val wrapper = Regex("""\(\.\.\.a\) => (\((\w+) = loadedWasm\._\["\2"\]\)\(\.\.\.a\))""")
        val patched = wrapper.replace(source) { match ->
            "(...a) => { try { return ${match.groupValues[1]} } catch (e) { throw e } }"
        }
        check(patched != source) { "Skiko web exports changed; review the Safari rendering workaround" }
        glue.writeText(patched)
    }
}

tasks
    .matching { it.name == "wasmJsBrowserDistribution" }
    .configureEach {
        doLast {
            val root = layout.buildDirectory.dir("dist/wasmJs/productionExecutable").get().asFile
            val worker = root.resolve("offline-worker.js")
            val template = file("src/wasmJsMain/resources/offline-worker.js").readText()
            val indexTemplate = file("src/wasmJsMain/resources/index.html").readText()
            val assets =
                root
                    .walkTopDown()
                    .filter { it.isFile && it != worker && it.extension !in setOf("map", "txt") }
                    .map { it.relativeTo(root).invariantSeparatorsPath }
                    .sorted()
                    .toList()
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(template.toByteArray())
            for (asset in assets) {
                hash.update(asset.toByteArray())
                hash.update(if (asset == "index.html") indexTemplate.toByteArray() else root.resolve(asset).readBytes())
            }
            val buildId = hash.digest().joinToString("") { "%02x".format(it) }.take(20)
            val index = root.resolve("index.html")
            index.writeText(indexTemplate.replace("BUILD_ID", buildId))
            worker.writeText(
                template
                    .replace(
                        "/* ASSETS */ []",
                        assets.joinToString(prefix = "[", postfix = "]") { "\"$it\"" },
                    )
                    .replace(
                        "BUILD_ID",
                        buildId,
                    )
            )
        }
    }

group = "com.sidpatchy.sparrow"

version = "0.1.0-SNAPSHOT"

val hostOs = System.getProperty("os.name")
val macHost = hostOs.startsWith("Mac")
val windowsHost = hostOs.startsWith("Windows")
val desktopNativePlatform = when {
    macHost -> if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "macosx-arm64" else "macosx-x86_64"
    windowsHost -> "windows-x86_64"
    else -> "linux-x86_64"
}
val desktopNativeDependencies = listOf(
    "org.bytedeco:ffmpeg:8.1.2-1.5.14:$desktopNativePlatform",
    "org.bytedeco:javacpp:1.5.14:$desktopNativePlatform",
)
val macNativeLibraries = configurations.create("macNativeLibraries") {
    isCanBeConsumed = false
    isTransitive = false
}
if (macHost) {
    desktopNativeDependencies.forEach { dependencies.add(macNativeLibraries.name, it) }
}

val macPlatformLibrary = layout.buildDirectory.file("mac-app/native/libSparrowMac.dylib")
val compileMacPlatform = tasks.register<Exec>("compileMacPlatform") {
    val source = rootProject.file("macosApp/SparrowMac.m")
    val javaHome = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    val headers = javaHome.map { it.metadata.installationPath.dir("include") }
    inputs.file(source)
    inputs.dir(headers)
    outputs.file(macPlatformLibrary)
    onlyIf { macHost }
    doFirst {
        val library = macPlatformLibrary.get().asFile
        library.parentFile.mkdirs()
        commandLine(
            "xcrun", "clang", "-dynamiclib", "-fobjc-arc", "-mmacosx-version-min=15.0",
            "-I${headers.get().asFile}", "-I${headers.get().dir("darwin").asFile}",
            "-framework", "AppKit", "-framework", "MediaPlayer", "-framework", "Security",
            source.absolutePath, "-o", library.absolutePath,
        )
    }
}
if (macHost) {
    tasks.withType<JavaExec>().matching { it.name == "run" }.configureEach {
        dependsOn(compileMacPlatform)
        systemProperty("sparrow.macos.library", macPlatformLibrary.get().asFile.absolutePath)
    }
}

val prepareMacLibraries = tasks.register<Sync>("prepareMacLibraries") {
    into(layout.buildDirectory.dir("mac-app/resources"))
    from({ macNativeLibraries.map { zipTree(it) } }) {
        include("**/*.dylib")
        eachFile { relativePath = org.gradle.api.file.RelativePath(true, "macos", name) }
        includeEmptyDirs = false
    }
    if (macHost) from(compileMacPlatform) { into("macos") }
}

val macIcons = layout.buildDirectory.dir("mac-app/icons")
val generateMacIcon = tasks.register<Exec>("generateMacIcon") {
    val script = rootProject.file("macosApp/make-icon.sh")
    val artwork = rootProject.file("iosApp/Sparrow.icon")
    inputs.file(script)
    inputs.dir(artwork)
    outputs.dir(macIcons)
    onlyIf { macHost }
    commandLine("bash", script, artwork, macIcons.get().asFile)
}

if (macHost) {
    // Compose app resources go under Contents/app. macOS looks for Assets.car in
    // Contents/Resources, which jpackage can populate before signing the app.
    tasks.withType<AbstractJPackageTask>().matching { it.targetFormat == TargetFormat.AppImage }.configureEach {
        val resources = macIcons.map { it.dir("Resources") }
        dependsOn(generateMacIcon)
        inputs.dir(resources)
        // Both the @argfile parser and --app-content split paths on spaces.
        freeArgs.addAll("--app-content", """'"${resources.get().asFile.absolutePath}"'""")
    }
}

kotlin {
    jvm("desktop")
    android {
        namespace = "com.sidpatchy.sparrow.player"
        compileSdk = 37
        minSdk = 26
        androidResources.enable = true
    }
    val iosFramework = project.XCFramework("SparrowPlayer")
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "SparrowPlayer"
            iosFramework.add(this)
        }
    }
    wasmJs {
        browser {
            commonWebpackConfig {
                outputFileName = "sparrow-player.js"
            }
        }
        binaries.executable()
    }
    jvmToolchain(25)
    sourceSets {
        // Also compiled by the isolated tvosApp build. Keep TV UI and its
        // remote handling out of the iPhone, iPad and browser compilations.
        commonMain.get().kotlin.srcDir("src/playerMain/kotlin")
        listOf(getByName("desktopMain"), androidMain.get()).forEach {
            it.kotlin.srcDir("src/theaterMain/kotlin")
        }
        iosMain.get().kotlin.srcDir("src/applePlaybackMain/kotlin")
        listOf(getByName("desktopMain"), androidMain.get(), iosMain.get()).forEach {
            it.kotlin.srcDir("src/composeInputMain/kotlin")
            it.kotlin.srcDir("src/nativeTransferMain/kotlin")
            it.dependencies { implementation("com.squareup.okio:okio:3.17.0") }
        }
        listOf(getByName("desktopMain"), wasmJsMain.get()).forEach {
            it.kotlin.srcDir("src/skiaBackdropMain/kotlin")
        }
        listOf(androidMain.get(), iosMain.get()).forEach {
            it.kotlin.srcDir("src/mobileMain/kotlin")
            it.kotlin.srcDir("src/mobileStorageMain/kotlin")
            it.dependencies {
                implementation("io.github.vinceglb:filekit-dialogs:0.17.1")
            }
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("androidx.media3:media3-exoplayer:1.11.1")
            implementation("androidx.media3:media3-session:1.11.1")
        }
        iosMain.dependencies { implementation("com.russhwolf:multiplatform-settings:1.3.0") }
        iosTest.dependencies { implementation(kotlin("test")) }
        commonMain.dependencies {
            implementation("com.sidpatchy.sparrow:sparrow-extensions:0.1.0-SNAPSHOT")
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.animation)
            implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
            implementation(compose.components.resources)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation("io.ktor:ktor-client-mock:3.5.0")
        }
        getByName("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.bytedeco:javacv:1.5.14") { isTransitive = false }
            implementation("org.bytedeco:ffmpeg:8.1.2-1.5.14")
            implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
            implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
            if (!macHost) desktopNativeDependencies.forEach { runtimeOnly(it) }
        }
        wasmJsMain.dependencies { implementation("org.jetbrains.kotlinx:kotlinx-browser:0.6.1") }
    }
}

compose.resources {
    packageOfResClass = "com.sidpatchy.sparrow.sparrow_player.generated.resources"
}

compose.desktop {
    application {
        mainClass = "com.sidpatchy.sparrow.player.MainKt"
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        // AWT chooses the native title and control colors before the first window opens.
        if (macHost) jvmArgs("-Dapple.awt.application.appearance=NSAppearanceNameDarkAqua")
        nativeDistributions {
            packageName = "Sparrow"
            packageVersion = "0.1.0"
            // JDKs without packaged modules can link the application runtime, but cannot include jdk.jlink itself.
            modules("java.se", "jdk.charsets", "jdk.crypto.ec", "jdk.localedata", "jdk.unsupported", "jdk.zipfs")
            if (windowsHost) modules("jdk.crypto.mscapi")
            // Linux MPRIS uses dbus-java's native Unix socket transport and UnixSystem.
            if (!macHost && !windowsHost) modules("jdk.net", "jdk.security.auth")
            if (macHost) {
                appResourcesRootDir.set(layout.dir(prepareMacLibraries.map { it.destinationDir }))
            }
            linux {
                iconFile.set(project.file("src/desktopMain/composeResources/drawable/sparrow_icon.png"))
            }
            windows {
                iconFile.set(project.file("src/desktopMain/sparrow.ico"))
            }
            macOS {
                bundleID = "com.sidpatchy.sparrow.player"
                packageVersion = "1.0.0"
                appCategory = "public.app-category.music"
                minimumSystemVersion = "15.0"
                packageBuildVersion = providers.environmentVariable("SPARROW_MAC_BUILD_NUMBER").orNull
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleIconName</key><string>Sparrow</string>
                        <key>ITSAppUsesNonExemptEncryption</key><false/>
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>Connect to your Sparrow music server on the local network.</string>
                    """.trimIndent()
                }
                if (macHost) iconFile.set(generateMacIcon.map { macIcons.get().file("Sparrow.icns") })
            }
        }
    }
}
