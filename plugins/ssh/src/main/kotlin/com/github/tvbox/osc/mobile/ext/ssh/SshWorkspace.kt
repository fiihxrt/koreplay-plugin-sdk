package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

internal class SshWorkspace(private val context: Context) {
    private val store = HostStore(context)
    var hosts by mutableStateOf(store.load())
        private set
    var selectedHost by mutableStateOf<String?>(null)
    val tabs = mutableStateListOf<SshTab>()
    var active by mutableStateOf<SshTab?>(null)
    var credentialsFor by mutableStateOf<HostProfile?>(null)
    val pulses = HostPulseController(HostPasswords(context), store)
    private val snippetStore = SnippetStore(context)
    var snippets by mutableStateOf(snippetStore.load())
        private set

    var libraryError by mutableStateOf<String?>(null)

    private val passwords = HostPasswords(context)
    private val oneTimePasswords = mutableMapOf<String, Pair<HostProfile, ByteArray>>()
    var editRequest by mutableStateOf<String?>(null)

    private fun sameLogin(a: HostProfile, b: HostProfile) = a.id == b.id && a.port == b.port &&
        a.user == b.user && hostKey(a.host) == hostKey(b.host)

    private fun forgetOneTime(id: String) {
        oneTimePasswords.remove(id)?.second?.let { java.util.Arrays.fill(it, 0.toByte()) }
    }

    fun hasSavedPassword(profile: HostProfile): Boolean = try {
        passwords.has(profile)
    } catch (_: Exception) {
        libraryError = "无法检查本机保存的密码，请检查应用存储后重试"
        false
    }

    fun save(profile: HostProfile) {
        try {
            store.save(profile)
            hosts = store.load()
            selectedHost = profile.id
        } catch (e: Exception) { libraryError = "保存主机资料失败" }
    }

    fun saveCredentials(profile: HostProfile, input: String, persist: Boolean): Boolean {
        val previous = hosts.firstOrNull { it.id == profile.id }
        val secret = input.toByteArray(Charsets.UTF_8)
        try {
            if (previous != null && !sameLogin(previous, profile)) {
                passwords.remove(previous)
                forgetOneTime(previous.id)
            }
            if (!persist) passwords.remove(profile)
            else if (secret.isNotEmpty()) passwords.set(profile, secret)
            store.save(profile)
            forgetOneTime(profile.id)
            if (!persist && secret.isNotEmpty()) oneTimePasswords[profile.id] = profile to secret.copyOf()
            hosts = store.load()
            selectedHost = profile.id
            return true
        } catch (_: Exception) {
            libraryError = "主机资料或本机密码未能保存，请检查设备的私有存储后重试"
            return false
        } finally { java.util.Arrays.fill(secret, 0.toByte()) }
    }

    fun remove(profile: HostProfile) {
        try {
            passwords.remove(profile)
            forgetOneTime(profile.id)
            store.remove(profile.id)
            hosts = store.load()
            if (selectedHost == profile.id) selectedHost = null
        } catch (_: Exception) { libraryError = "删除主机资料或本机密码失败，请重试" }
    }

    fun addSnippet(label: String, command: String) {
        snippets = snippets + CommandSnippet(java.util.UUID.randomUUID().toString(), label.trim(), command.trim())
        snippetStore.save(snippets)
    }

    fun removeSnippet(id: String) {
        snippets = snippets.filterNot { it.id == id }
        snippetStore.save(snippets)
    }

    fun refreshPulses() = pulses.refresh(hosts, tabs)

    fun edit(profile: HostProfile) {
        active = null
        selectedHost = profile.id
        editRequest = profile.id
    }

    fun open(profile: HostProfile) {
        val tab = tabs.find { sameLogin(it.profile, profile) }
        if (tab != null) {
            active = tab
            if (tab.busy || tab.online || tab.pendingKey != null || tab.blockedKey != null) return
        }
        reconnect(profile)
    }

    fun reconnect(profile: HostProfile) {
        val temporary = oneTimePasswords.remove(profile.id)
        val password = try {
            if (temporary != null && sameLogin(temporary.first, profile)) temporary.second
            else {
                temporary?.second?.let { java.util.Arrays.fill(it, 0.toByte()) }
                passwords.get(profile)
            }
        } catch (_: Exception) {
            libraryError = "无法读取这台主机的已保存密码，请在编辑主机中重新填写"
            edit(profile)
            return
        }
        if (password == null) credentialsFor = profile else connect(profile, password)
    }

