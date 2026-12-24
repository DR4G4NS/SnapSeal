package org.snapseal.nativeapp

import android.os.SystemClock.elapsedRealtime
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in. Does not click Download. Only aggregate stage times are saved. */
@RunWith(AndroidJUnit4::class)
class ResolutionPerformanceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val report get() = File(ctx.cacheDir, "resolution-times.tsv")

    @Test fun savedChoiceAndWarmPreferenceChanges(): Unit = runBlocking {
        assumeTrue(ctx.packageName == "org.snapseal.nativeapp.qa" && args.getString("rememberTiming") == "true")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.engine.compatibility && ctx.app.queue.items.value.none { it.downloading })
        val prefs = ctx.prefs
        val before = prefs.all
        val output = File(ctx.cacheDir, "remember-times.tsv")
        output.writeText("case\tms\tshort_offer\tformats\tmatched\n")
        try {
            prefs.edit().putBoolean("rememberQuality", true).remove("preferredFormat")
                .remove("audioLanguage").remove("subtitleLanguage").commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                val url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
                suspend fun inspect(engine: Engine, name: String, label: String = ""): Media {
                    check(ctx.unmeteredWifi())
                    val start = elapsedRealtime()
                    val table = engine.inspect(url)
                    val time = elapsedRealtime() - start
                    val choices = table.formats + table.additional
                    val match = if (label.isEmpty()) "-" else if (choices.any { it.label == label }) "1" else "0"
                    output.appendText("$name\t$time\t${if (table.canExpandFormats) 1 else 0}\t${choices.size}\t$match\n")
                    check(choices.isNotEmpty())
                    return table
                }
                val initial = inspect(Engine(ctx), "empty")
                val label = initial.formats.first { !it.audio && it.label.startsWith("720p") }.label
                prefs.edit().putString("preferredFormat", label).commit()
                val engine = Engine(ctx)
                val selected = inspect(engine, "remembered", label)
                check((selected.formats + selected.additional).any { it.label == label })
                check(inspect(engine, "warm", label) === selected)
                if (selected.canExpandFormats) {
                    prefs.edit().putString("preferredFormat", "missing-test-option").commit()
                    val full = inspect(engine, "changed", "missing-test-option")
                    check(!full.canExpandFormats)
                    check(inspect(engine, "full-warm", label) === full)
                }
            }
        } finally {
            val edit = prefs.edit()
            for (key in listOf("rememberQuality", "preferredFormat", "audioLanguage", "subtitleLanguage")) {
                when (val value = before[key]) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    else -> edit.remove(key)
                }
            }
            check(edit.commit())
        }
    }

    @Test fun publicFormatsAndStartup(): Unit = runBlocking {
        assumeTrue(args.getString("measureResolution") == "true")
        val engine = Engine(ctx)
        assumeTrue(engine.compatibility)
        report.writeText("run\tstage\tms\n")
        ActivityScenario.launch(MainActivity::class.java).use {
            val surface = args.getString("resolutionSurface") ?: "watch"
            val url = when (surface) {
                "watch" -> "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
                "shorts", "music" -> {
                    require(ctx.packageName == "org.snapseal.nativeapp.qa" && ctx.unmeteredWifi())
                    // Only inspect formats from the two fixed public fixture links.
                    require(args.getString("resolutionBytes") != "true")
                    val source = if (surface == "music") "YouTube Music" else "YouTube Shorts"
                    InstrumentationRegistry.getInstrumentation().context.assets.open("public_media.json")
                        .bufferedReader().use { reader ->
                            org.json.JSONArray(reader.readText()).items().single { it.text("name") == source }.text("url")
                        }
                }
                else -> error("Unknown fixture")
            }
            val repetitions = if (args.getString("startupOnly") == "true") 0 else
                args.getString("resolutionRuns")?.toIntOrNull()?.coerceIn(1, 5) ?: 1
            repeat(repetitions) { run ->
                val series = args.getString("comparePreparation") == "true"
                if (series) require(ctx.packageName == "org.snapseal.nativeapp.qa" && ctx.unmeteredWifi() &&
                    ctx.app.queue.items.value.none { it.downloading })
                val reversed = args.getString("reversePreparation") == "true"
                val early = !series || ((run % 4 in 1..2) != reversed)
                val client = Engine(ctx, basicInspection = args.getString("basicInspection") != "false",
                    prepareAdapter = early)
                if (series) report.appendText("$run\tprepare\t${if (early) 1 else 0}\n")
                client.timings = { name, time -> report.appendText("$run\t$name\t$time\n") }
                val before = elapsedRealtime()
                val media = client.inspectWithPreview(url, 0) {
                    report.appendText("$run\testimates\t${elapsedRealtime() - before}\n")
                }
                check(media.formats.isNotEmpty() && media.clip.url == url)
                if (media.canExpandFormats) {
                    check((media.formats + media.additional).all { media.nativePlan(it, client.canConvert) != null })
                }
                val end = elapsedRealtime()
                report.appendText("$run\ttotal\t${end - before}\n")
                val summary = File(ctx.cacheDir, "resolution-options.tsv")
                if (run == 0) summary.writeText("run\tmode\tformats\tmore\tvideo\taudio\ttext\ttracks\tparts\tsources\tmax\tvariants\tcombined\thls\tdirect\tsplit\n")
                val plans = (media.formats + media.additional).filter { it.conversion.isEmpty() && !it.mp3 }
                    .mapNotNull { media.nativePlan(it, client.canConvert) }
                val video = plans.filter { it.primary.video }
                val fields = listOf(run, if (media.canExpandFormats) "light" else "normal", media.formats.size,
                    media.additional.size, video.size, plans.size - video.size, media.subtitles.size,
                    media.tracks.size, media.parts.size, media.nativeStreams.size,
                    video.maxOfOrNull { it.primary.height } ?: 0,
                    video.map { it.primary.height }.distinct().sorted().joinToString(","),
                    video.count { it.primary.audio }, video.count { it.primary.hls }, video.count { it.primary.direct },
                    video.count { it.split })
                summary.appendText(fields.joinToString("\t") + "\n")
                val repeat = client.inspect(url)
                report.appendText("$run\tcached\t${elapsedRealtime() - end}\n")
                check(repeat.formats == media.formats)
                val alias = when (surface) {
                    "music" -> "$url&feature=shared"
                    "shorts" -> "$url?feature=shared"
                    else -> "https://youtu.be/aqz-KE-bpKQ?feature=shared"
                }
                val share = elapsedRealtime()
                val shared = client.inspect(alias)
                report.appendText("$run\tshared\t${elapsedRealtime() - share}\n")
                check(shared.clip.url == alias && shared.formats == media.formats)
                check(shared.nativeStreams === media.nativeStreams)
                if (args.getString("resolutionBytes") == "true") {
                    require(repetitions == 1 && ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
                    val probe = File(ctx.cacheDir, "resolution-probe.tsv")
                    probe.writeText("mode\tresult\tkind\tsignature\tbytes\n")
                    val data = try {
                        kotlinx.coroutines.withTimeout(70_000) { SampleBytes(ctx, client).probe(url, media) }
                    } catch (e: NativeHttpError) { "http-${e.status}" }
                    probe.appendText("${if (media.canExpandFormats) "light" else "normal"}\t$data\n")
                    check(data.split('\t').size == 4 && data.substringAfterLast('\t').toLong() >= 16_384L)
                }
            }
            if (args.getString("compareStartup") == "true") compare()
        }
    }

    /** Compare only the same bundled program's local version command, without network. */
    private suspend fun compare() = ctx.inScratch { dir ->
        val root = File(ctx.noBackupFilesDir, "runtime-0181")
        val bin = ctx.applicationInfo.nativeLibraryDir
        val python = File(root, "python/usr")
        val archive = dir.resolve("app.pyz")
        ctx.assets.open("extractor.pyz").use { source ->
            archive.outputStream().use { source.copyTo(it) }
        }
        val unpacked = dir.resolve("modules").apply { check(mkdirs()) }
        val start = elapsedRealtime()
        val zipFile = dir.resolve("payload.zip")
        archive.inputStream().buffered().use { input ->
            val header = "#!/usr/bin/env python3\n".toByteArray()
            check(header.all { input.read() == it.toInt() })
            zipFile.outputStream().use { input.copyTo(it) }
        }
        ZipFile(zipFile).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                val file = unpacked.resolve(entry.name)
                check(file.canonicalPath.startsWith(unpacked.canonicalPath + "/"))
                file.parentFile!!.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        }
        report.appendText("0\tunpack\t${elapsedRealtime() - start}\n")
        var version = ""
        for (run in 0..3) for (archived in if (run % 2 == 0) listOf(true, false) else listOf(false, true)) {
            val mode = if (archived) "archive" else "modules"
            val options = if (archived) listOf("-B", archive.path) else listOf(unpacked.path)
            val cmd = listOf("$bin/libpython.so") + options + listOf("--ignore-config", "--no-cache-dir", "--version")
            val builder = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
            builder.environment().apply {
                put("PYTHONHOME", python.path)
                put("HOME", dir.path)
                put("TMPDIR", dir.path)
                put("LD_LIBRARY_PATH", "$python/lib:$bin")
                put("PATH", "$bin:" + System.getenv("PATH"))
                put("PYTHONIOENCODING", "utf-8")
            }
            val before = elapsedRealtime()
            val process = builder.start()
            try {
                val line = process.inputStream.bufferedReader().use { it.readText() }.trim()
                check(process.waitFor() == 0 && line.length in 1..40)
                if (version.isEmpty()) version = line else check(version == line)
                report.appendText("$run\t$mode\t${elapsedRealtime() - before}\n")
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
    }
}
