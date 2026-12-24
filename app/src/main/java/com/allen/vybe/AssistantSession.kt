package com.allen.vybe

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AssistantPhase {
    OFF, STARTING, READY, LISTENING, TRANSCRIBING, UNDERSTANDING, RESOLVING,
    EXECUTING, SPEAKING, ASKING, COMPLETE, CANCELLED, ERROR, RECOVERING
}

internal data class AssistantFrame(
    val id: Long = 0, val phase: AssistantPhase = AssistantPhase.OFF,
    val text: String = "", val level: Float = 0f
)

/** No disk logging. Diagnostic transcripts exist only for opted-in debug sessions. */
internal object AssistantSession {
    private val mutable = MutableStateFlow(AssistantFrame())
    val state = mutable.asStateFlow()
    private val details = MutableStateFlow("")
    val diagnostics = details.asStateFlow()
    @Volatile private var debug = false
    private var started = 0L
    private var firstPartial = false
    private var trace = ""
    private val samples = mutableMapOf<String, ArrayDeque<Long>>()
    private var cpu = 0L
    private var network = 0L
    fun configure(context: Context) {
        debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            context.getSharedPreferences("voice", 0).getBoolean("diagnostics", false)
        if (!debug) synchronized(this) { details.value = ""; trace = ""; samples.clear() }
    }
    @Synchronized fun begin() {
        started = SystemClock.elapsedRealtime()
        firstPartial = false
        trace = ""
        if (debug) {
            cpu = android.os.Process.getElapsedCpuTime()
            network = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
        }
        mutable.value = AssistantFrame(mutable.value.id + 1, AssistantPhase.LISTENING, "Listening")
    }
    @Synchronized fun show(phase: AssistantPhase, text: String = "", level: Float = 0f) {
        val current = mutable.value
        mutable.value = AssistantFrame(current.id, phase, text, level)
        if (debug && phase != current.phase) record(phase.name, text)
    }
    @Synchronized fun partial(text: String, level: Float) {
        if (text.isNotBlank() && !firstPartial) { firstPartial = true; record("first partial", text) }
        show(AssistantPhase.LISTENING, text.ifBlank { "Listening" }, level)
    }
    @Synchronized fun record(stage: String, detail: String = "") {
        if (!debug || started == 0L) return
        val elapsed = SystemClock.elapsedRealtime() - started
        val list = samples.getOrPut(stage) { ArrayDeque() }
        if (list.size == 100) list.removeFirst()
        list.addLast(elapsed)
        trace = (trace + "$elapsed ms  $stage  " + detail.take(400) + "\n").takeLast(4000)
        val runtime = Runtime.getRuntime()
        val memory = (runtime.totalMemory() - runtime.freeMemory()) / 1048576
        val rx = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()) - network
        details.value = trace + "App CPU +${android.os.Process.getElapsedCpuTime() - cpu} ms, heap $memory MiB, RX +$rx B\n" +
            samples.entries.joinToString("\n") { (name, values) ->
                val sorted = values.sorted()
                fun p(percent: Int) = sorted[(sorted.size * percent + 99) / 100 - 1]
                "$name n=${values.size} median ${p(50)} ms p95 ${p(95)} ms"
            }
    }
}
