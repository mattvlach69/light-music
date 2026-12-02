package com.matthewvlach.music

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.ui.LightBarButton
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Albums sent from music :-) on the computer. The site keeps the list; each file comes
 * straight from your Dropbox music folder over the internet, so nothing needs a cable.
 * Songs that are taken off the list are deleted here on the next sync. Songs added over
 * USB or Tool Manager are never touched.
 */
object PhoneSync {
    const val SITE = "https://dig-mv.netlify.app"
    private const val AUTO_EVERY_MS = 30 * 60 * 1000L

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    /** "Album — Artist" for each album on the list. */
    private val _albums = MutableStateFlow<List<String>>(emptyList())
    val albums: StateFlow<List<String>> = _albums

    private var files: File? = null
    private var lastSync = 0L

    private class LockedOut : IOException("locked")

    private fun f(name: String) = File(files, name)

    fun init(context: SealedLightContext) {
        if (files == null) files = context.filesDir
        _connected.value = f("sync-token.txt").isFile
        lastSync = runCatching { f("sync-last.txt").readText().trim().toLong() }.getOrDefault(0L)
        if (_albums.value.isEmpty()) _albums.value = runCatching { f("sync-albums.txt").readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        if (_status.value.isEmpty() && lastSync > 0) _status.value = "Last synced ${formatDate(lastSync)}"
    }

    /** Sync when the tool opens, at most every half hour. */
    fun autoSync(context: SealedLightContext) {
        init(context)
        if (_connected.value && System.currentTimeMillis() - lastSync > AUTO_EVERY_MS) sync(context)
    }

    /** Sign in with the same password as music :-) on the computer. */
    suspend fun connect(password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val c = (URL("$SITE/api/login").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/json")
            }
            c.outputStream.use { it.write(JSONObject().put("password", password).toString().toByteArray()) }
            if (c.responseCode != 200) throw IOException("That password didn't work.")
            val cookie = c.headerFields.entries
                .firstOrNull { it.key?.equals("set-cookie", ignoreCase = true) == true }
                ?.value?.firstOrNull { it.startsWith("dig=") }
                ?.substringBefore(';')?.removePrefix("dig=")
                .orEmpty() // empty when the site has no password
            c.disconnect()
            f("sync-token.txt").writeText(cookie)
            _connected.value = true
        }
    }

    /** Sign in, then sync. Progress and problems go to [status], which every screen shows. */
    fun connectAndSync(context: SealedLightContext, password: String) {
        init(context)
        _busy.value = true
        _status.value = "Connecting…"
        io.launch {
            val r = connect(password)
            _busy.value = false
            r.onSuccess { sync(context) }
                .onFailure { e ->
                    _status.value = when (e) {
                        is java.net.UnknownHostException -> "No internet. Check Wi-Fi and try again."
                        is java.net.SocketTimeoutException -> "The connection timed out. Try again."
                        else -> e.message?.takeIf { it.isNotBlank() } ?: "Couldn't connect. Try again."
                    }
                }
        }
    }

