package dev.dwind.motion

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@UnstableApi
class Session(val entry: Entry, val engine: Engine)

// Disk writes are serialized and outlive individual screens; checkpoints run on the main
// dispatcher because DataStore owns its own IO layer.
private object DiskQueue {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val lock = Mutex()
}

/**
 * Single source of truth for the open session. The UI never touches ExoPlayer directly:
 * it edits [Study] copies through [edit] and reads derived state from [Engine.transport].
 */
@UnstableApi
class MotionModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    val library = Library(app)
    private val _session = MutableStateFlow<Session?>(null)
    val session = _session.asStateFlow()
    private val _study = MutableStateFlow(Study())
    val study = _study.asStateFlow()
    val message = MutableStateFlow<Int?>(null)
    val loading = MutableStateFlow(false)
    val history = library.history.catch { report(it); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private var opening: Job? = null
    private var checkpoint: Job? = null

    init {
        write { if (library.takeRecoveryNotice()) message.value = R.string.adjusted }
        // Restores the viewer after process death without auto-playing.
        saved.get<String>("uri")?.let { open(it.toUri()) }
    }

    fun open(uri: Uri) {
        close()
        loading.value = true
        opening = viewModelScope.launch {
            try {
                val record = DiskQueue.lock.withLock {
                    withContext(Dispatchers.IO) {
                        try {
                            getApplication<Application>().contentResolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (e: SecurityException) {
                            Log.i(TAG, "Provider issued temporary access")
                        }
                        val name = library.resolve(uri)
                        val previous = try {
                            library.read(uri.toString())
                        } catch (e: java.io.IOException) {
                            report(e); null
                        }
                        (previous ?: Entry(uri.toString(), name, 0))
                            .copy(name = name, opened = System.currentTimeMillis(), visible = true)
                    }
                }
                if (record.repaired) message.value = R.string.adjusted
                val engine = Engine(getApplication(), uri, record.study, { code -> playbackError(code) }, {
                    // Media engine repaired stale points itself; mirror it into UI state.
                    _session.value?.engine?.let { active ->
                        viewModelScope.launch {
                            yield()
                            if (session.value?.engine === active) _study.value = active.study
                        }
                    }
                    message.value = R.string.adjusted
                })
                _study.value = record.study
                _session.value = Session(record, engine)
                saved["uri"] = uri.toString()
                persist()
                checkpoint = viewModelScope.launch {
                    while (isActive) {
                        delay(5000)
                        if (engine.player.isPlaying) persist()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Open failed", e)
                saved.remove<String>("uri")
                message.value = R.string.file_missing
            } finally {
                loading.value = false
            }
        }
    }

    private fun playbackError(code: Int) {
        message.value = when (code) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> R.string.file_missing
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> R.string.codec_error
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> R.string.format_error
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> R.string.decode_error
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> R.string.audio_error
            else -> R.string.play_error
        }
    }

    /** Applies a user edit to the engine and mirrors the result; [save] controls persistence. */
    fun edit(value: Study, save: Boolean = true) {
        val e = session.value?.engine ?: return
        e.configure(value)
        _study.value = e.study
        if (save) persist()
    }

    fun mark(mark: Mark, position: Long?) {
        val e = session.value?.engine ?: return
        val points = e.study.points.with(mark, position)
        val issue = points.validate(e.transport.value.duration)
        if (issue != null) {
            message.value = if (issue == PointError.TOO_SHORT) R.string.point_short else R.string.point_order
            return
        }
        edit(e.study.copy(points = points, repeat = e.study.repeat && points.loop(e.transport.value.duration, true) != null))
    }

    /** Toggling loop with exactly one of A/D set explains which point is missing. */
    fun toggleLoop() {
        val e = session.value?.engine ?: return
        val points = e.study.points
        if (!e.study.repeat && (points.a == null) != (points.d == null)) {
            message.value = if (points.a == null) R.string.need_a else R.string.need_d
        } else edit(e.study.copy(repeat = !e.study.repeat))
    }

    fun persist() {
        val s = session.value ?: return
        val entry = s.entry.copy(
            study = s.engine.snapshot(),
            duration = s.engine.transport.value.duration.takeIf { it > 0 } ?: s.entry.duration
        )
        write { library.write(entry) }
    }

    fun write(action: suspend () -> Unit) {
        DiskQueue.scope.launch {
            try {
                DiskQueue.lock.withLock { action() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(e)
            }
        }
    }

    private fun report(e: Throwable) {
        Log.w(TAG, "Persistence failed", e)
        message.value = R.string.save_error
    }

    /** Called when the app goes to the background: finish scrubbing, pause, save. */
    fun background() {
        session.value?.engine?.let { it.endScrub(false); it.pause(); persist() }
    }

    fun close() {
        opening?.cancel()
        checkpoint?.cancel()
        persist()
        val old = session.value
        _session.value = null
        old?.engine?.close()
        saved.remove<String>("uri")
        loading.value = false
    }

    override fun onCleared() = close()

    companion object {
        private const val TAG = "DWindMotion"
    }
}
