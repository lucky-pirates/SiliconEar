package app.siliconear

import android.content.Context
import app.siliconear.model.ModelStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Model installation in the background (copying and checking gigabytes takes tens of seconds), one at a time.
 * The app's screen observes the state. Runs on a thread in the app process – it finishes while the app is open.
 */
object Installer {
    sealed interface State {
        data object Idle : State
        data class Running(val label: String, val done: Long, val total: Long, val file: String) : State
        data class Finished(val message: String, val ok: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    /** Changes after every change of installed models (the screen reloads them). */
    val revision = MutableStateFlow(0)
    @Volatile private var cancel = false

    val busy get() = _state.value is State.Running

    fun cancel() { cancel = true }

    fun dismiss() { if (!busy) _state.value = State.Idle }

    /** Installation from [src] (e.g. a folder picked by the user). */
    @Synchronized
    fun install(c: Context, src: ModelStore.Source) {
        if (busy) return
        val app = c.applicationContext
        cancel = false
        _state.value = State.Running(app.getString(R.string.inst_looking), 0, 0, "")
        Thread({
            val result = runCatching {
                val m = ModelStore.identify(app, src) ?: error(app.getString(R.string.inst_unknown, src.label))
                ModelStore.install(app, src, m, progress = { done, total, file ->
                    _state.value = State.Running(m.name, done, total, file)
                }, cancelled = { cancel })
                if (Prefs.activeModel(app) == null) Prefs.setActiveModel(app, m.id)
                m
            }
            _state.value = result.fold(
                { State.Finished(app.getString(R.string.inst_done, it.name), true) },
                { State.Finished(if (it is ModelStore.Cancelled) app.getString(R.string.inst_cancelled) else app.getString(R.string.inst_failed, it.message), false) },
            )
            revision.value++
        }, "siliconear-install").start()
    }

    /** Installs models pushed over adb when the app starts. */
    fun runStartup(c: Context, block: () -> Unit) {
        _state.value = State.Running(c.getString(R.string.inst_checking), 0, 0, "")
        Thread({
            runCatching(block).onFailure { android.util.Log.w("SiliconEar", "model installation failed", it) }
            _state.value = State.Idle
            revision.value++
        }, "siliconear-install").start()
    }
}
