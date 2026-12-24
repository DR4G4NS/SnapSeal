package org.snapseal.nativeapp

import androidx.core.content.edit

import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.Channel
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal fun TransferProgress.details(): String {
    val amount = bytesText(downloadedBytes)
    val total = (if (estimated) "≈" else "") + bytesText(totalBytes)
    val speed = if (bytesPerSecond > 0) "${bytesText(bytesPerSecond)}/s" else ""
    val size = listOf(amount, total).filter { it.isNotBlank() }.joinToString(" / ")
    return listOf(size, speed).filter { it.isNotBlank() }.joinToString("  ·  ")
}

enum class Stage { WAITING, RUNNING, PAUSED, ERROR, DONE }
data class Transfer(
    val id: String, val title: String, val url: String, val format: Format,
    val stage: Stage = Stage.WAITING, val progress: Int = -1, val error: String = "",
    val uri: String = "", val size: Long = 0, val extension: String = "",
    val privateDownload: Boolean = false, val destination: String = "",
    val sample: TransferProgress? = null, val waitingForNetwork: Boolean = false, val unread: Boolean = false,
    val automaticName: Boolean = false, internal val sealedInput: String = "",
    // Artwork is for a visible row in the current session. Do not serialize a temporary remote URL.
    internal val previewCover: String = ""
) {
    fun encode() = JSONObject().apply {
        put("id", id); put("name", title); put("url", url)
        if (automaticName) put("autoName", true)
        if (sealedInput.isNotEmpty()) put("sealedInput", sealedInput)
        if (unread && !privateDownload && stage == Stage.DONE) put("unread", true)
        if (!privateDownload && stage == Stage.PAUSED && progress in 0..100) put("progress", progress)
        put("label", format.label); put("selector", format.selector)
        put("audio", format.audio); put("mp3", format.mp3); put("estimate", format.bytes)
        put("stage", stage.name); put("waitingForNetwork", waitingForNetwork); put("error", error); put("uri", uri); put("size", size)
        put("ext", extension); put("private", privateDownload); put("destination", destination)
        put("bitrate", format.bitrate); put("language", format.audioLanguage)
        put("source", format.pageSource); put("index", format.playlistIndex); put("subtitle", format.subtitle); put("autoSubtitle", format.autoSubtitle)
        put("conversion", format.conversion); put("selectedAudio", format.selectedAudio)
    }

    companion object {
        fun decode(row: JSONObject): Transfer {
            val saved = Stage.valueOf(row.getString("stage"))
            val pending = row.optBoolean("waitingForNetwork") && saved in setOf(Stage.WAITING, Stage.RUNNING)
            val status = when {
                pending -> Stage.WAITING
                saved == Stage.RUNNING || saved == Stage.WAITING -> Stage.PAUSED
                else -> saved
            }
            return Transfer(
                UUID.fromString(row.getString("id")).toString(), row.getString("name"), row.getString("url"),
                Format(row.getString("label"), row.getString("selector"), row.getBoolean("audio"),
                    row.optLong("estimate"), row.optBoolean("mp3"), row.optInt("bitrate", 192),
                    row.text("language"), row.text("subtitle"), row.optBoolean("autoSubtitle"),
                    row.text("conversion"), row.optInt("index"), selectedAudio = row.text("selectedAudio"), pageSource = row.text("source")),
                status, automaticName = row.optBoolean("autoName"), sealedInput = row.text("sealedInput"),
                progress = if (saved == Stage.PAUSED && !row.optBoolean("private"))
                    row.text("progress").toIntOrNull()?.takeIf { it in 0..100 } ?: -1 else -1,
                error = row.text("error"), uri = row.text("uri"), waitingForNetwork = pending,
                unread = status == Stage.DONE && !row.optBoolean("private") && row.optBoolean("unread"),
                size = row.optLong("size"), extension = row.text("ext"),
                privateDownload = row.optBoolean("private"), destination = row.text("destination")
            )
        }
    }
}

private val imageExtensions = setOf("png", "jpeg", "jpg", "webp", "gif", "heic", "heif", "bmp", "avif")
val Transfer.image: Boolean get() = extension.lowercase() in imageExtensions

