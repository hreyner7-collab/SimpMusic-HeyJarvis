package com.maxrave.simpmusic.expect

import com.maxrave.domain.data.model.update.UpdateData
import com.maxrave.simpmusic.utils.VersionManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlin.system.exitProcess

actual object AppUpdater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    actual val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private var activeJob: Job? = null
    @Volatile private var cachedRelease: Pair<Long, UpdateData>? = null
    private const val RELEASE_CACHE_TTL_MS = 60_000L
    private const val PARALLEL_STREAMS = 8
    private const val IO_BUFFER_BYTES = 256 * 1024

    actual fun resetState() {
        if (activeJob?.isActive != true) {
            _state.value = AppUpdateState.Idle
        }
    }

    actual fun startUpdate(tagName: String?) {
        if (activeJob?.isActive == true) return
        activeJob = scope.launch {
            try {
                _state.value = AppUpdateState.Checking
                val direct =
                    runCatching {
                        val tag = selectPlatformTagFromReleasesAtom(fetchText(UPDATE_REPO_RELEASES_ATOM), UpdatePlatform.WINDOWS)
                        tag?.let { buildDirectAssetForTag(it, UpdatePlatform.WINDOWS) }
                    }.getOrNull()

                val latestTag: String
                val assetName: String
                val downloadUrl: String
                if (direct != null) {
                    latestTag = direct.tagName
                    assetName = direct.assetName
                    downloadUrl = direct.downloadUrl
                } else {
                    val root =
                        fetchBestWindowsRelease()
                            ?: throw IllegalStateException("No Windows release was found")
                    latestTag = root["tag_name"]?.jsonPrimitive?.contentOrNull ?: tagName ?: "latest"
                    val assets = root["assets"]?.jsonArray ?: emptyList()

                    val exeAsset = assets
                        .map { it.jsonObject }
                        .firstOrNull { asset ->
                            val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            name.endsWith(".exe", ignoreCase = true)
                        }

                    val targetAsset = exeAsset
                        ?: assets
                            .map { it.jsonObject }
                            .firstOrNull { asset ->
                                val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                name.endsWith(".zip", ignoreCase = true) && name.contains("Windows", ignoreCase = true)
                            }
                        ?: assets
                            .map { it.jsonObject }
                            .firstOrNull { asset ->
                                asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty().endsWith(".zip", ignoreCase = true)
                            }
                        ?: throw IllegalStateException("No Windows .exe installer found in release $latestTag")

                    assetName = targetAsset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    downloadUrl = targetAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull
                        ?: throw IllegalStateException("Missing download URL in release $latestTag")
                }

                if (latestTag != "latest" && !VersionManager.isBehind(latestTag)) {
                    _state.value = AppUpdateState.UpToDate(latestTag)
                    return@launch
                }
                val isExeInstaller = assetName.endsWith(".exe", ignoreCase = true)

                val localAppData = System.getenv("LOCALAPPDATA")
                    ?: File(System.getProperty("user.home"), "AppData\\Local").absolutePath
                val workDir = File(localAppData, "SimpMusic-Jarvis-Update")
                workDir.mkdirs()

                if (isExeInstaller) {
                    val installerExe = File(workDir, "SimpMusic-HeyJarvis-Setup.exe")
                    downloadFile(downloadUrl, installerExe) { pct ->
                        _state.value = AppUpdateState.Downloading(
                            progressPercent = pct,
                            statusText = "Downloading $latestTag installer ($pct%)...",
                        )
                    }
                    _state.value = AppUpdateState.Installing("Running installer & restarting...")
                    val installDir = resolveInstallDir(localAppData)
                    ProcessBuilder(
                        "powershell.exe",
                        "-NoProfile",
                        "-WindowStyle",
                        "Hidden",
                        "-ExecutionPolicy",
                        "Bypass",
                        "-Command",
                        "Start-Sleep -Milliseconds 180; Start-Process -FilePath '${installerExe.absolutePath.replace("'", "''")}' -ArgumentList '--silent', '--dir=\"${installDir.absolutePath}\"'",
                    ).start()
                    Thread.sleep(120)
                    Runtime.getRuntime().halt(0)
                    return@launch
                }

                val zipFile = File(workDir, "update.zip")
                val stagingDir = File(workDir, "staging")
                if (stagingDir.exists()) stagingDir.deleteRecursively()
                stagingDir.mkdirs()

                downloadFile(downloadUrl, zipFile) { pct ->
                    _state.value = AppUpdateState.Downloading(
                        progressPercent = pct,
                        statusText = "Downloading $latestTag ($pct%)...",
                    )
                }

                _state.value = AppUpdateState.Installing("Extracting update...")
                extractZip(zipFile, stagingDir)

                // If the zip wraps files in a single top-level folder (e.g. SimpMusic/), unwrap it
                val topEntries = stagingDir.listFiles().orEmpty()
                val sourceDir = if (topEntries.size == 1 && topEntries[0].isDirectory) {
                    topEntries[0]
                } else {
                    stagingDir
                }

                val installDir = resolveInstallDir(localAppData)
                val exePath = File(installDir, "SimpMusic.exe").absolutePath
                val pid = ProcessHandle.current().pid()

                val scriptFile = File(workDir, "apply_update.ps1")
                val logFile = File(workDir, "updater.log")
                val d = '$'
                scriptFile.writeText(
                    """
                    ${d}ErrorActionPreference = 'SilentlyContinue'
                    ${d}log = '${logFile.absolutePath.replace("'", "''")}'
                    "Starting update at $(Get-Date -Format o)" | Out-File -FilePath ${d}log -Encoding utf8
                    Start-Sleep -Milliseconds 600
                    ${d}deadline = (Get-Date).AddSeconds(20)
                    while ((Get-Process -Name SimpMusic -ErrorAction SilentlyContinue) -and (Get-Date) -lt ${d}deadline) {
                        Stop-Process -Name SimpMusic -Force -ErrorAction SilentlyContinue
                        Start-Sleep -Milliseconds 300
                    }
                    Start-Sleep -Milliseconds 500
                    ${d}src = '${sourceDir.absolutePath.replace("'", "''")}'
                    ${d}dst = '${installDir.absolutePath.replace("'", "''")}'
                    ${d}exe = '${exePath.replace("'", "''")}'
                    if (!(Test-Path ${d}dst)) { New-Item -ItemType Directory -Path ${d}dst -Force | Out-Null }
                    & robocopy ${d}src ${d}dst /MIR /R:8 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null
                    ${d}rc = ${d}LASTEXITCODE
                    "robocopy exit=${d}rc" | Out-File -FilePath ${d}log -Append -Encoding utf8
                    if (${d}rc -lt 8) {
                        Remove-Item -Path '${zipFile.absolutePath.replace("'", "''")}' -Force -ErrorAction SilentlyContinue
                        Remove-Item -Path '${stagingDir.absolutePath.replace("'", "''")}' -Recurse -Force -ErrorAction SilentlyContinue
                    }
                    if (Test-Path ${d}exe) {
                        try {
                            Start-Process -FilePath explorer.exe -ArgumentList ('"' + ${d}exe + '"')
                        } catch {
                            Start-Process -FilePath ${d}exe -WorkingDirectory ${d}dst
                        }
                        "Relaunched ${d}exe at $(Get-Date -Format o)" | Out-File -FilePath ${d}log -Append -Encoding utf8
                    }
                    """.trimIndent(),
                    Charsets.UTF_8,
                )

                _state.value = AppUpdateState.Installing("Closing app, installing & restarting...")
                ProcessBuilder(
                    "cmd.exe",
                    "/c",
                    "start",
                    "",
                    "/B",
                    "powershell.exe",
                    "-NoProfile",
                    "-WindowStyle",
                    "Hidden",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-File",
                    scriptFile.absolutePath,
                ).start()

                Thread.sleep(300)
                Runtime.getRuntime().halt(0)
            } catch (t: Throwable) {
                _state.value = AppUpdateState.Error(t.message ?: "Update failed")
            }
        }
    }

    actual suspend fun latestRelease(): UpdateData? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            cachedRelease?.let { (ts, data) ->
                if (now - ts < RELEASE_CACHE_TTL_MS) return@withContext data
            }
            runCatching {
                val atomTag =
                    runCatching {
                        selectPlatformTagFromReleasesAtom(fetchText(UPDATE_REPO_RELEASES_ATOM), UpdatePlatform.WINDOWS)
                    }.getOrNull()
                if (atomTag != null) {
                    UpdateData(tagName = atomTag, releaseTime = "", body = "")
                } else {
                    fetchBestWindowsRelease()?.toUpdateData()
                }
            }.getOrNull()?.also { cachedRelease = now to it }
        }

    /**
     * Checks `/releases/latest` first (0-second GitHub propagation) and validates it as a Windows
     * release via [selectPlatformRelease]; falls back to `/releases?per_page=30` if `latest` is
     * unavailable or belongs to another platform.
     */
    private fun fetchBestWindowsRelease(): JsonObject? {
        val latest =
            runCatching {
                val obj = Json.parseToJsonElement(fetchText(UPDATE_REPO_LATEST_API)).jsonObject
                selectPlatformRelease(JsonArray(listOf(obj)), UpdatePlatform.WINDOWS)
            }.getOrNull()
        if (latest != null) return latest
        val releaseJson = fetchText(UPDATE_REPO_RELEASES_API)
        return selectPlatformRelease(Json.parseToJsonElement(releaseJson).jsonArray, UpdatePlatform.WINDOWS)
    }

    private fun resolveInstallDir(localAppData: String): File {
        val appPath = System.getProperty("jpackage.app-path")
        if (!appPath.isNullOrBlank()) {
            val parent = File(appPath).parentFile
            if (parent != null && parent.isDirectory) return parent
        }
        val cmd = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull()
        if (!cmd.isNullOrBlank() && cmd.endsWith("SimpMusic.exe", ignoreCase = true)) {
            val parent = File(cmd).parentFile
            if (parent != null && parent.isDirectory) return parent
        }
        return File(localAppData, "Programs\\SimpMusic-Jarvis")
    }

    private fun openFollowingRedirects(
        url: String,
        method: String = "GET",
        rangeHeader: String? = null,
        acceptIdentity: Boolean = false,
    ): Pair<String, HttpURLConnection> {
        var current = url
        repeat(6) {
            val conn = (URI(current).toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = 8_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "SimpMusic-HeyJarvis-Updater")
                if (acceptIdentity) {
                    setRequestProperty("Accept-Encoding", "identity")
                }
                if (rangeHeader != null) {
                    setRequestProperty("Range", rangeHeader)
                }
                if (current.contains("api.github.com")) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                    ?: throw IllegalStateException("Redirect without Location header")
                conn.disconnect()
                current = loc
            } else {
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IllegalStateException("HTTP $code while fetching update")
                }
                return current to conn
            }
        }
        throw IllegalStateException("Too many redirects while fetching update")
    }

    private fun fetchText(url: String): String {
        val (_, conn) = openFollowingRedirects(url)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun downloadFile(url: String, dest: File, onProgress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            val tempFile = File(dest.parentFile, "${dest.name}.part")
            if (tempFile.exists()) tempFile.delete()
            val probe = runCatching { openFollowingRedirects(url, method = "HEAD", acceptIdentity = true) }.getOrNull()
            val resolvedUrl: String
            val totalLength: Long
            val supportsRange: Boolean
            if (probe != null) {
                resolvedUrl = probe.first
                totalLength = probe.second.contentLengthLong
                supportsRange = probe.second.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                probe.second.disconnect()
            } else {
                resolvedUrl = url
                totalLength = -1L
                supportsRange = false
            }

            val ranges = if (supportsRange) splitIntoByteRanges(totalLength, PARALLEL_STREAMS) else emptyList()
            val parallelOk =
                if (ranges.isNotEmpty()) {
                    runCatching {
                        RandomAccessFile(tempFile, "rw").use { it.setLength(totalLength) }
                        val downloaded = AtomicLong(0L)
                        val lastPct = AtomicLong(-1L)
                        val lastEmitMs = AtomicLong(0L)
                        coroutineScope {
                            ranges.map { range ->
                                async(Dispatchers.IO) {
                                    val (_, conn) =
                                        openFollowingRedirects(
                                            resolvedUrl,
                                            rangeHeader = "bytes=${range.start}-${range.end}",
                                            acceptIdentity = true,
                                        )
                                    try {
                                        if (conn.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                                            throw IllegalStateException("Server did not honor Range header")
                                        }
                                        conn.inputStream.use { input ->
                                            RandomAccessFile(tempFile, "rw").use { raf ->
                                                raf.seek(range.start)
                                                val buf = ByteArray(IO_BUFFER_BYTES)
                                                while (true) {
                                                    val n = input.read(buf)
                                                    if (n <= 0) break
                                                    raf.write(buf, 0, n)
                                                    val soFar = downloaded.addAndGet(n.toLong())
                                                    val pct = ((soFar * 100L) / totalLength).toInt().coerceIn(0, 100)
                                                    val now = System.currentTimeMillis()
                                                    if (pct.toLong() != lastPct.get() && (now - lastEmitMs.get() >= 80L || pct >= 100)) {
                                                        lastPct.set(pct.toLong())
                                                        lastEmitMs.set(now)
                                                        onProgress(pct)
                                                    }
                                                }
                                            }
                                        }
                                    } finally {
                                        conn.disconnect()
                                    }
                                }
                            }.awaitAll()
                        }
                    }.isSuccess
                } else {
                    false
                }

            if (!parallelOk) {
                if (tempFile.exists()) tempFile.delete()
                val (_, conn) = openFollowingRedirects(resolvedUrl, acceptIdentity = true)
                try {
                    val total = conn.contentLengthLong
                    var readTotal = 0L
                    var lastPct = -1
                    var lastEmitMs = 0L
                    conn.inputStream.use { input ->
                        BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_BYTES).use { output ->
                            val buf = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                readTotal += n
                                val pct = if (total > 0L) ((readTotal * 100L) / total).toInt().coerceIn(0, 100) else 0
                                val now = System.currentTimeMillis()
                                if (pct != lastPct && (now - lastEmitMs >= 80L || pct >= 100)) {
                                    lastPct = pct
                                    lastEmitMs = now
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            if (dest.exists()) dest.delete()
            if (!tempFile.renameTo(dest)) {
                tempFile.copyTo(dest, overwrite = true)
                tempFile.delete()
            }
            onProgress(100)
        }

    private fun extractZip(zipFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalPath + File.separator
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val normalizedName = entry.name.replace('\\', '/')
                val isDir = entry.isDirectory || normalizedName.endsWith("/")
                val outFile = File(targetDir, normalizedName)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalTarget)) {
                    throw SecurityException("Blocked zip slip entry: ${entry.name}")
                }
                if (isDir) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
            }
        }
    }
}
