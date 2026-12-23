import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Version and update source live in gradle.properties. A release is 1.2.3, a beta
// of it 1.2.3-beta.4. versionCode follows the version (update/Versions.kt has the
// same rule): 1.2.3 -> 1020399 and 1.2.3-beta.4 -> 1020304, so a beta comes after
// everything before its release and before the release itself.
val appVersion = providers.gradleProperty("seidr.version").get()
val appVersionCode = Regex("""(\d+)\.(\d+)\.(\d+)(?:-beta\.(\d+))?""").matchEntire(appVersion)
    .let { requireNotNull(it) { "seidr.version must be major.minor.patch or major.minor.patch-beta.N: '$appVersion'" } }
    .groupValues.drop(1).let { (major, minor, patch, beta) ->
        val n = beta.ifEmpty { "99" }.toInt()
        require(minor.toInt() < 100 && patch.toInt() < 100 && n in 1..99) {
            "seidr.version: minor and patch must be below 100, and a beta's number from 1 to 98"
        }
        major.toInt() * 1_000_000 + minor.toInt() * 10_000 + patch.toInt() * 100 + n
    }
val githubRepo = providers.gradleProperty("seidr.repo").get()

// Release signing: a keystore outside the repo, in ~/.config/seidr/. Without it,
// release builds come out unsigned and don't self-update (another key's updates
// wouldn't install anyway). Losing it means every installed copy must be
// uninstalled before a new build will install, so back it up.
val home: String = System.getProperty("user.home")
val keystoreFile = file("$home/.config/seidr/release.jks")
val signingProps = Properties().apply {
    val f = file("$home/.config/seidr/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val canSign = keystoreFile.isFile

// scripts/showcase.sh: -Pseidr.demo makes the build that films the website's clips, for the
// emulator. It's an app of its own, built in a folder of its own, with src/demo in it.
val demo = providers.gradleProperty("seidr.demo").isPresent
if (demo) layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("build/showcase/app"))

/** Android 9: older TVs never get past it. Lint says what needs a check (`data/OlderAndroid`). */
val oldestSdk = 28

android {
    lint {
        // Each of these is deliberate; the reason is beside it.
        disable += listOf(
            "InsecureBaseConfiguration", // home servers are often plain http on the LAN or Tailscale
            "ExportedService",           // the media session must be reachable by controllers and Android Auto
            "ExportedContentProvider",   // CoverProvider serves art to the car, which needs it exported
            "BatteryLife",               // background playback has to survive OEM battery managers
            "NonResizeableActivity",     // the immersive XR activity is a fixed landscape surface
            "DiscouragedApi",            // the same activity's orientation; getIdentifier reads Samsung's palettes
            "ChromeOsAbiSupport",        // no x86 build: phones, TVs and the Quest are all ARM
            "VectorPath", "VectorRaster", // banner and wordmark are drawn once, rarely
            "UseKtx",                    // style only
            "AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable", // versions move on our schedule
        )
        abortOnError = true
        warningsAsErrors = false
    }

    namespace = "eu.bradshaw.seidr"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "eu.bradshaw.seidr"
        minSdk = oldestSdk
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        // The latest release's version.json (see the dist task and scripts/release.sh).
        buildConfigField("String", "UPDATE_URL",
            if (canSign) "\"https://github.com/$githubRepo/releases/latest/download/version.json\"" else "\"\"")
        // With betas on: "latest" never names a prerelease, so the updater reads the list.
        buildConfigField("String", "RELEASES_URL",
            if (canSign) "\"https://api.github.com/repos/$githubRepo/releases?per_page=30\"" else "\"\"")
        // Phones and 64-bit TVs, plus 32-bit-userspace TVs.
        // -Pseidr.abi=x86 is for the Android 9 TV emulator, which can't run ARM apps.
        val abi = providers.gradleProperty("seidr.abi").orNull
        ndk { abiFilters += if (abi != null) listOf(abi) else if (demo) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                // projectM's parser comes generated. Where flex and bison are installed (CI) it would be made again,
                // in the source folder, by each ABI's build at once: one could compile it half written.
                arguments += listOf("-DCMAKE_DISABLE_FIND_PACKAGE_FLEX=TRUE", "-DCMAKE_DISABLE_FIND_PACKAGE_BISON=TRUE")
            }
        }
    }

    // MilkDrop: libprojectM (vendored in src/main/cpp/projectm) plus a JNI shim.
    // Ninja keeps it incremental: once built, it only recompiles when the C++ changes.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    if (canSign) signingConfigs {
        create("release") {
            storeFile = keystoreFile
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = "seidr"
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (canSign) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = if (demo) ".demo" else ".debug"
            // No self-update: the published APK is the release build, another package.
            buildConfigField("String", "UPDATE_URL", "\"\"")
            buildConfigField("String", "RELEASES_URL", "\"\"")
            resValue("string", "app_name", "Seiðr (debug)")
        }
    }

    if (demo) sourceSets.getByName("debug") {
        kotlin.directories += "src/demo/java"
        manifest.srcFile("src/demo/AndroidManifest.xml")
    }

    // Lists the translations (values-*) for Android's per-app language setting.
    androidResources { generateLocaleConfig = true }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
        prefab = true // the OpenXR loader's headers and library, for CMake
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// --- dist: build/dist/{seidr-<version>.apk, seidr-<version>.dm, version.json} -----
//
// What scripts/release.sh uploads to a GitHub release. version.json names the
// APK by its tagged URL, not "latest", so a release published mid-download
// can't swap the file under the checksum.

