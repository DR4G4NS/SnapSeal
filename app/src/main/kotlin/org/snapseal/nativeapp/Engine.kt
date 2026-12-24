package org.snapseal.nativeapp

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** One progress snapshot from a native transfer or the optional compatibility adapter. */
data class TransferProgress(
    val percent: Int, val downloadedBytes: Long, val totalBytes: Long,
    val estimated: Boolean, val bytesPerSecond: Long, val finishing: Boolean,
    // A partially received HLS/DASH segment is discarded on cancellation.
    // The live counter may therefore exceed the last verified checkpoint.
    val savedBytes: Long = downloadedBytes, val savedPercent: Int = percent,
    val reusedBytes: Long = 0
) {
    internal fun stopped() = copy(percent = savedPercent, downloadedBytes = savedBytes,
        bytesPerSecond = 0, finishing = false)

    companion object {
        const val TEMPLATE = "download:snap:%(progress._percent_str)s|%(progress.downloaded_bytes)s|" +
            "%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.status)s"

        internal fun parse(line: String): TransferProgress? {
            if (!line.startsWith("snap:")) return null
            val parts = line.removePrefix("snap:").split('|', limit = 6)
            if (parts.size != 6) return null
            fun number(index: Int) = parts[index].trim().toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0L
            val downloaded = number(1)
            val actual = number(2)
            val length = if (actual > 0) actual else number(3)
            val finishing = parts[5].trim() == "finished"
            val percent = parts[0].substringBefore('%').trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: when {
                    finishing -> 100.0
                    length > 0 -> 100.0 * downloaded / length
                    else -> null
                }
            return TransferProgress(percent?.toInt()?.coerceIn(0, 99) ?: -1, downloaded, length,
                actual == 0L && length > 0, if (finishing) 0L else number(4), finishing)
        }
    }
}

internal fun youtubeRequest(target: String): Boolean {
    if (Regex("""^ytsearch\d{0,4}:""").containsMatchIn(target)) return true
    val host = runCatching { java.net.URI(target).host?.lowercase() }.getOrNull() ?: return false
    return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com") ||
        host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
}

internal fun supportsAdapter(pageBytes: Long, bundled: Boolean, aligned: Boolean) =
    bundled && (pageBytes == 4096L || pageBytes == 16384L && aligned)

