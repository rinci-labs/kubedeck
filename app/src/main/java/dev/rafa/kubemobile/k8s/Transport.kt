package dev.rafa.kubemobile.k8s

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/* ---------------------------------------------------------------------------------------------- */
/* Line streams                                                                                    */
/* ---------------------------------------------------------------------------------------------- */

/**
 * Reads the response of [call] line by line, for the endpoints that answer with an open-ended text
 * stream (logs, watch).
 *
 * The read blocks inside the socket, where a cancelled coroutine cannot reach it. So the flow
 * cancels the call itself as soon as its collector goes away, which is what unblocks the read and
 * frees the thread and the connection. [call] must come from the streaming client, which has no
 * read timeout: a source that stays quiet is waiting, not failing. The two belong together, since
 * without the cancel a quiet stream on that client would never be released.
 */
private fun lineStream(connection: KubeConnection, call: Call): Flow<String> = channelFlow {
    launch {
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) {
                    val text = runCatching { res.body.string() }.getOrDefault("")
                    throw connection.toException(res.code, res.message, text)
                }
                val source = res.body.source()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    send(line)
                }
            }
        } catch (error: IOException) {
            // Cancelling the call makes the blocked read fail. That is this flow being closed, and
            // reporting it would put an error over whatever replaced the stream.
            if (!call.isCanceled()) throw error
        }
        this@channelFlow.close()
    }
    awaitClose { call.cancel() }
}.flowOn(Dispatchers.IO)

/* ---------------------------------------------------------------------------------------------- */
/* Logs                                                                                            */
/* ---------------------------------------------------------------------------------------------- */

data class LogOptions(
    val container: String? = null,
    val tailLines: Int = 500,
    val follow: Boolean = true,
    val timestamps: Boolean = false,
    val previous: Boolean = false,
    val sinceSeconds: Long? = null,
)

object Logs {

    fun request(connection: KubeConnection, namespace: String, pod: String, options: LogOptions): Request {
        val query = buildMap {
            options.container?.takeIf { it.isNotBlank() }?.let { put("container", it) }
            put("tailLines", options.tailLines.toString())
            put("follow", options.follow.toString())
            put("timestamps", options.timestamps.toString())
            if (options.previous) put("previous", "true")
            options.sinceSeconds?.let { put("sinceSeconds", it.toString()) }
        }
        // No `Accept` header: the API server rejects `text/plain` here with
        //   406 "only the following media types are accepted: application/json,
        //        application/yaml, application/vnd.kubernetes.protobuf"
        // and answers 200 + `Content-Type: text/plain` only when the client simply does not ask.
        // The response body is already a plain-text line stream, which `stream` reads line by
        // line through `lineStream`. Do not re-add an Accept header.
        return connection.newCall("GET", "/api/v1/namespaces/$namespace/pods/$pod/log", query).request()
    }

    /**
     * Streams log lines as they arrive. A pod that logs nothing keeps the stream open for as long
     * as it is collected; cancelling the flow closes the connection at once.
     */
    fun stream(connection: KubeConnection, namespace: String, pod: String, options: LogOptions): Flow<String> =
        lineStream(connection, connection.streamingClient.newCall(request(connection, namespace, pod, options)))

    /**
     * Merges the log streams of several pods into one flow, optionally prefixing every line with
     * its pod name so a combined view stays readable.
     *
     * Each pod is followed independently: a pod whose stream ends — a container restart, a deleted
     * pod — simply contributes no further lines and never terminates the merge. A pod that fails
     * mid-stream is dropped as well; its exception is retained and rethrown only when not a single
     * line was ever produced, so an unreachable API server still surfaces its own message instead
     * of an empty pane. Cancelling the returned flow closes every underlying connection.
     */
    fun streamMerged(
        connection: KubeConnection,
        namespace: String,
        pods: List<String>,
        options: LogOptions,
        tagPodNames: Boolean,
    ): Flow<String> = channelFlow {
        val out = this
        val emitted = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val jobs = pods.map { pod ->
            launch {
                stream(connection, namespace, pod, options)
                    .catch { error ->
                        if (error is CancellationException) throw error
                        failure.compareAndSet(null, error)
                    }
                    .collect { line ->
                        emitted.set(true)
                        out.send(if (tagPodNames) "$pod | $line" else line)
                    }
            }
        }
        jobs.joinAll()
        if (!emitted.get()) failure.get()?.let { throw it }
    }.flowOn(Dispatchers.IO)
}

/* ---------------------------------------------------------------------------------------------- */
/* Exec (container shell)                                                                          */
/* ---------------------------------------------------------------------------------------------- */

sealed interface ExecOutput {
    data class Stdout(val text: String) : ExecOutput
    data class Stderr(val text: String) : ExecOutput
    data class Failure(val message: String) : ExecOutput
    data object Closed : ExecOutput
}