abstract class DistTask : DefaultTask() {
    @get:InputFiles abstract val apkDir: DirectoryProperty
    @get:Internal abstract val loader: Property<BuiltArtifactsLoader>
    @get:Input abstract val applicationId: Property<String>
    @get:Input abstract val repo: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Input abstract val signed: Property<Boolean>
    @get:InputFile abstract val changelog: RegularFileProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun run() {
        if (!signed.get()) throw GradleException("No release keystore at ~/.config/seidr/release.jks: dist needs a signed build")
        val out = outDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val output = (loader.get().load(apkDir.get()) ?: throw GradleException("no APK built")).elements.single()
        val version = output.versionName ?: throw GradleException("the APK has no versionName")
        val name = "seidr-$version.apk"
        val dest = File(out, name)
        File(output.outputFile).copyTo(dest, overwrite = true)
        val sha = MessageDigest.getInstance("SHA-256").digest(dest.readBytes()).joinToString("") { "%02x".format(it) }
        // What to compile at install (src/main/baseline-prof.txt and the libraries' own).
        // Without it Android leaves a sideloaded app uncompiled until it's next idle and
        // charging, and a slow TV crawls. Beside the APK under the same name, as
        // `adb install-multiple` wants it.
        val profile = File(out, "seidr-$version.dm")
        File(apkDir.get().asFile, "baselineProfiles/0/${File(output.outputFile).nameWithoutExtension}.dm").copyTo(profile)
        val profileSha = MessageDigest.getInstance("SHA-256").digest(profile.readBytes()).joinToString("") { "%02x".format(it) }
        // This version's section of CHANGELOG.md, for the update prompt's What's new
        // (the installed app only has its own). Same rules as update/Changelog.kt.
        // A beta's is its release's: 1.2.3-beta.4 has what 1.2.3 has so far.
        val base = version.substringBefore("-")
        val section = changelog.get().asFile.readLines()
            .dropWhile { it.trim() != "## $base" }.drop(1).takeWhile { !it.startsWith("## ") }
        val items = mutableListOf<String>()
        for (line in section) when {
            line.startsWith("- ") -> items += line.removePrefix("- ").trim()
            line.isNotBlank() && line.first().isWhitespace() && items.isNotEmpty() -> items[items.lastIndex] += " " + line.trim()
        }
        if (items.isEmpty()) throw GradleException("CHANGELOG.md has no entries under ## $base")
        val notes = groovy.json.JsonOutput.toJson(items.joinToString("\n") { "• " + it.replace("**", "") })
        File(out, "version.json").writeText(
            """
            {
              "applicationId": "${applicationId.get()}",
              "versionCode": ${output.versionCode},
              "versionName": "$version",
              "apk": "https://github.com/${repo.get()}/releases/download/v$version/$name",
              "sha256": "$sha",
              "size": ${dest.length()},
              "profile": "https://github.com/${repo.get()}/releases/download/v$version/${profile.name}",
              "profileSha256": "$profileSha",
              "minSdk": ${minSdk.get()},
              "notes": $notes
            }
            """.trimIndent() + "\n"
        )
        logger.lifecycle("+ seidr $version (${output.versionCode}) → $out")
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        tasks.register<DistTask>("dist") {
            group = "distribution"
            description = "Build the signed release APK and version.json into build/dist/"
            apkDir.set(variant.artifacts.get(SingleArtifact.APK))
            loader.set(variant.artifacts.getBuiltArtifactsLoader())
            applicationId.set(variant.applicationId)
            repo.set(githubRepo)
            minSdk.set(oldestSdk)
            signed.set(canSign)
            changelog.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
            outDir.set(rootProject.layout.buildDirectory.dir("dist"))
        }
    }
    // CHANGELOG.md at the root is the one copy; each build bundles it as an asset (What's new).
    onVariants { variant ->
        val copy = tasks.register<ChangelogAsset>("${variant.name}ChangelogAsset") {
            changelog.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(copy, ChangelogAsset::outDir)
    }
}

abstract class ChangelogAsset : DefaultTask() {
    @get:InputFile abstract val changelog: RegularFileProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        changelog.get().asFile.copyTo(File(out, "CHANGELOG.md"))
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.material3.adaptive:adaptive:1.3.0")
    implementation("androidx.compose.material3.adaptive:adaptive-layout:1.3.0")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-process:2.11.0")

    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.retrofit2:retrofit:3.0.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("androidx.work:work-runtime-ktx:2.12.0")

    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")

    // The headset visualiser: the Khronos OpenXR loader (finds the Quest's runtime).
    implementation("org.khronos.openxr:openxr_loader_for_android:1.1.65")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