/** The badge and shared-link sheet can render before the queue is needed.
 * Library, service and mutation callers still require the same complete
 * instance. Never publish an empty stand-in or replace state after a write. */
internal class QueueLoader(create: () -> Downloads) {
    private val source = lazy(create)
    val queue by source
    val loaded: Downloads? get() = if (source.isInitialized()) source.value else null
    suspend fun await(): Downloads = loaded ?: withContext(Dispatchers.IO) { queue }
}

class SnapSealApp : Application() {
    private val downloads = QueueLoader { Downloads(this) }
    val queue get() = downloads.queue
    internal val loadedQueue get() = downloads.loaded
    internal suspend fun awaitQueue() = downloads.await()
    private val engineSource = lazy { Engine(this) }
    val engine by engineSource
    // Cancelling a queued transfer after a restart only needs the journal.
    // An engine which hasn't been constructed has no paused URLs to release.
    internal val loadedEngine: Engine? get() = if (engineSource.isInitialized()) engineSource.value else null
}

val Context.app get() = applicationContext as SnapSealApp

// Mutations run on the main thread. Only stage changes need durable writes.
class Downloads internal constructor(private val context: Context, private val privateStore: () -> VaultStorage) {
    constructor(context: Context) : this(context, { context.vaultStore })

    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val state: MutableStateFlow<List<Transfer>> = MutableStateFlow(
        runCatching { JSONArray(prefs.getString("items", "[]")).items() }.getOrDefault(emptyList())
            .mapNotNull { row -> runCatching { Transfer.decode(row) }.getOrNull() }
    )
    val items: kotlinx.coroutines.flow.StateFlow<List<Transfer>> = state.asStateFlow()
    private val badge = MutableStateFlow(state.value.count { it.unread })
    internal val unread = badge.asStateFlow()
    private val cleanup = CoroutineScope(Dispatchers.IO + SupervisorJob())
    internal val active = mutableMapOf<String, Job>()
    private val privateFolders = ConcurrentHashMap<String, Mutex>()
    private val retired = prefs.getStringSet("retiredPrivate", null).orEmpty().filterTo(mutableSetOf()) { id ->
        validPrivateId(id) && state.value.none { it.id == id }
    }

    // JobService can be recreated before the old cancelled writer has
    // finished its IO. Serialise startup, recovery and retirement by ID.
    private suspend fun withPrivateFolder(id: String, block: suspend () -> Unit) {
        privateFolders.computeIfAbsent(id) { Mutex() }.withLock { block() }
    }

    internal suspend fun runPrivate(id: String, transfer: suspend (Transfer) -> Unit) = withPrivateFolder(id) {
        // Startup recovery or a previous service can have reported a
        // protection failure while this worker was waiting for the folder.
        val record = state.value.firstOrNull { it.id == id && it.privateDownload && it.stage == Stage.RUNNING }
            ?: return@withPrivateFolder
        privateStore().runPrivate(record, dir(id), { retainsPrivate(id) }, { checkpointWarning(id, it) }, transfer)
    }

    private fun retainsPrivate(id: String) =
        state.value.any { it.id == id && it.privateDownload && it.stage != Stage.DONE }

    private fun checkpointWarning(id: String, note: String) {
        require(note.privatePauseNotice)
        change(id) {
            if (it.privateDownload && it.stage != Stage.DONE)
                it.copy(stage = Stage.ERROR, error = note, waitingForNetwork = false, sample = null) else it
        }
    }

    private suspend fun retirePrivate(id: String) {
        val lock = privateFolders.computeIfAbsent(id) { Mutex() }
        val done = lock.withLock {
            state.value.none { it.id == id } && discardPrivateFolder(dir(id))
        }
        if (done) {
            privateFolders.remove(id, lock)
            withContext(Dispatchers.Main.immediate) {
                retired.remove(id)
                prefs.edit { putStringSet("retiredPrivate", retired.toSet()) }
            }
        }
    }

