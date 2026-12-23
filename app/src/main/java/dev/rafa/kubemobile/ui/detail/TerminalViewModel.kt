package dev.rafa.kubemobile.ui.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.Exec
import dev.rafa.kubemobile.k8s.ExecOutput
import dev.rafa.kubemobile.k8s.ExecSession
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.str
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.toUiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Scrollback kept in memory; beyond this the oldest lines are dropped. */
const val TERMINAL_SCROLLBACK = 2000

/** How often output reaches the screen while the shell is printing. */
private const val PUBLISH_INTERVAL_MILLIS = 50L

/** Output chunks that may wait for the next screen update before the session is held back. */
private const val PENDING_OUTPUT_CHUNKS = 256

val SHELL_OPTIONS = listOf("/bin/sh", "/bin/bash", "/bin/ash")

enum class TerminalStatus { IDLE, CONNECTING, OPEN, CLOSED, FAILED }

data class TerminalUiState(
    val status: TerminalStatus = TerminalStatus.IDLE,
    val lines: List<String> = emptyList(),
    val pendingInput: String = "",
    val container: String? = null,
    val containers: List<String> = emptyList(),
    val shell: String = SHELL_OPTIONS.first(),
    val tty: Boolean = true,
    val error: UiError? = null,
    /** The command line of the session the server accepted; blank until it accepts one. */
    val banner: String = "",
)

/**
 * Everything a session has shown so far: the whole scrollback, and how the session ended if it
 * did. Each frame replaces the one before it, so a screen that is behind can skip to the newest.
 */
private class TerminalFrame(
    val lines: List<String>,
    val failure: String?,
    val closed: Boolean,
)