/**
 * `pods/exec` over the WebSocket channel protocol (v4.channel.k8s.io), as used by every API server
 * since 1.18. Channel 0 is stdin, 1 stdout, 2 stderr, 3 error, 4 resize, 255 close.
 */
class ExecSession internal constructor(
    private val socket: WebSocket,
    private val sink: Channel<ExecOutput>,
    private val command: List<String>,
    private val tty: Boolean,
) {
    /**
     * Everything the session produces, in order and without gaps, for a single collector. The flow
     * completes after [ExecOutput.Closed] or after the failure that ended the connection.
     *
     * The WebSocket listener starts delivering before the caller can collect (the server answers
     * the upgrade, then immediately sends the ERROR Status for a container with no shell, or the
     * initial prompt for a good one); the channel behind this flow holds those first frames. When
     * it is full the socket's reader waits for the collector, so heavy output is slowed down at
     * the source and no text is lost.
     */
    val output: Flow<ExecOutput> = sink.receiveAsFlow()

    val banner: String
        get() = "$ ${command.joinToString(" ")}\n"

    fun write(text: String) = write(bytes = text.toByteArray(Charsets.UTF_8))

    fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        socket.send((byteArrayOf(STDIN) + bytes).toByteString())
    }

    fun resize(columns: Int, rows: Int) {
        if (!tty) return
        val payload = buildJsonObject {
            put("Width", JsonPrimitive(columns))
            put("Height", JsonPrimitive(rows))
        }.toString()
        socket.send((byteArrayOf(RESIZE) + payload.toByteArray(Charsets.UTF_8)).toByteString())
    }

    fun close() {
        runCatching { socket.send(byteArrayOf(CLOSE).toByteString()) }
        runCatching { socket.close(1000, "client closed") }
        // Nobody reads after a close, and a full buffer must not keep the socket's reader waiting.
        sink.cancel()
    }

    internal companion object {
        /** Frames held for a collector that has not caught up before the socket's reader waits. */
        const val OUTPUT_BUFFER = 512

        const val STDIN: Byte = 0
        const val STDOUT: Byte = 1
        const val STDERR: Byte = 2
        const val ERROR: Byte = 3
        const val RESIZE: Byte = 4
        const val CLOSE: Byte = -1
    }
}

object Exec {

    private const val SUBPROTOCOL = "v4.channel.k8s.io"

    /** How long the API server gets to accept or refuse the exec before the attempt is given up. */
    private const val OPEN_TIMEOUT_MILLIS = 30_000L