    // A confirmed selection can be handed off from the sheet to the foreground service.
    // Keep only a reference to work already under way. Never start a request from here.
    private val holding = mutableMapOf<String, java.io.Closeable>()
    internal fun releaseInspection(id: String) { holding.remove(id)?.close() }
    private fun releaseInspections() {
        holding.values.forEach { it.close() }
        holding.clear()
    }
    internal fun dir(id: String) = File(context.noBackupFilesDir, "transfers/$id")

    internal var executingJob = false
    private val scheduler by lazy { context.getSystemService(JobScheduler::class.java) }
    private fun store(rows: List<Transfer>) {
        val unschedule = state.value.any { it.waitingForNetwork } && rows.none { it.waitingForNetwork }
        state.value = rows
        if (unschedule && !executingJob) scheduler.cancel(RESUME_TRANSFERS)
        prefs.edit {
            putString("items", JSONArray(rows.map { it.encode() }).toString())
            if (retired.isNotEmpty()) putStringSet("retiredPrivate", retired.toSet())
        }
        badge.value = rows.count { it.unread && it.stage == Stage.DONE && !it.privateDownload }
    }

    init {
        // Older rows could retain the route of a post after the link was removed.
        // Rewrite finished rows only if there is residual data.
        val keep = context.prefs.getBoolean("sourceHistory", true)
        val rows = state.value
        if (rows.any { (!keep || it.url.isEmpty()) && it.hasFinishedSource() }) {
            store(rows.map { if (!keep || it.url.isEmpty()) it.withoutFinishedSource() else it })
        }
        // A hard kill cannot run finally. Seal legacy and interrupted
        // private work on the next load before a new writer can use it.
        val stale = retired.toList()
        val stopped = rows.filter { it.privateDownload && it.stage != Stage.DONE }
        if (stale.isNotEmpty() || stopped.isNotEmpty()) cleanup.launch {
            for (id in stale) retirePrivate(id)
            for (record in stopped) withPrivateFolder(record.id) {
                if (!retainsPrivate(record.id) || !dir(record.id).exists()) return@withPrivateFolder
                val checkpoint = privateStore().checkpoint(record, dir(record.id))
                withContext(Dispatchers.Main.immediate) {
                    val secured = checkpoint.protectStopped({ retainsPrivate(record.id) }) {
                        checkpointWarning(record.id, it)
                    }
                    if (secured && record.error == PAUSE_UNPROTECTED) change(record.id) {
                        if (it.stage == Stage.ERROR && it.error == PAUSE_UNPROTECTED)
                            it.copy(stage = Stage.PAUSED, error = "") else it
                    }
                }
            }
        }
    }

    internal fun markOpened() {
        if (badge.value > 0) store(state.value.map { if (it.unread) it.copy(unread = false) else it })
    }

    internal fun clearSources() {
        val rows = state.value
        if (rows.any { it.hasFinishedSource() })
            store(rows.map { it.withoutFinishedSource() })
    }

    internal fun policyChanged() {
        if (state.value.any { it.stage == Stage.RUNNING || it.stage == Stage.WAITING }) wake()
    }

    internal fun checkNetworkWait() {
        if (executingJob || state.value.none { it.stage == Stage.WAITING && it.waitingForNetwork }) return
        if (context.networkPauseReason() == null) wake() else scheduleResume()
    }

    internal fun waitForNetwork(reason: String) {
        releaseInspections()
        store(state.value.map {
            if (it.stage == Stage.RUNNING || it.stage == Stage.WAITING)
                it.copy(stage = Stage.WAITING, waitingForNetwork = true, sample = null, error = reason,
                    progress = it.sample?.savedPercent ?: it.progress)
            else it
        })
        active.values.toList().forEach { it.cancel() }
    }

