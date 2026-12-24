import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.apache.commons:commons-compress:1.27.1") }
}

plugins { id("com.android.application") }

val abi = providers.gradleProperty("abi").orElse("arm64-v8a").get()
require(abi in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
val engineDir = layout.buildDirectory.dir("generated/engine")
val qaRelease = providers.gradleProperty("qaRelease").orNull == "true"
val nativeOnly = providers.gradleProperty("nativeOnly").orNull == "true"
val alignedAdapter = !nativeOnly && abi in setOf("arm64-v8a", "x86_64")
val hostTests = providers.gradleProperty("hostTests").orNull == "true"
// A developer-built pair of Android PIEs can replace the broad compatibility toolchain.
val mediaTools = providers.gradleProperty("mediaToolsDir").orNull?.let { rootProject.file(it) }
val localSigning = providers.gradleProperty("localSigning").orNull
require(localSigning == null || localSigning == "debug") { "localSigning accepts only debug" }
if (mediaTools != null) require(abi == "arm64-v8a") { "build-media-tools.sh targets arm64-v8a" }
val mediaPrograms = listOfNotNull("libffmpeg.so", "libffprobe.so".takeUnless { nativeOnly })
val siteAssets = layout.buildDirectory.dir("generated/siteAssets")
val runtimeArchives by configurations.creating { isTransitive = false }

android {
    namespace = "org.snapseal.nativeapp"
    compileSdk = 37
    buildFeatures.buildConfig = true
    defaultConfig {
        applicationId = "org.snapseal.nativeapp"
        manifestPlaceholders["appLabel"] = "SnapSeal"
        manifestPlaceholders["testTargetId"] = "org.snapseal.nativeapp.qa"
        minSdk = 29
        targetSdk = 36
        buildConfigField("boolean", "LOCAL_CODECS", (mediaTools != null).toString())
        buildConfigField("boolean", "BUNDLED_ADAPTER", (!nativeOnly).toString())
        buildConfigField("boolean", "ALIGNED_ADAPTER", alignedAdapter.toString())
        versionCode = 3
        versionName = "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += abi }
    }
    buildTypes {
        debug {
            // Instrumentation restarts the target process. Keep QA off the user's WebView profile.
            applicationIdSuffix = ".qa"
            manifestPlaceholders["appLabel"] = "SnapSeal QA"
        }
        release {
            if (qaRelease) {
                // Optional R8 smoke check in the same disposable sandbox.
                applicationIdSuffix = ".qa"
                manifestPlaceholders["appLabel"] = "SnapSeal QA"
            }
            if (localSigning == "debug") signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].apply {
        jniLibs.directories.add(engineDir.get().dir("jni").asFile.path)
        assets.directories.add(engineDir.get().dir("assets").asFile.path)
        assets.directories.add(siteAssets.get().asFile.path)
    }
    // Android does not expand manifest placeholders inside res/xml. Overlay
    // every QA launcher intent so it can never open the regular browser.
    sourceSets["debug"].res.directories.add("src/qa/res")
    if (qaRelease) sourceSets["release"].res.directories.add("src/qa/res")
    sourceSets["test"].resources.directories.add("src/androidTest/assets")
    sourceSets["androidTest"].assets.directories.add("catalog")
    sourceSets["androidTest"].kotlin.directories.add("src/sharedTest/kotlin")
    // Optional cross-runtime checks. Exercise the very same parsers against
    // Android's ICU, org.json and XML implementations as well as the JDK.
    if (providers.gradleProperty("deviceUnitTests").orNull == "true") {
        sourceSets["androidTest"].kotlin.directories.add("src/test/kotlin")
    }
    // Explicit opt-in for public HTTPS samples on the build machine.
    if (providers.gradleProperty("publicTests").orNull == "true") {
        sourceSets["test"].kotlin.directories.add("src/publicTest/kotlin")
    }
    if (hostTests) {
        sourceSets["test"].kotlin.directories.add("src/hostTest/kotlin")
        sourceSets["test"].kotlin.directories.add("src/sharedTest/kotlin")
        sourceSets["test"].resources.directories.add("src/hostTest/resources")
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    // UI languages can be switched offline even when installed from a bundle.
    bundle.language.enableSplit = false
    packaging.jniLibs {
        useLegacyPackaging = true
        keepDebugSymbols += "**/*.so"
    }
    androidResources {
        noCompress += listOf("zip", "pyz")
        if (nativeOnly) ignoreAssetsPatterns.addAll(
            listOf("python.txt", "quickjs.txt", "yt-dlp.txt", "yt-dlp-third-party.txt")
        )
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.crypto.tink:tink-android:1.24.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.viewpager:viewpager:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    for (module in listOf("exoplayer", "exoplayer-hls", "exoplayer-dash", "ui", "session")) {
        implementation("androidx.media3:media3-$module:1.7.1")
    }
    if (!nativeOnly || mediaTools == null)
        runtimeArchives("io.github.junkfood02.youtubedl-android:library:0.18.1@aar")
    if (mediaTools == null)
        runtimeArchives("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1@aar")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20251224")
    if (hostTests) {
        testImplementation("org.robolectric:robolectric:4.17")
        testImplementation("androidx.test.ext:junit:1.2.1")
    }
}

// Package only the executables and data for the requested ABI. The AAR Java
// wrappers, their dependency trees and their older extractor are unused.
val extractorVersion = "2026.12.12"
val checksums = mapOf(
    "library" to "579b5fb480892b1abc2b218c2089699d52759cc8d7ba256bf876453f0365faef",
    "ffmpeg" to "0a87ffa6cf912b0fe76c1a99b9107f543ee2f247935fae2c71f0822eb7bc5f49",
    "yt-dlp" to "64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf"
)
fun File.verified(key: String, expected: String = checksums.getValue(key)): File {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { source ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    check(digest.digest().joinToString("") { "%02x".format(it) } == expected) {
        "Unexpected SHA-256 for $key"
    }
    return this
}

// Check the actual program headers, including loadable modules that never
// appear under the APK's lib/ directory. ZIP alignment alone cannot check them.
fun InputStream.verifyAndroidElf(abi: String, name: String, required: Boolean = true): Boolean {
    val raw = readNBytes(64)
    if (raw.size < 4 || raw[0] != 127.toByte() || raw[1] != 69.toByte() ||
        raw[2] != 76.toByte() || raw[3] != 70.toByte()) {
        check(!required) { "Expected an ELF object for $name" }
        return false
    }
    val header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    val machine = if (abi == "arm64-v8a") 183 else 62
    check(raw.size == 64 && raw[4].toInt() == 2 && raw[5].toInt() == 1 &&
        header.getShort(16).toInt() == 3 && header.getShort(18).toInt() == machine) {
        "Expected a 64-bit Android PIE or shared object for $name ($abi)"
    }
    val offset = header.getLong(32)
    val stride = header.getShort(54).toInt()
    val count = header.getShort(56).toInt()
    check(offset in 64L..65536L && stride == 56 && count in 1..256) { "Invalid ELF header in $name" }
    skipNBytes(offset - 64)
    val data = readNBytes(stride * count)
    check(data.size == stride * count) { "Truncated ELF headers in $name" }
    val table = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    var loads = 0
    for (i in 0 until count) {
        val pos = i * stride
        if (table.getInt(pos) != 1) continue
        val alignment = table.getLong(pos + 48)
        val fileOffset = table.getLong(pos + 8)
        val virtualAddress = table.getLong(pos + 16)
        check(alignment >= 16384L && (alignment and (alignment - 1)) == 0L &&
            (virtualAddress - fileOffset) % 16384L == 0L) { "Unaligned 16 KiB LOAD segment in $name" }
        loads++
    }
    check(loads > 0) { "No LOAD segments found in $name" }
    return true
}

val prepareEngine by tasks.registering {
    inputs.files(runtimeArchives)
    inputs.property("abi", abi)
    inputs.property("version", extractorVersion)
    inputs.property("digests", checksums)
    inputs.property("nativeOnly", nativeOnly)
    inputs.property("localCodecs", mediaTools != null)
    val localBin = mediaTools?.resolve(abi)
    if (localBin != null) {
        inputs.file(localBin.resolve("SHA256SUMS"))
        inputs.files(mediaPrograms.map { localBin.resolve(it) })
    }
    outputs.dir(engineDir)
    val cache = gradle.gradleUserHomeDir.resolve("caches/snapseal/yt-dlp-$extractorVersion")
    val offline = gradle.startParameter.isOffline
    doLast {
        val root = engineDir.get().asFile
        root.deleteRecursively()
        val assets = root.resolve("assets").apply { mkdirs() }
        val bin = root.resolve("jni/$abi").apply { mkdirs() }
        if (localBin != null) {
            val sums = localBin.resolve("SHA256SUMS").readLines().associate { row ->
                // GNU coreutils uses a star for binary mode on MSYS2.
                require(row.length > 66 && (row.substring(64, 66) in setOf("  ", " *")))
                row.substring(66) to row.take(64)
            }
            for (name in mediaPrograms) {
                val source = localBin.resolve(name).verified(name, sums.getValue(name))
                source.inputStream().use { it.verifyAndroidElf(abi, name) }
                source.copyTo(bin.resolve(name))
            }
        }
        if (!nativeOnly && !cache.exists()) {
            check(!offline) { "Run once online to download yt-dlp $extractorVersion" }
            cache.parentFile.mkdirs()
            val temp = temporaryDir.resolve("yt-dlp")
            URI("https://github.com/yt-dlp/yt-dlp/releases/download/$extractorVersion/yt-dlp")
                .toURL().openStream().use { src -> temp.outputStream().use { src.copyTo(it) } }
            temp.verified("yt-dlp").copyTo(cache, overwrite = true)
        }
        if (!nativeOnly) cache.verified("yt-dlp").copyTo(assets.resolve("extractor.pyz"))
        // These five libraries (plus their symlinks) are shared dependencies of FFmpeg.
        // In the Kotlin-only build the interpreter and all scripting resources are omitted.
        val support = setOf("libc++_shared", "libandroid-posix-semaphore", "libcrypto", "libandroid-support", "libexpat")
        for (aar in runtimeArchives.files) {
            ZipFile.builder().setFile(aar.verified(aar.name.substringBefore('-'))).get().use { archive ->
                for (entry in archive.entries.asSequence()) {
                    if (!entry.name.startsWith("jni/$abi/") || !entry.name.endsWith(".so")) continue
                    val originalName = entry.name.substringAfterLast('/')
                    val reduced = nativeOnly && originalName == "libpython.zip.so"
                    if (nativeOnly && originalName in setOf("libpython.so", "libqjs.so")) continue
                    val name = if (reduced) "libsupport.zip.so" else originalName
                    val packed = name.endsWith(".zip.so")
                    val file = if (packed) assets.resolve(name.removeSuffix(".so")) else bin.resolve(name)
                    val original = if (packed) temporaryDir.resolve(file.name) else file
                    archive.getInputStream(entry).use { input -> original.outputStream().use { input.copyTo(it) } }
                    if (alignedAdapter && name in setOf("libpython.so", "libqjs.so")) {
                        original.inputStream().use { it.verifyAndroidElf(abi, name) }
                    }
                    if (packed) {
                        ZipFile.builder().setFile(original).get().use { data ->
                            // Preserve runtime files and symbolic links byte for byte. Static linker
                            // archives are build inputs and were already skipped by the installer.
                            fun includeEntry(path: String): Boolean {
                                if (!reduced) return !path.endsWith(".a")
                                return path.substringBeforeLast('/') == "usr/lib" && ".so" in path &&
                                    path.substringAfterLast('/').substringBefore(".so") in support
                            }
                            if (alignedAdapter && name == "libpython.zip.so") {
                                val modules = data.entries.asSequence().filter {
                                    !it.isDirectory && !it.isUnixSymlink && includeEntry(it.name)
                                }.count { item ->
                                    data.getInputStream(item).use { input ->
                                        input.verifyAndroidElf(abi, item.name, required = false)
                                    }
                                }
                                check(modules > 0) { "No adapter libraries for $abi" }
                                logger.lifecycle("Verified $modules adapter ELF modules for 16 KiB ($abi)")
                            }
                            ZipArchiveOutputStream(file).use { target ->
                                data.copyRawEntries(target) { includeEntry(it.name) }
                            }
                            val links = data.entries.asSequence()
                                .filter { it.isUnixSymlink && includeEntry(it.name) }.map { it.name }
                            assets.resolve(file.name + ".links").writeText(links.joinToString("\n"))
                        }
                    }
                }
            }
        }
    }
}
// Preserve the full provenance table for the tests, not in the installed app.
val prepareReferences by tasks.registering {
    val inventory = layout.projectDirectory.file("catalog/sites_catalog.json")
    val asset = siteAssets.map { it.file("site_references.json") }
    inputs.file(inventory)
    outputs.file(asset)
    doLast {
        val rows = JsonSlurper().parse(inventory.asFile, "UTF-8") as List<*>
        val visible = rows.filterIsInstance<Map<*, *>>()
            .filter { it["status"] in setOf("manual", "short", "historical") }
            .map { row -> row.filterKeys { it in setOf("name", "aliases", "status", "notice", "alternative") } }
        check(visible.size == 45)
        asset.get().asFile.writeText(JsonOutput.toJson(visible))
    }
}
tasks.named("preBuild") { dependsOn(prepareEngine, prepareReferences) }