class Engine(
    private val app: Context, private val nativeOnly: Boolean = false,
    internal val basicInspection: Boolean = true, private val prepareAdapter: Boolean = true
) {
    /** Optional diagnostic sink. Only fixed stage names and elapsed times, never user data. */
    internal var timings: ((String, Long) -> Unit)? = null

    private inline fun <T> timed(stage: String, block: () -> T): T {
        val report = timings ?: return block()
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            report(stage, (System.nanoTime() - start) / 1_000_000)
        }
    }

    private val shorts = ShortsPages()
    private val musicSearch = MusicSearch()
    private val discovery = NativeSearch()
    private val offers = NativeOffers()
    internal val bandwidth = NativeBandwidth(app.prefs.getInt("limitKiB", 0))
    private val policyRevision = java.util.concurrent.atomic.AtomicLong()
    internal val mediaRevision: Long get() = policyRevision.get()
    // SharedPreferences retains listeners weakly. Keep this one for the life of this engine.
    private val policyListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key == "limitKiB") bandwidth.setLimit(prefs.getInt("limitKiB", 0))
        if (key == null || key in setOf("compatibility", "youtubeRestricted", "videoLanguage", "uiLanguage")) {
            policyRevision.incrementAndGet()
            offers.clear()
        }
    }
    init { app.prefs.registerOnSharedPreferenceChangeListener(policyListener) }
    private val requests = NativeRequests()
    private val bin = File(app.applicationInfo.nativeLibraryDir)
    private val root = File(app.noBackupFilesDir, "runtime-0181")
    private val python = File(root, "python/usr")
    private val support = File(root, "support/usr")
    private val ffmpeg = File(root, "ffmpeg/usr")
    private val adapterModules = File(root, "adapter-2026.12.12")
    private val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
    val canConvert = BuildConfig.LOCAL_CODECS || pageSize == 4096L
    val hasCompatibility = supportsAdapter(pageSize, BuildConfig.BUNDLED_ADAPTER, BuildConfig.ALIGNED_ADAPTER)
    internal val compatibility get() = !nativeOnly && hasCompatibility && app.prefs.getBoolean("compatibility", true)

    // Extract only on first use. Failed installs never become the live runtime.
    private fun unpack(name: String) {
        val dest = File(root, name)
        if (dest.isDirectory) return
        val stage = File(root, "install-$name")
        stage.deleteRecursively()
        check(stage.mkdirs())
        val asset = "lib$name.zip"
        val links = app.assets.open("$asset.links").bufferedReader().use { it.readLines().toSet() }
        val base = stage.canonicalPath + "/"
        ZipInputStream(app.assets.open(asset).buffered(65536)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || entry.name.endsWith(".a")) continue
                val output = File(stage, entry.name)
                check(output.canonicalPath.startsWith(base))
                output.parentFile!!.mkdirs()
                if (entry.name in links) {
                    val target = zip.readBytes().decodeToString()
                    check(File(output.parentFile, target).canonicalPath.startsWith(base))
                    Os.symlink(target, output.path)
                } else {
                    output.outputStream().use { zip.copyTo(it, 65536) }
                }
            }
        }
        check(stage.renameTo(dest))
    }

    private fun install(convert: Boolean, adapter: Boolean = false) = synchronized(installLock) {
        root.mkdirs()
        val legacyTools = convert && canConvert && !BuildConfig.LOCAL_CODECS
        if (adapter || legacyTools && hasCompatibility) unpack("python")
        if (legacyTools) {
            if (!hasCompatibility) unpack("support")
            unpack("ffmpeg")
        }
        if (adapter) AdapterModules.install(adapterModules) { app.assets.open("extractor.pyz") }
    }

    private fun adapterBuilder(command: List<String>, output: File? = null): ProcessBuilder {
        val builder = ProcessBuilder(command).directory(output ?: app.cacheDir)
        builder.environment().apply {
            put("PYTHONHOME", python.path)
            put("PYTHONPYCACHEPREFIX", File(app.codeCacheDir, "adapter-modules").path)
            put("HOME", root.path)
            put("TMPDIR", app.cacheDir.path)
            put("SSL_CERT_FILE", "$python/etc/tls/cert.pem")
            put("LD_LIBRARY_PATH", if (BuildConfig.LOCAL_CODECS || !canConvert) "$python/lib:$bin" else "$python/lib:$ffmpeg/lib:$bin")
            put("PATH", "$bin:" + System.getenv("PATH"))
            put("PYTHONIOENCODING", "utf-8")
        }
        return builder
    }

    private val runtimeGate = kotlinx.coroutines.sync.Mutex()
    @Volatile private var adapterVerified = false

    /** A 16 KiB-aligned ELF can still contain a runtime 4 KiB assumption.
     * Check both tools once on first use, before passing them any link.
     * These local commands produce exactly one short line each. */
    internal suspend fun verifyAdapter(): Unit = withContext(Dispatchers.IO) {
        check(compatibility) { UNSUPPORTED }
        runtimeGate.withLock {
            if (adapterVerified) return@withLock
            install(false, adapter = true)
            suspend fun verify(command: List<String>, expected: String) {
                ensureActive()
                val process = adapterBuilder(command).redirectErrorStream(true).start()
                try {
                    val complete = runInterruptible { process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) }
                    check(complete && process.exitValue() == 0) { UNSUPPORTED }
                    val answer = process.inputStream.bufferedReader().use { it.readLine() }
                    check(answer == expected) { UNSUPPORTED }
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                    runCatching { process.inputStream.close() }
                    runCatching { process.outputStream.close() }
                }
            }
            verify(listOf("$bin/libpython.so", "-s", adapterModules.path,
                "--ignore-config", "--no-cache-dir", "--version"), adapterModules.name.removePrefix("adapter-"))
            verify(listOf("$bin/libqjs.so", "-e", "print('SnapSeal')"), "SnapSeal")
            adapterVerified = true
        }
    }

    private suspend fun execute(
        target: String,
        args: List<String>,
        output: File? = null,
        input: AdapterInput? = null,
        policy: String? = null,
        progress: (TransferProgress) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        if (policy != null) checkPolicy(policy)
        check(compatibility) { UNSUPPORTED }
        timed("runtime") {
            if (pageSize == 16384L) verifyAdapter()
            install(output != null, adapter = true)
        }
        ensureActive()
        val command = mutableListOf(
            "$bin/libpython.so", "-s", adapterModules.path,
            "--ignore-config", "--no-cache-dir", "--no-warnings", "--no-color",
            "--socket-timeout", "16", "--retries", "2", "--extractor-retries", "1",
            "--js-runtimes", "quickjs:$bin/libqjs.so"
        )
        if (canConvert && output != null) command.addAll(listOf("--ffmpeg-location", "$bin/libffmpeg.so"))
        val restrict = app.prefs.getBoolean("youtubeRestricted", false)
        if (restrict && youtubeRequest(target))
            command += listOf("--add-headers", "YouTube-Restrict:Strict")
        val lang = discoveryLanguage(app.prefs.getString("videoLanguage", null))
        if (lang != null && "--extractor-args" !in args)
            command.addAll(listOf("--extractor-args", "youtube:lang=$lang"))
        command.addAll(args)
        val trace = timings?.takeIf { output == null && "-J" in args }
        if (trace != null) command.add("--no-quiet")
        if (input == null) command.addAll(listOf("--", target))
        else {
            check(output == null && "-J" in args && "--no-js-runtimes" in args && singleProgressivePage(target, 0))
            command.addAll(listOf("--batch-file", "-"))
        }
        val builder = adapterBuilder(command, output)
        ensureActive()
        if (policy != null) checkPolicy(policy)
        val start = System.nanoTime()
        val process = builder.start()
        try {
            if (input != null) {
                trace?.invoke("adapter-started", (System.nanoTime() - start) / 1_000_000)
                input.submit(target, process.outputStream) {
                    compatibility && currentPolicy() == policy
                }
                trace?.invoke("adapter-input", (System.nanoTime() - start) / 1_000_000)
            }
            val errors = async {
                process.errorStream.readAdapterMessages(stderr = true, progress = if (output != null) progress else null)
            }
            val result = async {
                if (output == null) process.inputStream.readAdapterJson(trace, start)
                else process.inputStream.readAdapterMessages(stderr = false, progress = progress)
            }
            runInterruptible { process.waitFor() }
            val error = errors.await()
            if (process.exitValue() != 0) {
                throw adapterFailure(error)
            }
            result.await()
        } finally {
            if (process.isAlive) process.destroyForcibly()
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.outputStream.close() }
        }
    }

    /** Bounded, already-parsed shelf for the current unfiltered result set. No I/O. */
    internal fun shortsShelf(query: String, filters: QueryFilters): List<Clip> {
        if (query.isBlank() || filters != QueryFilters(Category.ALL)) return emptyList()
        val language = discoveryLanguage(app.prefs.getString("videoLanguage", null))
            ?: discoveryLanguage(app.uiLanguage) ?: "es"
        return discovery.shorts(query, QueryFilters(Category.SHORTS), language,
            app.prefs.getBoolean("youtubeRestricted", false))
    }

    suspend fun search(
        query: String, filters: QueryFilters = QueryFilters(), page: Int = 0, count: Int = 15
    ): List<Clip> {
        if (filters.category == Category.SHORTS) {
            val language = discoveryLanguage(app.prefs.getString("videoLanguage", null))
                ?: discoveryLanguage(app.uiLanguage) ?: "es"
            val restricted = app.prefs.getBoolean("youtubeRestricted", false)
            val visible = if (page == 0) discovery.shorts(query, filters, language, restricted) else emptyList()
            return shorts.load(query, filters, page, language, restricted, visible)
        }
        val size = count.coerceIn(1, if (filters.provider == SearchProvider.SOUNDCLOUD) 8 else 50)
        if (filters.provider == SearchProvider.SOUNDCLOUD) {
            NativeMusic.search(query, page, size)?.let { return it }
        }
        val songs = filters.category == Category.MUSIC && filters.provider == SearchProvider.YOUTUBE
        if (songs) {
            val language = discoveryLanguage(app.prefs.getString("videoLanguage", null))
                ?: discoveryLanguage(app.uiLanguage) ?: "es"
            val rich = try {
                musicSearch.load(query, page.coerceIn(0, 99), size, language, app.prefs.getBoolean("youtubeRestricted", false))
            } catch (_: org.json.JSONException) { null }
            if (rich != null) return rich
        }
        if (filters.provider == SearchProvider.YOUTUBE && !songs) {
            val language = discoveryLanguage(app.prefs.getString("videoLanguage", null))
                ?: discoveryLanguage(app.uiLanguage) ?: "es"
            val results = try {
                discovery.load(query, filters, page, size, language, app.prefs.getBoolean("youtubeRestricted", false))
            } catch (_: org.json.JSONException) { null }
            if (results != null && (results.isNotEmpty() || filters.duration in 1..3 || page > 0 || !compatibility)) return results
        }
        val from = page.coerceIn(0, 99) * size + 1
        val options = listOf("-J", "--flat-playlist", "--skip-download", "--playlist-start",
            from.toString(), "--playlist-end", (from + size - 1).toString())
        val target = when {
            filters.provider == SearchProvider.SOUNDCLOUD -> "scsearch${from + size - 1}:${query.take(240)}"
            filters == QueryFilters() -> "ytsearch${from + size - 1}:${query.take(240)}"
            else -> filters.url(query)
        }
        val result = withTimeoutOrNull(50000) {
            execute(target, options)
        } ?: error("La búsqueda tardó demasiado. Inténtalo de nuevo.")
        return withContext(Dispatchers.Default) {
            val clips = Metadata.results(JSONObject(result))
            if (songs) clips.map(::songCoverFallback) else clips
        }
    }

    suspend fun collection(url: String, from: Int = 1, count: Int = 50): CollectionPage {
        require(linkIn(url) == url)
        if (youtubeRequest(url)) {
            val language = discoveryLanguage(app.prefs.getString("videoLanguage", null))
                ?: discoveryLanguage(app.uiLanguage) ?: "es"
            NativeChannel.collection(url, from, count, language, app.prefs.getBoolean("youtubeRestricted", false))
                ?.let { return it }
        } else if (NativeMusic.supports(url)) {
            NativeMusic.collection(url, from, count)?.let { return it }
        }
        val raw = withTimeoutOrNull(65000) {
            execute(url, listOf("-J", "--flat-playlist", "--yes-playlist", "--skip-download",
                "--playlist-start", from.toString(), "--playlist-end",
                (from + count.coerceIn(1, 250) - 1).toString()))
        } ?: error("La lista tardó demasiado. Vuelve a intentarlo.")
        return withContext(Dispatchers.Default) {
            val doc = JSONObject(raw)
            val entries = Metadata.results(doc)
            val title = doc.text("title").ifBlank { "Lista de reproducción" }
            val cover = doc.optJSONArray("thumbnails").items().lastOrNull()?.text("url").orEmpty()
            CollectionPage(title, doc.text("channel").ifBlank { doc.text("uploader") },
                doc.text("description").take(3000), linkIn(cover).orEmpty(), entries,
                doc.optInt("playlist_count"), doc.optJSONArray("entries")?.length() ?: entries.size)
        }
    }

    internal fun commentLanguage(): String = discoveryLanguage(app.prefs.getString("videoLanguage", null))
        ?: discoveryLanguage(app.uiLanguage) ?: "es"

    suspend fun comments(url: String, newest: Boolean, count: Int = 40): List<Comment> {
        require(linkIn(url) == url && youtubeRequest(url))
        val limit = count.coerceIn(40, 200)
        val language = commentLanguage()
        NativeComment.comments(url, newest, limit, language, app.prefs.getBoolean("youtubeRestricted", false))
            ?.let { return it }
        val parents = limit * 3 / 4
        val replies = limit - parents
        val order = if (newest) "new" else "top"
        val raw = withTimeoutOrNull(65000) {
            execute(url, listOf("-J", "--flat-playlist", "--no-playlist", "--playlist-end", "1",
                "--skip-download", "--write-comments", "--extractor-args",
                "youtube:max_comments=$limit,$parents,$replies,4;comment_sort=$order"))
        } ?: error("No se pudieron cargar los comentarios a tiempo.")
        return withContext(Dispatchers.Default) {
            parseComments(JSONObject(raw)).take(limit)
        }
    }

    /** Native public resolution always runs first. Protocol access restrictions are terminal. */
    private suspend fun resolveNative(
        url: String, index: Int, key: String = "", inspection: PageMedia.Inspection? = null,
        onPreview: ((YouTubePreview) -> Unit)? = null
    ): Media? {
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        return try {
            timed("native") {
                withTimeoutOrNull(35000) {
                    NativeResolver(canConvert, restricted, onPreview, inspection = inspection).extract(url, index, key)
                        ?: xPermalink(url)?.takeIf { !it.photo && key in setOf("", "native-social") }?.let { post ->
                            timed("x-public") { XPublicReader.resolve(app, post, index, timings) }
                                ?.resolve(canConvert, restricted)?.requestedAt(url)
                        }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (restricted: ProtectedMedia) {
            throw restricted
        } catch (request: NativeHttpError) {
            if (request.refused || !compatibility) throw request
            null
        } catch (failure: IOException) {
            if (!compatibility || failure is NativeLimit) throw failure
            null
        } catch (empty: IllegalStateException) {
            if (!compatibility || empty.message !in setOf(MediaDefect.PAGE.message, NO_FORMATS,
                    NO_PUBLIC_FORMATS)) throw empty
            null
        } catch (invalid: org.json.JSONException) {
            if (!compatibility) throw invalid
            null
        }
    }

    private fun currentPolicy(restricted: Boolean = app.prefs.getBoolean("youtubeRestricted", false)) =
        "${policyRevision.get()}|$restricted|$compatibility|${app.prefs.getString("videoLanguage", "")}|${app.uiLanguage}"

    private fun checkPolicy(expected: String) {
        check(currentPolicy() == expected) { "Los ajustes han cambiado. Vuelve a intentarlo." }
    }

    internal fun retainInspection(url: String): java.io.Closeable? {
        val address = inspectionAddress(url)
        val policy = currentPolicy()
        return requests.retain(address, inspectionIndex(address, 0), policy)
    }

    suspend fun inspect(url: String, itemIndex: Int = 0): Media = inspectWithPreview(url, itemIndex, null)

    /** Ordinary public X permalinks are still the queue identity. Reuse the media the
     * attached player actually identified, without passing WebView state to HTTP. */
    internal suspend fun inspectVisibleVideo(video: XVisibleVideo): Media =
        inspectVisiblePost(XVisiblePost.single(video))

    internal suspend fun inspectVisiblePost(
        post: XVisiblePost,
        reload: suspend (String, Int) -> Media = { url, index -> resolve(url, index, null) }
    ): Media {
        val url = post.post.url
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        val policy = currentPolicy(restricted)
        offers.recentVisible(post, restricted, policy)?.let { media ->
            timings?.invoke("x-reused", 0L)
            checkPolicy(policy)
            return media
        }
        val visible = try {
            post.resolve(canConvert, restricted)
        } catch (e: IOException) {
            if (e is NativeLimit || e is NativeHttpError && e.refused) throw e
            null
        }
        // A failed expansion may follow a player replacement at the very same
        // permalink. A lookup by URL alone could return the previous player's
        // offer. Reload the public selection without joining that request.
        checkPolicy(policy)
        val ready = visible ?: reload(url, post.post.slot)
        checkPolicy(policy)
        offers.remember(ready, restricted, policy, visible = if (visible == null) null else post)
        return ready
    }

    internal suspend fun inspectVisibleHtml(player: VisibleHtml): Media {
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        val policy = currentPolicy(restricted)
        val ready = withTimeoutOrNull(35_000) {
            withContext(Dispatchers.IO) {
                NativeResolver(canConvert, restricted).declaredPage(player.page, player.files)
            }
        } ?: error(NO_PUBLIC_FORMATS)
        checkPolicy(policy)
        offers.remember(ready, restricted, policy)
        return ready
    }

    internal suspend fun inspectWithPreview(
        url: String, itemIndex: Int, preview: ((YouTubePreview) -> Unit)?
    ): Media {
        require(linkIn(url) == url && itemIndex >= 0)
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        val policy = currentPolicy(restricted)
        val address = inspectionAddress(url)
        val index = inspectionIndex(address, itemIndex)
        val previewIfCurrent = preview?.let { show ->
            { value: YouTubePreview -> if (currentPolicy() == policy) show(value) }
        }
        val resolved = requests.load(address, index, policy, previewIfCurrent) { report ->
            checkPolicy(policy)
            offers.recent(address, index, restricted, policy) ?: resolve(address, index, report, policy = policy).also {
                checkPolicy(policy)
                offers.remember(it, restricted, policy)
            }
        }
        checkPolicy(policy)
        // Preferences may have changed while another subscriber loaded the
        // same table. Never discard a confirmed selection from the queue.
        if (resolved.canExpandFormats && !qualityPreferences().accepts(resolved))
            return inspectMore(url, itemIndex)
        return if (address == url) resolved else resolved.requestedAt(url)
    }

    /** User opened the full selector. A separate request is cancellable and
     * cannot steal the primary offer from a confirmation already in flight. */
    internal suspend fun inspectMore(url: String, itemIndex: Int): Media {
        require(singleProgressivePage(url, itemIndex))
        val address = inspectionAddress(url)
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        val policy = currentPolicy(restricted)
        val result = requests.load(address, itemIndex, "$policy|more") {
            val recent = offers.recent(address, itemIndex, restricted, policy)
            recent?.takeUnless { it.canExpandFormats } ?: (if (recent != null && compatibility) {
                // The same short-lived policy already validated this public
                // page. Expanding it should not read the watch page twice.
                inspectSource(address, itemIndex, policy = policy)
            } else resolve(address, itemIndex, null, allowBasic = false, policy = policy)).also {
                checkPolicy(policy)
                offers.remember(it, restricted, policy)
            }
        }
        checkPolicy(policy)
        return result.requestedAt(url)
    }

    private fun qualityPreferences() = with(app.prefs) {
        val preferred = if (getBoolean("rememberQuality", false)) getString("preferredFormat", "") else ""
        YouTubeFormatPreferences(preferred.orEmpty(), getString("audioLanguage", "").orEmpty(),
            getString("subtitleLanguage", "").orEmpty())
    }

    private suspend fun resolve(
        url: String, itemIndex: Int, preview: ((YouTubePreview) -> Unit)?, allowBasic: Boolean = basicInspection,
        policy: String = currentPolicy()
    ): Media {
        checkPolicy(policy)
        if (!allowBasic || !canConvert || !compatibility || !prepareAdapter ||
            !singleProgressivePage(url, itemIndex) || !qualityPreferences().allowBasic ||
            !url.startsWith("https://") || youtubeHttps(url) == null || linkIn(url) != url)
            return resolvePage(url, itemIndex, preview, allowBasic, policy, null)

        return preparing(url, itemIndex, policy) { ready ->
            resolvePage(url, itemIndex, preview, allowBasic, policy, ready)
        }
    }

    private suspend fun preparing(
        url: String, itemIndex: Int, policy: String, inspect: suspend (PreparedAdapter?) -> Media
    ): Media = PreparedAdapter.during(start = { input ->
            // Never extract the optional component or run its first-use checks
            // speculatively. The regular fallback handles those when needed.
            if (!adapterModules.isDirectory || !python.isDirectory ||
                pageSize == 16384L && !adapterVerified) null
            else execute(url, inspectionArgs(url, itemIndex, basic = true), input = input, policy = policy)
        }, inspect)

    private suspend fun resolvePage(
        url: String, itemIndex: Int, preview: ((YouTubePreview) -> Unit)?, allowBasic: Boolean,
        policy: String, prepared: PreparedAdapter?
    ): Media {
        var players: PublicPlayers? = null
        var announced: YouTubePreview? = null
        val inspection = if (itemIndex == 0 && compatibility) PageMedia.Inspection(url) else null
        val media = try {
            resolveNative(url, itemIndex, inspection = inspection) { value ->
                announced = value
                preview?.invoke(value)
            }
        } catch (available: PublicPlayers) {
            if (!compatibility) throw available
            players = available
            null
        }
        checkPolicy(policy)
        if (media != null) {
            val partial = youtubeRequest(url) && !media.clip.live &&
                media.formats.none { it.audio && !it.mp3 && it.conversion.isEmpty() }
            if (!partial) return media
            val restricted = app.prefs.getBoolean("youtubeRestricted", false)
            if (!compatibility) return timed("progressive") { media.checkedNativePage(restricted) }
            if (allowBasic && singleProgressivePage(url, itemIndex) &&
                qualityPreferences().accepts(media) && media.coversPublicChoices(announced)) {
                val verified = try {
                    timed("progressive") { media.readyProgressive(canConvert, true, restricted) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (e.stopFormatLookup || e is NativeLimit) throw e
                    null
                } catch (e: IllegalStateException) {
                    if (e.message != MediaDefect.PAGE.message) throw e
                    null
                }
                if (verified != null) return verified
            }
        }
        check(compatibility) { UNSUPPORTED }
        try {
            if (allowBasic && canConvert && singleProgressivePage(url, itemIndex) && qualityPreferences().allowBasic) {
                val quick = try {
                    inspectSource(url, itemIndex, basic = true, prepared = prepared, policy = policy)
                } catch (empty: IllegalStateException) {
                    if (empty is CancellationException || empty.message != NO_FORMATS) throw empty
                    null
                }
                quick?.publicWatchOffer(canConvert)?.takeIf { qualityPreferences().accepts(it) }?.let { return it }
            }
            return inspectSource(url, itemIndex, policy = policy)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: IllegalStateException) {
            if (players != null || e.stopFormatLookup) throw e.withOfficialPlayer(players)
            val uri = java.net.URI(url)
            val thread = ThreadMedia.belongsToSite(uri)
            if (thread && !ThreadMedia.isPost(uri) || !thread && NativeProviders.skipGeneric(uri)) throw e
            if ((itemIndex > 0 && !thread) || e.message !in setOf(UNSUPPORTED, NO_FORMATS, NOT_FOUND,
                NO_PUBLIC_FORMATS)) throw e
            val public = try {
                if (thread || inspection == null) PageMedia.sources(url) else inspection.sources(url)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) { null } ?: throw e
            if (thread && public.any { it.position > 0 }) {
                return ThreadMedia.carousel(public, url, itemIndex, canConvert) ?: throw e
            }
            if (itemIndex > 0) throw e
            return inspectPageVideo(url, public.firstOrNull() ?: throw e, policy)
        }
    }

    private suspend fun inspectPageVideo(url: String, candidate: PageSource, policy: String): Media {
        val file = inspectSource(candidate.url, 0, true, policy = policy)
        return file.copy(clip = file.clip.copy(url = url, pageSource = candidate.key,
            title = candidate.title.ifBlank { file.clip.title },
            author = candidate.author.ifBlank { file.clip.author },
            cover = candidate.image.ifBlank { file.clip.cover }),
            formats = file.formats.map { it.copy(pageSource = candidate.key) },
            additional = file.additional.map { it.copy(pageSource = candidate.key) })
    }

    private fun inspectionArgs(
        url: String, itemIndex: Int, generic: Boolean = false, basic: Boolean = false
    ): List<String> {
        val host = java.net.URI(url).host.lowercase()
        val multi = listOf("instagram.com", "x.com", "twitter.com", "facebook.com", "reddit.com",
            "threads.net", "threads.com", "tiktok.com", "bsky.app", "imgur.com").any {
            host == it || host.endsWith(".$it")
        }
        val range = if (itemIndex > 0) listOf("--playlist-items", itemIndex.toString())
            else listOf("--playlist-end", if (multi) "25" else "1")
        val options = when {
            generic -> listOf("--force-generic-extractor")
            basic && singleProgressivePage(url, itemIndex) -> listOf("--no-js-runtimes")
            else -> emptyList()
        }
        return listOf("-J", "--no-playlist", "--skip-download") + range + options
    }

    private suspend fun inspectSource(
        url: String, itemIndex: Int, generic: Boolean = false, basic: Boolean = false,
        prepared: PreparedAdapter? = null, policy: String = currentPolicy()
    ): Media {
        require(linkIn(url) == url && itemIndex >= 0)
        val result = timed("adapter") {
            withTimeoutOrNull(65000) {
                checkPolicy(policy)
                prepared?.read() ?: execute(url, inspectionArgs(url, itemIndex, generic, basic), policy = policy)
            } ?: error("El sitio tardó demasiado en responder.")
        }
        return withContext(Dispatchers.Default) {
            checkPolicy(policy)
            val data = timed("json") { JSONObject(result) }
            if (app.prefs.getBoolean("youtubeRestricted", false) && youtubeRequest(url)) {
                if (data.optInt("age_limit") >= 18) throw YouTubeAccessDenied(YouTubeRestriction.RESTRICTED)
            }
            if (singleProgressivePage(url, itemIndex) && !data.identifiesPublicVideo(url))
                error(NO_PUBLIC_FORMATS)
            timed("formats") { Metadata.post(data, url, canConvert, itemIndex) }
        }
    }

    /** A pause may outlive a watch offer. Only a concurrent revalidation can
     * be shared. Transfers, selected formats and progress remain separate. */
    internal suspend fun renewWatch(url: String, policy: String = currentPolicy()): Media {
        val address = inspectionAddress(url)
        require(singleProgressivePage(address, 0) && linkIn(address) == address)
        checkPolicy(policy)
        check(compatibility) { NO_FORMATS }
        val renewed = requests.load(address, 0, "$policy|renew") {
            suspend fun retrieve(prepared: PreparedAdapter?): Media {
                val restricted = app.prefs.getBoolean("youtubeRestricted", false)
                checkPolicy(policy)
                timed("access") { NativeYouTube.checkAccess(address, restricted) }
                checkPolicy(policy)
                return inspectSource(address, 0, basic = true, prepared = prepared, policy = policy)
                    .publicWatchOffer(canConvert) ?: error(NO_FORMATS)
            }
            if (prepareAdapter && canConvert && address.startsWith("https://") && youtubeHttps(address) != null)
                preparing(address, 0, policy, ::retrieve)
            else retrieve(null)
        }
        checkPolicy(policy)
        return renewed
    }

    internal fun forgetTransfer(task: String) = offers.forgetTask(task)

    suspend fun save(url: String, format: Format, dir: File, resolveTitle: ((String) -> Unit)? = null,
                     resumeTask: String? = null, progress: (TransferProgress) -> Unit): File {
        require(linkIn(url) == url && !format.queuedPreference)
        dir.mkdirs()
        val legacy = dir.listFiles().orEmpty().any { it.name.startsWith("media.") && it.name.endsWith(".part") }
        val nativeKey = format.pageSource.isNotEmpty()
        val restricted = app.prefs.getBoolean("youtubeRestricted", false)
        val policy = currentPolicy(restricted)
        val claim = offers.claim(inspectionAddress(url), format, restricted, policy, resumeTask)
        val cached = claim?.media
        if (format.pageSource == WATCH_OFFER) {
            require(singleProgressivePage(url, format.playlistIndex))
            check(compatibility && !legacy) { NO_FORMATS }
            val offer = cached ?: renewWatch(url, policy)
            checkPolicy(policy)
            val plan = offer.nativePlan(format, canConvert) ?: error(NO_FORMATS)
            try {
                return transfer(plan, dir, resolveTitle, progress)
            } catch (cancel: CancellationException) {
                if (plan.primary.hls || plan.second?.hls == true) claim?.onPause?.invoke()
                throw cancel
            }
        }
        val useProvider = !nativeKey && compatibility && (youtubeRequest(url) ||
            NativeEmbed.supports(url) || NativeBroadcast.supports(url))
        if (cached == null && (legacy && compatibility || useProvider) && NativeYouTube.supports(url))
            NativeYouTube.checkAccess(url, restricted)
        if (!legacy || !compatibility) {
            val media = cached ?: if (useProvider) null else resolveNative(url, format.playlistIndex, format.pageSource)
            if (media?.clip?.live == true) error("Las emisiones en directo no se pueden descargar.")
            val requested = media?.nativePlan(format, canConvert)
            if (requested != null) {
                try {
                    return transfer(requested, dir, resolveTitle, progress)
                } catch (cancel: CancellationException) {
                    if (nativeKey && (requested.primary.hls || requested.second?.hls == true))
                        claim?.onPause?.invoke()
                    throw cancel
                }
            }
            if (nativeKey && format.pageSource.startsWith("native-")) error(NO_FORMATS)
            if (Spotlight.id(url) != null) return saveSpotlight(url, format, dir, resolveTitle, progress)
            if (!nativeKey && compatibility) {
                // Even when the public HTML lacks a URL and the optional adapter supplies the
                // stream table, SnapSeal owns the HTTP/HLS transfer and local mux whenever possible.
                val exposed = cached ?: inspectSource(url, format.playlistIndex, policy = policy)
                if (exposed.clip.live) error("Las emisiones en directo no se pueden descargar.")
                exposed.nativePlan(format, canConvert)?.let { return transfer(it, dir, resolveTitle, progress) }
            }
        }
        check(compatibility) { NO_FORMATS }
        val args = mutableListOf(
            "--no-playlist", "--playlist-items",
            if (format.pageSource.isEmpty()) format.playlistIndex.coerceAtLeast(1).toString() else "1",
            "--match-filters", "!is_live", "--newline", "--progress", "--no-simulate",
            "--progress-template", TransferProgress.TEMPLATE, "--progress-delta", "0.3",
            "--continue", "-f", format.selector, "-o", "media.%(ext)s"
        )
        // Read the provider's title from the same job. A hand-edited filename always wins.
        if (resolveTitle != null) args += listOf("--print", "before_dl:snap-title:%(title)j")
        val rate = app.prefs.getInt("limitKiB", 0)
        if (rate > 0) args += listOf("--limit-rate", "${rate}K")
        if (format.mp3 || format.conversion.isNotEmpty()) {
            check(canConvert) { "Esta conversión requiere FFmpeg." }
            val codec = if (format.mp3) "mp3" else format.conversion
            require(codec in setOf("mp3", "m4a", "opus"))
            args += listOf("-x", "--audio-format", codec, "--audio-quality", "${format.bitrate}K")
        }
        if (format.subtitle.isNotEmpty()) {
            require(format.subtitle.matches(Regex("[A-Za-z0-9_-]{1,32}")))
            args += listOf("--sub-langs", format.subtitle, "--sub-format", "vtt", "--embed-subs")
            if (format.autoSubtitle) args += "--write-auto-subs"
        }
        if (canConvert && app.prefs.getBoolean("attachMetadata", false))
            args += "--embed-metadata"
        val target = if (format.pageSource.isBlank()) url else {
            val chosen = PageMedia.sources(url).firstOrNull { it.key == format.pageSource }
                ?: error("El sitio ya no ofrece el archivo seleccionado.")
            args += "--force-generic-extractor"
            chosen.url
        }
        val output = execute(target, args, dir, policy = policy, progress = progress)
        if (resolveTitle != null) resolvedFileTitle(output)?.let(resolveTitle)
        val wanted = if (format.mp3) "mp3" else format.conversion
        val result = dir.listFiles()?.firstOrNull {
            it.isFile && it.length() > 0 && it.name.matches(Regex("media\\.[a-zA-Z0-9]{2,6}")) &&
                it.extension !in listOf("part", "ytdl", "temp", "vtt", "json", "srt") &&
                (wanted.isEmpty() || it.extension == wanted)
        } ?: error("No se pudo finalizar el archivo.")
        return withContext(Dispatchers.IO) { validateDownload(result, format) }
    }

    private suspend fun transfer(
        plan: NativePlan, dir: File, resolveTitle: ((String) -> Unit)?, progress: (TransferProgress) -> Unit
    ): File {
        resolveTitle?.invoke(fileTitle(plan.clip.title))
        val limit = bandwidth.limitKiB
        val fast = limit == 0 && app.getSystemService(android.net.ConnectivityManager::class.java)
            ?.isActiveNetworkMetered == false
        val window = when {
            !fast -> NativeHls.serial
            plan.split -> NativeHls.pair
            else -> NativeHls.client
        }
        val worker = NativeTransfer(limit,
            app.prefs.getBoolean("attachMetadata", false), if (canConvert) ::localFfmpeg else null,
            restricted = app.prefs.getBoolean("youtubeRestricted", false),
            segments = window, parallelTracks = fast)
        return withContext(bandwidth) { worker.save(plan, dir, progress) }
    }

    private suspend fun saveSpotlight(
        page: String, format: Format, dir: File, resolveTitle: ((String) -> Unit)?,
        progress: (TransferProgress) -> Unit
    ): File {
        val source = PageMedia.sources(page).singleOrNull() ?: error(NO_FORMATS)
        check(format.pageSource.isEmpty() || source.key == format.pageSource) { NO_FORMATS }
        val maximum = Regex("""height<=([0-9]+)""").find(format.selector)?.groupValues?.get(1)?.toIntOrNull()
        if (maximum != null && source.height > maximum) error(NO_FORMATS)
        check(!format.audio || canConvert) { NO_FORMATS }
        resolveTitle?.invoke(fileTitle(source.title))
        val movie = withContext(bandwidth) { source.fetchMovie(dir, bandwidth.limitKiB, progress) }
        if (format.audio) {
            val codec = if (format.mp3) "mp3" else format.conversion.ifBlank { "m4a" }
            return convert(movie, dir, codec, format.bitrate, 0L, 0L)
        }
        if (canConvert && app.prefs.getBoolean("attachMetadata", false)) {
            val tagged = localFfmpeg(dir, listOf("-i", movie.path, "-map", "0", "-c", "copy",
                "-metadata", "title=${source.title}"), File(dir, "tagged.mp4"))
            return withContext(Dispatchers.IO) { validateDownload(tagged, format) }
        }
        return movie
    }

    suspend fun convert(input: File, dir: File, codec: String, rate: Int,
                        startMs: Long, endMs: Long, positionMs: ((Long) -> Unit)? = null): File =
        withContext(Dispatchers.IO) {
        check(canConvert && codec in setOf("mp3", "m4a", "opus")) { "Conversión no disponible." }
        val destination = File(dir, "audio.$codec")
        val options = mutableListOf("-ss", (startMs / 1000.0).toString(), "-i", input.path)
        if (endMs > startMs) options += listOf("-t", ((endMs - startMs) / 1000.0).toString())
        val encoder = when (codec) { "mp3" -> "libmp3lame"; "opus" -> "libopus"; else -> "aac" }
        options += listOf("-map", "0:a:0", "-vn", "-c:a", encoder, "-b:a", "${rate.coerceIn(64, 320)}k")
        localFfmpeg(dir, options, destination, positionMs)
    }

    /** Only app-built arguments and local inputs copied into this job's directory. */
    internal suspend fun localFfmpeg(dir: File, args: List<String>, destination: File): File =
        localFfmpeg(dir, args, destination, null)

    internal suspend fun localFfmpeg(
        dir: File, args: List<String>, destination: File, positionMs: ((Long) -> Unit)?
    ): File =
        withContext(Dispatchers.IO) {
        check(canConvert) { "Conversión no disponible." }
        if (!BuildConfig.LOCAL_CODECS) install(true)
        ensureActive()
        require(destination.canonicalFile.parentFile == dir.canonicalFile)
        val command = mutableListOf("$bin/libffmpeg.so", "-hide_banner", "-loglevel", "error", "-nostdin", "-y")
        val timeline = positionMs?.let(::LibraryAudioClock)
        if (timeline != null) command += listOf("-nostats", "-progress", "pipe:1")
        for ((i, arg) in args.withIndex()) {
            if (arg == "-i") {
                val input = File(args[i + 1])
                require(input.canonicalFile.parentFile == dir.canonicalFile && input.isFile && input != destination)
                command += listOf("-protocol_whitelist", "file,pipe")
            }
            command.add(arg)
        }
        command.add(destination.path)
        val builder = ProcessBuilder(command).directory(dir).redirectErrorStream(timeline == null)
        if (!BuildConfig.LOCAL_CODECS) {
            val dependencies = if (hasCompatibility) python else support
            builder.environment()["LD_LIBRARY_PATH"] = "$ffmpeg/lib:$dependencies/lib:$bin"
        }
        val proc = builder.start()
        try {
            // Keep FFmpeg diagnostic text separate from machine-readable output.
            val errors = if (timeline != null) launch {
                proc.errorStream.readToolLines()
            } else null
            val consume = launch {
                proc.inputStream.readToolLines(timeline?.let { it::read })
            }
            runInterruptible { proc.waitFor() }
            consume.join()
            errors?.join()
            ensureActive()
            check(proc.exitValue() == 0 && destination.length() > 0) {
                "No se encontró audio compatible en el archivo."
            }
            destination
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
            runCatching { proc.inputStream.close() }
            if (timeline != null) runCatching { proc.errorStream.close() }
        }
    }

    companion object {
        private val installLock = Any()
    }
}

fun Throwable.userMessage(): String = when (this) {
    is IllegalStateException -> message ?: "Operación interrumpida."
    is NativeHttpError -> when {
        status == 401 || redirect == SearchRedirect.VERIFICATION -> "El sitio requiere una sesión o una verificación. Prueba con otro enlace público."
        status == 403 || status == 429 -> "El sitio ha limitado el acceso. Inténtalo más tarde."
        status == 451 -> "El contenido no está disponible en tu región."
        else -> "No se pudo obtener el contenido. Comprueba que el enlace sea público."
    }
    is XPageTimeout -> "El sitio tardó demasiado en responder."
    is IOException -> "No se pudo acceder a la red o al almacenamiento."
    else -> "No se pudo procesar el contenido."
}