    internal fun scheduleResume() {
        if (executingJob || state.value.none { it.stage == Stage.WAITING && it.waitingForNetwork }) return
        val type = if (context.prefs.getBoolean("mobileData", true)) JobInfo.NETWORK_TYPE_ANY
            else JobInfo.NETWORK_TYPE_UNMETERED
        val job = JobInfo.Builder(RESUME_TRANSFERS, ComponentName(context, DownloadService::class.java))
            .setRequiredNetworkType(type)
            .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        val scheduled = runCatching { scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
        if (!scheduled) pauseAll("No se pudo programar la descarga. Pulsa Reanudar.")
    }

    private fun wake() {
        runCatching { context.startForegroundService(Intent(context, DownloadService::class.java)) }
            .onFailure {
                releaseInspections()
                store(state.value.map {
                    if (it.stage == Stage.WAITING) it.copy(stage = Stage.ERROR, waitingForNetwork = false,
                        error = "Android no pudo iniciar la descarga.") else it
                })
            }
    }

    fun registerLocal(task: Transfer) = registerLocals(listOf(task.copy(stage = Stage.DONE)))

    internal fun registerLocals(items: List<Transfer>) {
        if (items.isEmpty()) return
        val rows = mergeLocalTransfers(state.value, items)
        if (rows != state.value) store(rows)
    }

    /** Forget local records only. Never cancel a transfer or delete external data. */
    internal fun forgetLocals(ids: Set<String>) {
        if (ids.isEmpty()) return
        val rows = state.value.filterNot { it.stage == Stage.DONE && it.id in ids }
        if (rows.size != state.value.size) store(rows)
    }

    fun addAll(clips: List<Clip>, format: Format) = enqueue(prepare(clips, format))

    internal fun prepare(clips: List<Clip>, format: Format, privateDownload: Boolean = false): List<Transfer> {
        val destination = if (privateDownload) "" else context.prefs.getString("saveTree", "").orEmpty()
        return clips.filter { !it.live && linkIn(it.url) == it.url }.distinctBy { it.identity }.map {
            Transfer(UUID.randomUUID().toString(), fileTitle(it.title), it.url,
                format.forClip(it),
                privateDownload = privateDownload, destination = destination, automaticName = it.automaticName,
                previewCover = if (privateDownload) "" else screenAsset(it.cover).orEmpty())
        }
    }

    internal fun enqueue(tasks: List<Transfer>, waitReason: String? = context.networkPauseReason()) {
        if (tasks.isEmpty()) return
        require(tasks.none { it.privateDownload && (it.sealedInput.isEmpty() || it.url.isNotEmpty() || it.title.isNotEmpty()) })
        if (waitReason == null) for (task in tasks) {
            if (task.format.queuedPreference && !task.privateDownload)
                context.app.engine.retainInspection(task.url)?.let { holding[task.id] = it }
        }
        store(tasks.asReversed() + state.value)
        if (waitReason != null && active.isEmpty() && !executingJob) {
            waitForNetwork(waitReason)
            scheduleResume()
        } else wake()
    }

    fun resume(id: String) {
        change(id) { if (it.stage in setOf(Stage.PAUSED, Stage.ERROR))
            it.copy(stage = Stage.WAITING, error = "") else it }
        wake()
    }

    fun resumeAll() {
        store(state.value.map {
            if (it.stage in setOf(Stage.PAUSED, Stage.ERROR)) it.copy(stage = Stage.WAITING, error = "")
            else it
        })
        wake()
    }

    private fun Transfer.paused(reason: String) = copy(stage = Stage.PAUSED, error = reason,
        waitingForNetwork = false, progress = sample?.savedPercent ?: progress, sample = sample?.stopped())

    fun pause(id: String) {
        releaseInspection(id)
        change(id) { if (it.stage == Stage.DONE) it else it.paused("") }
        active[id]?.cancel()
    }

    fun pauseAll(reason: String = "") {
        releaseInspections()
        store(state.value.map {
            if (it.stage == Stage.RUNNING || it.stage == Stage.WAITING)
                it.paused(reason) else it
        })
        active.values.toList().forEach { it.cancel() }
    }

    fun remove(id: String) = removeRows(setOf(id), pendingOnly = false)

    /** Recheck the live list after confirmation. A completed file is never part of this operation. */
    internal fun cancelTransfers(ids: Set<String>) = removeRows(ids, pendingOnly = true)

    internal fun finishPrivate(id: String) = removeRows(setOf(id), pendingOnly = true, cancel = false)

    private fun removeRows(ids: Set<String>, pendingOnly: Boolean, cancel: Boolean = true) {
        if (ids.isEmpty()) return
        val (removed, remaining) = state.value.partition {
            it.id in ids && (!pendingOnly || it.stage != Stage.DONE)
        }
        if (removed.isEmpty()) return
        removed.forEach { releaseInspection(it.id) }
        val jobs = removed.associate { it.id to active[it.id] }
        // Only these explicit cancellations or completed private jobs
        // may have their files removed after a process restart.
        val privateIds = removed.filter { it.privateDownload }.mapTo(mutableSetOf()) { it.id }
        retired.addAll(privateIds.filter(::validPrivateId))
        store(remaining)
        if (cancel) jobs.values.forEach { it?.cancel() }
        val manager = context.getSystemService(NotificationManager::class.java)
        for (id in jobs.keys) manager.cancel(id, 9)
        cleanup.launch {
            for ((id, job) in jobs) {
                if (!runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) continue
                job?.join()
                if (id in privateIds) retirePrivate(id) else {
                    context.app.loadedEngine?.forgetTransfer(id)
                    dir(id).deleteRecursively()
                }
            }
        }
    }

    internal fun change(id: String, update: (Transfer) -> Transfer) {
        store(state.value.map { if (it.id == id) update(it) else it })
    }

    internal fun progress(id: String, value: TransferProgress) {
        state.value = state.value.map {
            if (it.id == id && it.stage == Stage.RUNNING && it.sample != value)
                it.copy(progress = value.percent, sample = value) else it
        }
    }
}

private fun String.identifiesSource() = startsWith("ssm.") || startsWith("native-wix-") ||
    startsWith("native-html-") || "://" in this

private fun Transfer.hasFinishedSource() = stage == Stage.DONE && (
    url.isNotEmpty() || format.pageSource.isNotEmpty() || format.playlistIndex != 0 ||
        previewCover.isNotEmpty() || sealedInput.isNotEmpty() || format.selector.identifiesSource() ||
        format.selectedAudio.identifiesSource()
    )

/** A queued or incomplete transfer still needs its original URL to resume.
 * A local file needs neither the post ID in a routing key nor a carousel index. */
internal fun Transfer.withoutFinishedSource(): Transfer {
    if (!hasFinishedSource()) return this
    return copy(url = "", previewCover = "", sealedInput = "", format = format.copy(
        pageSource = "", playlistIndex = 0,
        selector = if (format.selector.identifiesSource()) "local" else format.selector,
        selectedAudio = if (format.selectedAudio.identifiesSource()) "" else format.selectedAudio
    ))
}

internal fun Transfer.withSourcePolicy(keep: Boolean): Transfer =
    if (stage != Stage.DONE || completedSource(url, keep).isNotEmpty()) this else withoutFinishedSource()

internal fun completedSource(url: String, keep: Boolean): String =
    if (keep && shareablePage(url)) url else ""

/** Same order as successive imports, with one durable write per completed batch. */
internal fun mergeLocalTransfers(current: List<Transfer>, imported: List<Transfer>): List<Transfer> {
    val seenUris = hashSetOf<String>()
    val seenIds = hashSetOf<String>()
    val pending = current.filter { it.stage != Stage.DONE }.mapTo(hashSetOf()) { it.id }
    val fresh = imported.asReversed().mapNotNull { task ->
        if (task.stage != Stage.DONE || task.uri.isBlank() || task.privateDownload) return@mapNotNull null
        val id = runCatching { UUID.fromString(task.id).toString() }.getOrNull()
            ?.takeUnless { it in pending } ?: UUID.randomUUID().toString()
        if (task.uri in seenUris || id in seenIds) return@mapNotNull null
        seenUris += task.uri
        seenIds += id
        task.copy(id = id, progress = 100, error = "", waitingForNetwork = false, sample = null,
            unread = false).withoutFinishedSource()
    }
    if (fresh.isEmpty()) return current
    return fresh + current.filterNot { it.stage == Stage.DONE && (it.uri in seenUris || it.id in seenIds) }
}

internal const val RESUME_TRANSFERS = 8201

internal fun networkPauseReason(connected: Boolean, metered: Boolean, cellular: Boolean,
                                allowMobile: Boolean): String? = when {
    !connected -> "Esperando la red"
    !allowMobile && (metered || cellular) -> "Esperando una red sin coste"
    else -> null
}

private fun Context.networkPauseReason(): String? {
    val manager = getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork)
    return networkPauseReason(
        connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        metered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true,
        cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true,
        allowMobile = prefs.getBoolean("mobileData", true)
    )
}