    /**
     * Opens an interactive session. [onReady] fires once the server accepts the upgrade, which is
     * also when the UI should start forwarding keystrokes.
     *
     * Returns only a session the server accepted. A refusal, a server that does not answer in time
     * and a caller that is cancelled while waiting all close the socket before this throws, so no
     * shell is left running in the container without anyone holding it.
     */
    suspend fun start(
        connection: KubeConnection,
        namespace: String,
        pod: String,
        container: String?,
        command: List<String> = listOf("/bin/sh"),
        tty: Boolean = true,
        stdin: Boolean = true,
        stdout: Boolean = true,
        stderr: Boolean = true,
        onReady: () -> Unit = {},
    ): ExecSession {
        val query = buildMap {
            container?.takeIf { it.isNotBlank() }?.let { put("container", it) }
            put("stdin", stdin.toString())
            put("stdout", stdout.toString())
            put("stderr", stderr.toString())
            put("tty", tty.toString())
            command.forEach { put("command", it) }
        }
        val request = connection.newCall("GET", "/api/v1/namespaces/$namespace/pods/$pod/exec", query)
            .request()
            .newBuilder()
            .header("Sec-WebSocket-Protocol", SUBPROTOCOL)
            .build()

        val sink = Channel<ExecOutput>(ExecSession.OUTPUT_BUFFER)
        // Completes when the server accepts the upgrade, fails with whatever refused it.
        val opened = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                opened.complete(Unit)
                onReady()
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.isEmpty()) return
                val channel = data[0]
                val payload = data.copyOfRange(1, data.size)
                when (channel) {
                    ExecSession.STDOUT -> sink.deliver(ExecOutput.Stdout(String(payload, Charsets.UTF_8)))
                    ExecSession.STDERR -> sink.deliver(ExecOutput.Stderr(String(payload, Charsets.UTF_8)))
                    // The same channel reports a shell that exited normally (`"status":"Success"`);
                    // only a real failure is passed on.
                    ExecSession.ERROR -> execStatusException(String(payload, Charsets.UTF_8).trim())?.let { error ->
                        sink.deliver(ExecOutput.Failure(error.message ?: "exec failed"))
                        opened.completeExceptionally(error)
                    }
                    // The close channel doubles as a resize echo; ignore it.
                    else -> Unit
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                sink.deliver(ExecOutput.Stdout(text))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                sink.finish(ExecOutput.Closed)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                sink.finish(ExecOutput.Closed)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                // A rejected upgrade (404 route, 403 RBAC, 400 bad container) arrives here with the
                // API server's Status body. Wrapping it in a bare IOException made every such
                // failure render as "Cannot reach the API server"; keep the status instead.
                val error: IOException = if (response != null) {
                    val text = runCatching { response.body.string() }.getOrDefault("")
                    connection.toException(response.code, response.message, text)
                } else {
                    IOException(t.message ?: "exec connection failed", t)
                }
                sink.finish(ExecOutput.Failure(error.message ?: "exec failed"))
                opened.completeExceptionally(error)
            }
        }

        val webSocket = connection.streamingClient.newWebSocket(request, listener)
        // The server answers the upgrade only after it accepted the exec; a failure (forbidden,
        // pod not running, bad container) arrives first and must surface to the caller.
        try {
            withTimeoutOrNull(OPEN_TIMEOUT_MILLIS) { opened.await() }
                ?: throw IOException("Timed out waiting for the API server to open the shell")
        } catch (failure: Throwable) {
            webSocket.cancel()
            sink.cancel()
            throw failure
        }
        return ExecSession(webSocket, sink, command, tty)
    }

    /**
     * Hands one frame to the session's reader. Waits for room when the reader is behind: the
     * WebSocket thread stops reading meanwhile, which slows the sender down instead of losing text.
     * A frame for a session that was closed is discarded.
     */
    private fun Channel<ExecOutput>.deliver(output: ExecOutput) {
        trySendBlocking(output)
    }

    /** Delivers the event that ends the session; anything the socket reports after it is ignored. */
    private fun Channel<ExecOutput>.finish(output: ExecOutput) {
        trySendBlocking(output)
        close()
    }

    /**
     * The server's `ERROR` channel carries a Kubernetes `Status` object. Keep its code and reason so
     * a failed exec (no such binary, container not running) maps to an accurate message instead of
     * reading as a lost connection. Null for the `Success` status that reports a normal exit.
     */
    private fun execStatusException(text: String): KubeApiException? {
        val obj = runCatching { KubeJson.parseToJsonElement(text).jsonObject }.getOrNull()
        if ((obj?.get("status") as? JsonPrimitive)?.content == "Success") return null
        val code = (obj?.get("code") as? JsonPrimitive)?.content?.toIntOrNull() ?: 500
        val reason = (obj?.get("reason") as? JsonPrimitive)?.content.orEmpty()
        return KubeApiException(code, reason, text)
    }
}

/* ---------------------------------------------------------------------------------------------- */
/* Watch                                                                                           */
/* ---------------------------------------------------------------------------------------------- */

data class WatchEvent(val type: String, val obj: JsonObject)

object Watches {

    /**
     * Server-side watch: `?watch=true`, one JSON document per line. Cancelling the flow closes the
     * connection.
     */
    fun stream(
        connection: KubeConnection,
        resource: ApiResource,
        namespace: String?,
        resourceVersion: String? = null,
        labelSelector: String? = null,
    ): Flow<WatchEvent> {
        val query = buildMap {
            put("watch", "true")
            put("allowWatchBookmarks", "true")
            resourceVersion?.takeIf { it.isNotBlank() }?.let { put("resourceVersion", it) }
            labelSelector?.takeIf { it.isNotBlank() }?.let { put("labelSelector", it) }
        }
        // `newCall` already builds on the streaming client, as `lineStream` requires.
        return lineStream(connection, connection.newCall("GET", resource.basePath(namespace), query))
            .mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val obj = runCatching { KubeJson.parseToJsonElement(line) as? JsonObject }.getOrNull()
                    ?: return@mapNotNull null
                val type = obj.str("type") ?: return@mapNotNull null
                val payload = obj.objAt("object") ?: return@mapNotNull null
                WatchEvent(type, payload)
            }
            .flowOn(Dispatchers.IO)
    }
}

/* ---------------------------------------------------------------------------------------------- */
/* Metrics (metrics-server)                                                                        */
/* ---------------------------------------------------------------------------------------------- */

data class ResourceUsage(
    val name: String,
    val namespace: String?,
    val cpuMillis: Long?,
    val memoryBytes: Long?,
)

object Metrics {

    private val CPU_UNITS = listOf("n" to 1L, "u" to 1_000L, "m" to 1_000_000L, "" to 1_000_000_000L)