    fun disconnect() {
        f("sync-token.txt").delete()
        _connected.value = false
        _status.value = ""
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = true
        val token = runCatching { f("sync-token.txt").readText().trim() }.getOrDefault("")
        if (token.isNotEmpty()) c.setRequestProperty("Cookie", "dig=$token")
        if (c.responseCode == 401) { c.disconnect(); throw LockedOut() }
        if (c.responseCode !in 200..299) {
            val code = c.responseCode
            val body = try { c.errorStream?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
            c.disconnect()
            val msg = Regex("\"error\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
            throw IOException(msg ?: "the computer side answered $code")
        }
        return c
    }

    private fun download(url: String, dest: File) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        val c = open(url)
        try {
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
        } finally { c.disconnect() }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private fun pruneEmpty(dir: File?, root: File) {
        var d = dir
        while (d != null && d != root && d.isDirectory && d.list().isNullOrEmpty()) { d.delete(); d = d.parentFile }
    }

    fun sync(context: SealedLightContext) {
        init(context)
        if (_busy.value) return
        if (!_connected.value) { _status.value = "Connect first."; return }
        _busy.value = true
        _status.value = "Checking…"
        io.launch {
            try {
                val list = open("$SITE/api/phone").let { c -> try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() } }
                val arr = list.getJSONArray("files")
                val want = (0 until arr.length()).map { arr.getString(it) }
                val items = list.getJSONArray("items")
                val names = (0 until items.length()).map { i -> items.getJSONObject(i).let { "${it.optString("album")} — ${it.optString("artist")}" } }
                _albums.value = names
                f("sync-albums.txt").writeText(names.joinToString("\n"))

                val root = File(context.filesDir, "shared/$MUSIC_DIR")
                val manifest = f("sync-files.txt")
                val had = if (manifest.isFile) manifest.readLines().filter { it.isNotBlank() }.toSet() else emptySet()
                val gone = had - want.toSet()
                gone.forEach { rel -> val file = File(root, rel); file.delete(); pruneEmpty(file.parentFile, root) }

                val todo = want.filter { !File(root, it).isFile }
                // Four songs at a time: most of the wait per song is setting up the download, not the download itself.
                val ok = java.util.concurrent.atomic.AtomicInteger(0)
                val bad = java.util.concurrent.atomic.AtomicInteger(0)
                val locked = java.util.concurrent.atomic.AtomicBoolean(false)
                var why: String? = null
                val lock = Any()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
                try {
                    pool.invokeAll(todo.map { rel -> java.util.concurrent.Callable {
                        if (locked.get()) return@Callable
                        try {
                            download("$SITE/api/phone/file?path=" + URLEncoder.encode(rel, "UTF-8").replace("+", "%20"), File(root, rel))
                            ok.incrementAndGet()
                        } catch (e: LockedOut) { locked.set(true) } catch (e: Exception) { bad.incrementAndGet(); synchronized(lock) { why = e.message } }
                        synchronized(lock) {
                            _status.value = "Downloading… ${ok.get() + bad.get()} of ${todo.size}"
                            // Keep the manifest current, so a sync cut short never deletes the wrong files.
                            manifest.writeText((had - gone + want.filter { File(root, it).isFile }).joinToString("\n"))
                        }
                    } })
                } finally { pool.shutdown() }
                if (locked.get()) throw LockedOut()
                val done = ok.get()
                val failed = bad.get()
                manifest.writeText(want.filter { File(root, it).isFile }.toSet().plus(had - gone).joinToString("\n"))

                lastSync = System.currentTimeMillis()
                f("sync-last.txt").writeText(lastSync.toString())
                _status.value = when {
                    failed > 0 -> "Got ${plural(done, "song")}, ${plural(failed, "song")} didn't download" + (why?.let { " ($it)" } ?: "") + "."
                    done == 0 && gone.isEmpty() -> "Up to date."
                    else -> listOfNotNull(
                        if (done > 0) "Added ${plural(done, "song")}" else null,
                        if (gone.isNotEmpty()) "removed ${plural(gone.size, "song")}" else null,
                    ).joinToString(", ").replaceFirstChar { it.uppercase() } + "."
                }
                Music.markDirty()
                Music.refresh(context)
            } catch (e: LockedOut) {
                disconnect()
                _status.value = "The password changed. Connect again."
            } catch (e: Exception) {
                _status.value = "Couldn't sync: " + (e.message?.takeIf { it.isNotBlank() } ?: "check Wi-Fi and try again")
            } finally {
                _busy.value = false
            }
        }
    }
}

/** Albums sent from the computer: connect once, then sync. */
class SyncScreen(host: SealedLightActivity) : MusicScreen(host) {
    override fun willShow() {
        super.willShow()
        PhoneSync.init(lightContext)
    }

    @Composable
    override fun Content() {
        val status by PhoneSync.status.collectAsState()
        val busy by PhoneSync.busy.collectAsState()
        val connected by PhoneSync.connected.collectAsState()
        val albums by PhoneSync.albums.collectAsState()

        Frame(
            "From computer",
            onBack = { goBack() },
            bottom = if (connected) listOf(
                LightBarButton.Text(if (busy) "SYNCING…" else "SYNC NOW", onClick = { if (!busy) PhoneSync.sync(lightContext) }),
            ) else null,
        ) {
            RowList {
                if (!connected) item {
                    ListRow(if (busy) "Connecting…" else "Connect", "Use your music :-) password") {
                        if (!busy) navigateTo({ NameEditorScreen(it, "music :-) password", submitLabel = "CONNECT", initialCaps = false) }) { pw ->
                            if (!pw.isNullOrEmpty()) PhoneSync.connectAndSync(lightContext, pw)
                        }
                    }
                }
                val line = status
                if (line.isNotEmpty()) item { ListRow(line, null, dim = true) {} }
                if (connected && albums.isEmpty() && !busy) item {
                    ListRow("Nothing sent yet", "Use Send to Phone in music :-) on your computer", dim = true) {}
                }
                items(albums) { a -> ListRow(a.substringBefore(" — "), a.substringAfter(" — ", "")) {} }
            }
        }
    }
}