/** An explicit action starts foreground work. A network constraint resumes a pending batch
 * inside a system job without starting a foreground service from the background. */
class DownloadService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue get() = app.queue
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private var lastUpdate = 0L
    private var started = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { wake.trySend(Unit) }
        override fun onLost(network: Network) { wake.trySend(Unit) }
    }

    private var scheduled: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId != RESUME_TRANSFERS || started ||
            queue.items.value.none { it.stage == Stage.WAITING && it.waitingForNetwork }) return false
        scheduled = params
        queue.executingJob = true
        wake.trySend(Unit)
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (scheduled == null || started) return false
        scheduled = null
        queue.executingJob = false
        queue.waitForNetwork(networkPauseReason() ?: "Esperando la red")
        notifications.cancel(8)
        return queue.items.value.any { it.waitingForNetwork }
    }

    private fun finishWork(retry: Boolean = false) {
        val pending = scheduled
        scheduled = null
        queue.executingJob = false
        if (pending != null) {
            notifications.cancel(8)
            jobFinished(pending, retry)
        }
        if (started) {
            started = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prepareDownloadChannels()
        runCatching { network.registerDefaultNetworkCallback(callback) }
        scope.launch {
            for (signal in wake) {
                if (!started && scheduled == null) continue
                val waiting = networkPauseReason()
                if (waiting != null) {
                    queue.waitForNetwork(waiting)
                    if (queue.active.isEmpty()) {
                        if (scheduled == null) queue.scheduleResume()
                        finishWork(retry = true)
                    }
                    continue
                }
                while (queue.active.size < prefs.getInt("parallel", 2).coerceIn(1, 5)) {
                    val task = queue.items.value.lastOrNull {
                        it.stage == Stage.WAITING && it.id !in queue.active
                    } ?: break
                    queue.change(task.id) { it.copy(stage = Stage.RUNNING, sample = null, error = "",
                        waitingForNetwork = scheduled != null) }
                    val job = launch(start = CoroutineStart.LAZY) { runTransfer(task) }
                    queue.active[task.id] = job
                    job.invokeOnCompletion {
                        scope.launch {
                            queue.active.remove(task.id, job)
                            wake.trySend(Unit)
                        }
                    }
                    job.start()
                }
                if (queue.active.isEmpty()) finishWork()
            }
        }
    }

    private fun notification(title: String, percent: Int, sample: TransferProgress? = null): Notification {
        val pause = PendingIntent.getService(this, 1,
            Intent(this, DownloadService::class.java).setAction("pause"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val tasks = queue.items.value.filter { it.stage == Stage.RUNNING || it.stage == Stage.WAITING }
        val active = tasks.filter { it.stage == Stage.RUNNING }
        val waiting = tasks.size - active.size
        return Notification.Builder(this, DOWNLOAD_PROGRESS)
            .setSmallIcon(R.drawable.ic_download).setContentTitle(title).setOngoing(true)
            .setOnlyAlertOnce(true).setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .setContentText(sample?.details())
            .setContentIntent(transferLink(transferDestination("TRANSFERS")))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply {
                if (tasks.size > 1) {
                    setSubText(getString(R.string.lib_count_downloading, tasks.size))
                    setNumber(tasks.size)
                    val expanded = Notification.InboxStyle().setBigContentTitle(uiText("Cola de descargas"))
                    for (task in active) {
                        val name = if (task.privateDownload) uiText("Descarga privada") else task.title
                        val amount = if (task.progress < 0) "" else "${task.progress}%  "
                        expanded.addLine(amount + name)
                    }
                    if (waiting > 0) expanded.setSummaryText(uiFormat("{0} en espera", waiting.toString()))
                    setStyle(expanded)
                }
            }
            .addAction(Notification.Action.Builder(null, uiText("Pausar todo"), pause).build()).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) startForeground(8, notification(uiText("Descargando con SnapSeal"), -1))
        scheduled?.let { jobFinished(it, false) }
        scheduled = null
        queue.executingJob = false
        started = true
        if (intent?.action == "pause") queue.pauseAll()
        wake.trySend(Unit)
        return START_NOT_STICKY
    }

    private suspend fun runTransfer(record: Transfer) {
        val id = record.id
        try {
            if (!record.privateDownload) return performTransfer(record)
            queue.runPrivate(id, ::performTransfer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queue.change(id) {
                if (it.stage == Stage.RUNNING) it.copy(stage = Stage.ERROR, waitingForNetwork = false,
                    progress = it.sample?.savedPercent ?: it.progress, sample = it.sample?.stopped(),
                    error = if (it.privateDownload) "Error de descarga" else e.userMessage()) else it
            }
        }
    }

    private suspend fun performTransfer(input: Transfer) {
        val id = input.id
        val dir = queue.dir(id)
        val title = if (input.privateDownload) uiText("Descarga privada") else input.title
        val task = if (!input.format.queuedPreference) input else try {
            val confirmed = input.confirmQuality(app.engine)
            queue.change(id) { it.copy(title = confirmed.title, format = confirmed.format, automaticName = false) }
            confirmed
        } finally {
            queue.releaseInspection(id)
        }
        var finalTitle = task.title
        val resolve: ((String) -> Unit)? = if (task.automaticName) { name -> finalTitle = name } else null
        val resumeTask = id.takeUnless { task.privateDownload }
        val file = app.engine.save(task.url, task.format, dir, resolve, resumeTask) { sample ->
            scope.launch {
                if (queue.active[id]?.isActive != true) return@launch
                queue.progress(id, sample)
                val time = android.os.SystemClock.elapsedRealtime()
                if (time - lastUpdate > 800 && notifications.areNotificationsEnabled() &&
                    (android.os.Build.VERSION.SDK_INT < 33 || checkSelfPermission(
                        android.Manifest.permission.POST_NOTIFICATIONS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                    lastUpdate = time
                    notifications.notify(8, notification(title, sample.percent, sample))
                }
            }
        }
        val bytes = file.length()
        val completed = task.copy(title = finalTitle)
        if (task.privateDownload) {
            publishPrivate(completed, file)
            queue.finishPrivate(id)
        } else {
            val published = publishOutput(finalTitle, file, task.destination)
            queue.change(id) { it.copy(title = finalTitle, stage = Stage.DONE, progress = 100, sample = null, waitingForNetwork = false, size = bytes,
                extension = file.extension, uri = published, unread = true, previewCover = "")
                .withSourcePolicy(prefs.getBoolean("sourceHistory", true)) }
            withContext(NonCancellable + Dispatchers.IO) {
                // A failed metadata cleanup cannot turn a published file into a failed transfer.
                runCatching { forgetRecoveredSource(task.url, task.format.playlistIndex) }
                dir.deleteRecursively()
            }
        }
        if (prefs.getBoolean("notifyComplete", true) && notifications.areNotificationsEnabled() &&
            (android.os.Build.VERSION.SDK_INT < 33 || checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            notifications.notify(task.id, 9, completedNotification(completed))
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() {
        queue.executingJob = false
        runCatching { network.unregisterNetworkCallback(callback) }
        scope.cancel()
        if (started) queue.pauseAll()
        queue.active.clear()
        super.onDestroy()
    }
}

// Downloads, conversions and restored files share the same verified publication path.
suspend fun Context.publishOutput(title: String, file: File, destination: String = ""): String =
    publishVerifiedOutput(title, file, destination)