    fun parseQuantity(value: String?, isCpu: Boolean): Long? {
        if (value.isNullOrBlank()) return null
        val text = value.trim()
        if (isCpu) {
            for ((suffix, factor) in CPU_UNITS) {
                if (suffix.isNotEmpty() && !text.endsWith(suffix)) continue
                val number = text.removeSuffix(suffix).toDoubleOrNull() ?: continue
                return ((number * factor) / 1_000_000L).toLong()
            }
            return null
        }
        val factors = listOf(
            "Ki" to 1024L,
            "Mi" to 1024L * 1024,
            "Gi" to 1024L * 1024 * 1024,
            "Ti" to 1024L * 1024 * 1024 * 1024,
            "K" to 1000L,
            "M" to 1_000_000L,
            "G" to 1_000_000_000L,
            "T" to 1_000_000_000_000L,
        )
        for ((suffix, factor) in factors) {
            if (!text.endsWith(suffix)) continue
            val number = text.removeSuffix(suffix).toDoubleOrNull() ?: continue
            return (number * factor).toLong()
        }
        return text.toDoubleOrNull()?.toLong()
    }

    /**
     * Returns pod metrics keyed by `namespace/name`: those of [namespace], or of the whole cluster
     * when it is null. A screen that shows one namespace should pass it, so the reply does not
     * carry every other pod's usage.
     */
    suspend fun podMetrics(
        connection: KubeConnection,
        catalog: ApiCatalog,
        namespace: String? = null,
    ): Map<String, ResourceUsage> {
        val resource = catalog.forResource("pods", "metrics.k8s.io") ?: return emptyMap()
        val list = KubeList.from(connection.get(resource.basePath(namespace)))
        return list.items.mapNotNull { item ->
            val usage = podUsage(item) ?: return@mapNotNull null
            (usage.namespace?.let { "$it/${usage.name}" } ?: usage.name) to usage
        }.toMap()
    }

    /**
     * Returns the usage of one pod, read as a single object. Null when there is no reading: no
     * metrics-server, or a pod it has not sampled yet (too new, or not running), which it answers
     * with 404.
     */
    suspend fun podMetric(
        connection: KubeConnection,
        catalog: ApiCatalog,
        namespace: String,
        name: String,
    ): ResourceUsage? {
        val resource = catalog.forResource("pods", "metrics.k8s.io") ?: return null
        val item = try {
            connection.get("${resource.basePath(namespace)}/$name")
        } catch (error: KubeApiException) {
            if (error.isNotFound) return null
            throw error
        }
        return (item as? JsonObject)?.let { podUsage(it) }
    }

    /** One `PodMetrics` object as a reading: the sum over its containers. */
    private fun podUsage(item: JsonObject): ResourceUsage? {
        val name = item.str("metadata/name") ?: return null
        val containers = item.arrayAt("containers")?.mapNotNull { it as? JsonObject }.orEmpty()
        var cpu = 0L
        var memory = 0L
        containers.forEach { container ->
            parseQuantity(container.str("usage/cpu"), isCpu = true)?.let { cpu += it }
            parseQuantity(container.str("usage/memory"), isCpu = false)?.let { memory += it }
        }
        return ResourceUsage(name, item.str("metadata/namespace"), cpu, memory)
    }

    /**
     * Returns node metrics keyed by node name, read from `metrics.k8s.io/v1beta1/nodes`.
     *
     * Unlike a pod metric, a node metric carries its single `usage` block at the top level rather
     * than under `containers[]`, which is why this cannot reuse [podMetrics]'s shape. Empty when
     * metrics-server is absent, so callers can distinguish "no metrics" from "zero usage".
     */
    suspend fun nodeMetrics(connection: KubeConnection, catalog: ApiCatalog): Map<String, ResourceUsage> {
        val resource = catalog.forResource("nodes", "metrics.k8s.io") ?: return emptyMap()
        val list = KubeList.from(connection.get(resource.basePath(null)))
        return list.items.mapNotNull { item ->
            val name = item.str("metadata/name") ?: return@mapNotNull null
            name to ResourceUsage(
                name = name,
                namespace = null,
                cpuMillis = parseQuantity(item.str("usage/cpu"), isCpu = true),
                memoryBytes = parseQuantity(item.str("usage/memory"), isCpu = false),
            )
        }.toMap()
    }

    /**
     * Sums a set of usage readings into one total. A metric that is missing on every member stays
     * null rather than collapsing to 0, so a partial roll-up can never be mistaken for "nothing".
     */
    fun sumUsage(readings: Iterable<ResourceUsage>): ResourceUsage {
        var cpu: Long? = null
        var memory: Long? = null
        readings.forEach { usage ->
            usage.cpuMillis?.let { cpu = (cpu ?: 0L) + it }
            usage.memoryBytes?.let { memory = (memory ?: 0L) + it }
        }
        return ResourceUsage(name = "", namespace = null, cpuMillis = cpu, memoryBytes = memory)
    }
}

/* ---------------------------------------------------------------------------------------------- */
/* Generic single-object JSON access                                                               */
/* ---------------------------------------------------------------------------------------------- */

internal fun JsonObject.base64Field(path: String): ByteArray? =
    str(path)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