class TerminalViewModel(
    private val app: AppViewModel,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(TerminalUiState())
    val state: StateFlow<TerminalUiState> = _state.asStateFlow()

    private var session: ExecSession? = null
    private var connectJob: Job? = null
    private var collectJob: Job? = null
    private var namespace: String = ""
    private var pod: String = ""

    fun start(namespace: String, pod: String, initialContainer: String?) {
        // Once a session was asked for, only the user starts another: showing the screen again
        // (a rotation, say) must neither open a second shell while the first is still connecting
        // nor wipe the transcript of one that has ended.
        val sameTarget = this.namespace == namespace && this.pod == pod
        if (sameTarget && _state.value.status != TerminalStatus.IDLE) return
        this.namespace = namespace
        this.pod = pod
        _state.value = _state.value.copy(
            container = savedState.get<String>(KEY_CONTAINER) ?: initialContainer,
            shell = savedState.get<String>(KEY_SHELL) ?: SHELL_OPTIONS.first(),
            tty = savedState.get<Boolean>(KEY_TTY) ?: true,
        )
        loadContainers()
        connect()
    }

    private fun loadContainers() {
        val current = app.session ?: return
        val pods = app.catalog.forResource("pods", "") ?: return
        viewModelScope.launch {
            runCatching { app.repository.get(current, pods, pod, namespace) }
                .onSuccess { body ->
                    val names = body.arrayAt("spec/containers")
                        ?.mapNotNull { (it as? JsonObject)?.str("name") }
                        .orEmpty()
                    _state.value = _state.value.copy(
                        containers = names,
                        container = _state.value.container?.takeIf { it in names } ?: names.firstOrNull(),
                    )
                }
        }
    }

    fun connect() {
        val current = app.session ?: run {
            _state.value = _state.value.copy(
                status = TerminalStatus.FAILED,
                error = missingCluster(),
                lines = emptyList(),
                banner = "",
            )
            return
        }
        close(reason = null)
        _state.value = _state.value.copy(
            status = TerminalStatus.CONNECTING,
            error = null,
            lines = emptyList(),
            banner = "",
        )
        val container = _state.value.container
        val shell = _state.value.shell
        val tty = _state.value.tty
        // Kept so that leaving, or asking for another session, cancels the attempt; `Exec.start`
        // then closes the socket it was waiting on.
        connectJob = viewModelScope.launch {
            runCatchingCancellable {
                Exec.start(
                    connection = current.connection,
                    namespace = namespace,
                    pod = pod,
                    container = container,
                    command = listOf(shell),
                    tty = tty,
                    stdin = true,
                    stdout = true,
                    stderr = true,
                )
            }
                .onSuccess { created ->
                    session = created
                    _state.value = _state.value.copy(
                        status = TerminalStatus.OPEN,
                        banner = created.banner,
                    )
                    collect(created)
                }
                .onFailure { error ->
                    _state.value = _state.value.copy(
                        status = TerminalStatus.FAILED,
                        error = error.toUiError(),
                    )
                }
        }
    }

    private fun collect(created: ExecSession) {
        collectJob?.cancel()
        collectJob = viewModelScope.launch {
            frames(created.output).collect { frame ->
                val current = _state.value
                _state.value = when {
                    frame.failure != null -> current.copy(
                        lines = frame.lines,
                        status = TerminalStatus.FAILED,
                        error = UiError(R.string.error_generic_title, frame.failure, frame.failure),
                    )

                    frame.closed && current.status == TerminalStatus.OPEN -> current.copy(
                        lines = frame.lines,
                        status = TerminalStatus.CLOSED,
                    )

                    else -> current.copy(lines = frame.lines)
                }
            }
        }
    }

    /**
     * Turns a session's output into scrollback, away from the main thread: chunks are gathered for
     * a moment, split into lines, and the scrollback is copied once per batch rather than once per
     * chunk. The session is read at the pace this keeps up with, so a large `cat` loses nothing.
     */
    private fun frames(output: Flow<ExecOutput>): Flow<TerminalFrame> = flow {
        val scrollback = TerminalScrollback(TERMINAL_SCROLLBACK)
        var failure: String? = null
        var closed = false
        output.batched(PUBLISH_INTERVAL_MILLIS, PENDING_OUTPUT_CHUNKS).collect { batch ->
            batch.forEach { chunk ->
                when (chunk) {
                    is ExecOutput.Stdout -> scrollback.append(chunk.text)
                    is ExecOutput.Stderr -> scrollback.append(chunk.text)
                    is ExecOutput.Failure -> {
                        failure = chunk.message
                        // After output, the reason goes under it on a line of its own, not glued
                        // to the prompt the shell left open. With no output there is nothing to
                        // read back, and the screen shows the reason in its empty state instead.
                        if (!scrollback.isEmpty) {
                            scrollback.append(if (scrollback.opensLine) chunk.message else "\n${chunk.message}")
                        }
                    }

                    ExecOutput.Closed -> closed = true
                }
            }
            // A session that has printed nothing has no lines, not one empty line: the screen
            // tells the two apart.
            emit(TerminalFrame(if (scrollback.isEmpty) emptyList() else scrollback.lines(), failure, closed))
        }
    }.flowOn(Dispatchers.Default).conflate()

    fun setInput(value: String) {
        _state.value = _state.value.copy(pendingInput = value)
        savedState[KEY_INPUT] = value
    }

    /** Sends the typed command with a newline, exactly like pressing Enter in a shell. */
    fun submit() {
        val text = _state.value.pendingInput
        if (text.isEmpty()) {
            send("\n")
        } else {
            send("$text\n")
        }
        setInput("")
    }

    fun send(text: String) {
        val active = session ?: return
        runCatching { active.write(text) }
            .onFailure { app.notify(it.message ?: "Send failed") }
    }

    fun sendControl(control: Char) {
        send(control.toString())
    }

    fun setContainer(container: String) {
        savedState[KEY_CONTAINER] = container
        _state.value = _state.value.copy(container = container)
        connect()
    }

    fun setShell(shell: String) {
        savedState[KEY_SHELL] = shell
        _state.value = _state.value.copy(shell = shell)
        connect()
    }

    fun setTty(value: Boolean) {
        savedState[KEY_TTY] = value
        _state.value = _state.value.copy(tty = value)
        connect()
    }

    fun onResize(columns: Int, rows: Int) {
        session?.resize(columns, rows)
    }

    fun disconnect() {
        close(reason = "Session closed by the user")
    }

    private fun close(reason: String?) {
        connectJob?.cancel()
        connectJob = null
        collectJob?.cancel()
        collectJob = null
        runCatching { session?.close() }
        session = null
        if (reason != null) {
            _state.value = _state.value.copy(
                status = TerminalStatus.CLOSED,
                lines = _state.value.lines + reason,
            )
        }
    }

    private fun missingCluster(): UiError {
        val text = app.getApplication<android.app.Application>().getString(R.string.error_missing_cluster)
        return UiError(R.string.error_missing_cluster, text, null)
    }

    override fun onCleared() {
        close(reason = null)
        super.onCleared()
    }

    companion object {
        private const val KEY_CONTAINER = "terminal.container"
        private const val KEY_SHELL = "terminal.shell"
        private const val KEY_TTY = "terminal.tty"
        private const val KEY_INPUT = "terminal.input"
    }
}