    fun connect(profile: HostProfile, password: ByteArray) {
        credentialsFor = null
        val tab = tabs.find { sameLogin(it.profile, profile) } ?: SshTab(profile, store, context.applicationContext).also(tabs::add)
        active = tab
        tab.connect(password)
    }
    fun disconnect(tab: SshTab) {
        tab.close()
        tabs.remove(tab)
        if (active === tab) active = tabs.lastOrNull()
    }
    fun close() {
        oneTimePasswords.values.forEach { java.util.Arrays.fill(it.second, 0.toByte()) }
        oneTimePasswords.clear()
        tabs.forEach { it.close() }
        tabs.clear()
        active = null
        credentialsFor = null
        pulses.close()
    }
}

internal class SshTab(val profile: HostProfile, private val store: HostStore, private val context: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    @Volatile private var transport: SftpConnection? = null
    private var pendingPassword: ByteArray? = null
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var pendingKey by mutableStateOf<ServerKey?>(null)
        private set
    var blockedKey by mutableStateOf<ChangedServer?>(null)
        private set
    var listing by mutableStateOf<RemoteListing?>(null)
        private set
    var document by mutableStateOf<TextDocument?>(null)
        private set
    var draft by mutableStateOf("")
    var media by mutableStateOf<Pair<String, String>?>(null)
    var online by mutableStateOf(false)
        private set

    val editorSession = EditorSession()
    var section by mutableStateOf(HostSection.FILES)
    var docker by mutableStateOf<DockerClient?>(null)
        private set
    var terminal by mutableStateOf<TerminalSession?>(null)
        private set
    var showUploads by mutableStateOf(false)
    var changedDirectory by mutableStateOf<String?>(null)
        private set
    val uploads = UploadQueue(context, onPublished = { directory ->
        main.post { if (!closed && listing?.path == directory) changedDirectory = directory }
    }) { requireTransport().newSftpChannel() }
    val downloads = DownloadQueue(context) { requireTransport().newSftpChannel() }
    private val sampler = Executors.newSingleThreadExecutor()
    var metrics by mutableStateOf<ServerMetrics?>(null)
        private set
    var sampling by mutableStateOf(false)
        private set
    var metricsError by mutableStateOf<String?>(null)
        private set

    private val snippetWorker = Executors.newSingleThreadExecutor()
    var snippetRunning by mutableStateOf(false)
        private set
    var snippetResult by mutableStateOf<SnippetResult?>(null)
        private set
    var snippetError by mutableStateOf<String?>(null)
        private set

    fun clearSnippetResult() {
        snippetResult = null
        snippetError = null
    }

    private fun requireTransport() = transport ?: throw java.io.IOException("SSH 会话已断开")

    fun checkConnection() {
        if (online && transport?.connected != true) {
            online = false
            terminal?.hostDisconnected()
            error = "SSH 会话已断开，请重新连接"
        }
    }

    fun sample() {
        val client = transport ?: return
        if (sampling || !online || closed) return
        sampling = true
        metricsError = null
        sampler.execute {
            val result = runCatching { readServerMetrics(client.activeSession()) }
            main.post {
                if (!closed && client === transport) {
                    sampling = false
                    result.onSuccess { metrics = it }.onFailure { metricsError = it.message ?: "读取主机指标失败" }
                    checkConnection()
                }
            }
        }
    }

    fun runSnippet(command: String) {
        val client = transport ?: return
        if (snippetRunning || closed || !online) return
        snippetRunning = true
        snippetError = null
        snippetResult = null
        snippetWorker.execute {
            val result = runCatching { runSnippetCommand(client.activeSession(), command) }
            main.post {
                if (!closed) {
                    snippetRunning = false
                    result.onSuccess { snippetResult = it }.onFailure { snippetError = it.message ?: "命令执行失败" }
                    checkConnection()
                }
            }
        }
    }

    private fun <T> run(operation: () -> T, success: (T) -> Unit, failed: (Exception) -> Unit = ::report) {
        if (busy || closed) return
        busy = true
        error = null
        worker.execute {
            try {
                val value = operation()
                main.post { if (!closed) { busy = false; success(value) } }
            } catch (ex: Exception) {
                main.post { if (!closed) { busy = false; failed(ex) } }
            }
        }
    }
    private fun report(ex: Exception) {
        online = transport?.connected == true
        error = when {
            ex is SocketTimeoutException -> "连接超时，请检查地址、端口和网络"
            ex.message?.contains("Auth fail", true) == true -> "身份验证失败，请检查账号、密码及服务器的密码登录设置"
            ex.message?.contains("algorithm negotiation", true) == true -> "服务器和客户端没有共同支持的 SSH 算法"
            ex is java.net.UnknownHostException -> "无法解析主机名"
            ex is java.net.ConnectException -> "无法连接服务器，请检查端口和服务状态"
            else -> ex.message?.take(180)?.takeIf(String::isNotBlank) ?: "操作失败，请检查连接及文件权限"
        }
    }
    fun connect(password: ByteArray) {
        if (busy || closed) { java.util.Arrays.fill(password, 0.toByte()); return }
        pendingPassword?.let { java.util.Arrays.fill(it, 0.toByte()) }
        pendingPassword = password
        pendingKey = null
        blockedKey = null
        sampling = false
        docker = null
        terminal?.close()
        terminal = null
        val client = SftpConnection()
        val old = transport
        transport = client
        val attemptPassword = password.copyOf()
        run({
            old?.close()
            val listing = client.connect(profile, store.fingerprint(profile.host, profile.port), attemptPassword)
            listing to DockerClient(client.activeSession())
        }, { result ->
            forgetPassword()
            terminal = TerminalSession()
            docker = result.second
            online = true
            listing = result.first
        }, { ex ->
            online = false
            when (ex) {
                is UnknownServer -> pendingKey = ex.key
                is ChangedServer -> { forgetPassword(); blockedKey = ex }
                else -> { forgetPassword(); report(ex) }
            }
        })
    }
    fun ensureTerminalStarted() {
        val current = terminal ?: return
        val client = transport ?: return
        val session = try { client.activeSession() } catch (_: java.io.IOException) {
            current.hostDisconnected()
            checkConnection()
            return
        }
        current.start(session)
    }
    fun acceptKey() {
        val key = pendingKey ?: return
        val password = pendingPassword ?: return
        if (!store.trustFirst(profile.host, profile.port, key.fingerprint)) {
            forgetPassword(); pendingKey = null; error = "主机指纹未能保存或已变更，连接已停止"; return
        }
        pendingPassword = null
        connect(password)
    }
    private fun forgetPassword() { pendingPassword?.let { java.util.Arrays.fill(it, 0.toByte()) }; pendingPassword = null }

    fun list(path: String) { val client = transport ?: return; run({ client.list(path) }, { listing = it }) }
    fun refreshChangedDirectory() {
        val directory = changedDirectory ?: return
        if (busy || !online || section != HostSection.FILES || document != null) return
        changedDirectory = null
        if (listing?.path == directory) list(directory)
    }

    fun createFile(name: String, completed: () -> Unit) {
        val client = transport ?: return
        val directory = listing?.path ?: return
        run({ client.makeFile(directory, name) }, { created ->
            completed()
            editorSession.reset()
            document = created
            draft = created.text
            changedDirectory = directory
        })
    }

    fun changeEntry(file: RemoteFile?, name: String, completed: () -> Unit) {
        val client = transport ?: return
        val directory = listing?.path ?: return
        run({
            if (file == null) client.makeDirectory(directory, name) else client.rename(file, name)
        }, {
            completed()
            list(directory)
        })
    }
    fun open(file: RemoteFile) {
        val client = transport ?: return
        when {
            file.kind == RemoteKind.DIRECTORY -> list(file.path)
            file.kind != RemoteKind.FILE -> error = "请选择普通文件或目录，符号链接和设备文件不直接打开"
            isRemoteVideo(file.name) -> run({ client.cacheVideo(context, file) }, { media = file.name to it })
            else -> run({ client.readText(file.path) }, { editorSession.reset(); document = it; draft = it.text })
        }
    }
    val dirty: Boolean get() = document?.text?.let { it != draft } == true
    fun save() {
        val original = document ?: return
        val client = transport ?: return
        val content = draft
        run({ client.save(original, content) }, { document = it })
    }
    fun closeDocument() {
        if (busy) return
        editorSession.reset()
        document = null; draft = ""; error = null
    }
    fun close() {
        if (closed) return
        closed = true
        editorSession.reset()
        forgetPassword(); pendingKey = null; media = null; draft = ""; document = null
        val client = transport
        transport = null
        terminal?.close()
        terminal = null
        snippetWorker.shutdownNow()
        uploads.close()
        downloads.close()
        sampler.shutdownNow()
        worker.shutdownNow()
        if (client != null) Thread({ client.close() }, "SSH disconnect").start()
    }
}
