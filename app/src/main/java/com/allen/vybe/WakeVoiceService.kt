package com.allen.vybe

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.vosk.Model
import org.vosk.Recognizer
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

data class WakeVoiceState(val enabled: Boolean=false,val status: String="Off",val heard: String="")

/** Explicitly enabled, local-only recognition. No audio files or remote audio requests. */
class WakeVoiceService: Service() {
    companion object {
        private val mutableState=MutableStateFlow(WakeVoiceState())
        val state=mutableState.asStateFlow()
        const val STOP="com.allen.vybe.voice.STOP"
        const val ARM="com.allen.vybe.voice.ARM"
        private var active: WakeVoiceService? = null
        fun respond(message: String, followUp: Boolean = false, essential: Boolean = false) { active?.speak(message, followUp, essential) }
        fun cancel() {
            active?.apply {
                sequence.incrementAndGet()
                armRequested.set(false)
                resetRequested.set(true)
                waitingForTitle = false
                utterance++
                speaker?.stop()
                main.removeCallbacks(finishSpeech)
                finishSpeech.run()
            }
        }
        private const val CHANNEL="vybe_voice"
        private const val NOTIFICATION=904
    }
    private var speaker: android.speech.tts.TextToSpeech? = null
    private var speechReady = false
    private var cue: ToneGenerator? = null
    private var utterance = 0
    @Volatile private var speaking = false
    private var promptId: String? = null
    private val finishSpeech = Runnable {
        speaking = false
        (application as MuseApplication).music.wakeListening(false)
    }

    private fun prepareFeedback() {
        active = this
        cue = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 32) }.getOrNull()
        speaker = runCatching {
            android.speech.tts.TextToSpeech(this) { status ->
                main.post {
                    val engine = speaker ?: return@post
                    if (!running || status != android.speech.tts.TextToSpeech.SUCCESS) return@post
                    val local = engine.voices.orEmpty().filter {
                        it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                            "notInstalled" !in it.features.orEmpty()
                    }.maxByOrNull { it.quality } ?: return@post
                    speechReady = engine.setVoice(local) == android.speech.tts.TextToSpeech.SUCCESS
                    engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) = complete(id, true)
                        override fun onError(id: String?) = complete(id)
                        private fun complete(id: String?, success: Boolean = false) {
                            main.post {
                                if (running && id == utterance.toString()) {
                                    if (success && id == promptId) {
                                        waitingForTitle = true
                                        armRequested.set(true)
                                    }
                                    main.removeCallbacks(finishSpeech)
                                    main.postDelayed(finishSpeech, 180)
                                }
                            }
                        }
                    })
                }
            }
        }.getOrNull()
    }

    private fun speak(message: String, followUp: Boolean, essential: Boolean = false) {
        if (!running) return
        val style = prefs.getInt("style", 1)
        if (!speechReady || !prefs.getBoolean("feedback", true) || style >= 3 ||
            style == 2 && !essential && !followUp && !message.endsWith("?") && !message.contains("couldn't", true)) {
            if (followUp) { waitingForTitle = true; armRequested.set(true) }
            return
        }
        val engine = speaker ?: return
        speaking = true
        (application as MuseApplication).music.wakeListening(true)
        main.removeCallbacks(finishSpeech)
        main.postDelayed(finishSpeech, 10000)
        val id = (++utterance).toString()
        promptId = id.takeIf { followUp }
        val params = Bundle().apply {
            putFloat(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_VOLUME, prefs.getFloat("responseVolume", .75f))
        }
        val result = engine.speak(message.take(180), android.speech.tts.TextToSpeech.QUEUE_FLUSH, params, id)
        if (result == android.speech.tts.TextToSpeech.ERROR) {
            main.removeCallbacks(finishSpeech)
            finishSpeech.run()
        }
    }

    private val inference = Executors.newSingleThreadScheduledExecutor()
    private val whisper = WhisperEngine()
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    private var idleRelease: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var waitingForTitle = false

    private fun dispatch(command: String, audio: ShortArray?, answer: Boolean) {
        val ticket = sequence.incrementAndGet()
        fun deliver(text: String, alternative: String? = null) {
            main.post {
                if (running && sequence.get() == ticket) {
                    update("Say Hey Music, then a command", text)
                    (application as MuseApplication).music.handleRecognized(text, alternative)
                }
            }
        }
        if (audio == null) { if (command.isNotBlank()) deliver(command); return }
        AssistantSession.show(AssistantPhase.TRANSCRIBING, command)
        update("Recognizing title on this phone...", command)
        inference.execute {
            if (!running || ticket != sequence.get()) { audio.fill(0); return@execute }
            idleRelease?.cancel(false)
            val result = try {
                kotlinx.coroutines.runBlocking { whisper.transcribe(this@WakeVoiceService, audio) }
            } catch (_: Exception) { null }
              catch (_: LinkageError) { null }
            finally { audio.fill(0) }
            if (running && ticket == sequence.get()) {
                AssistantSession.record("Whisper", result.orEmpty())
                val selected = chooseTitle(command, result, answer)
                deliver(selected, alternateTitle(selected, command, result))
            }
            if (!inference.isShutdown) idleRelease = inference.schedule(
                { whisper.close() }, 45L, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    private val worker=Executors.newSingleThreadExecutor { task ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT); task.run() }, "offline-voice")
    }
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var running=false
    @Volatile private var recorder: AudioRecord?=null
    private var started=false
    private val prefs by lazy { getSharedPreferences("voice", 0) }
    private val resetRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private val armRequested=java.util.concurrent.atomic.AtomicBoolean(false)
    override fun onBind(intent: Intent?)=null
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        if(intent?.action==STOP){stopSelf();return START_NOT_STICKY}
        if(intent?.action==ARM&&started){armRequested.set(true);return START_NOT_STICKY}
        if(started)return START_NOT_STICKY
        if(ContextCompat.checkSelfPermission(this,Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){stopSelf();return START_NOT_STICKY}
        started=true;running=true
        AssistantSession.configure(this)
        AssistantSession.show(AssistantPhase.STARTING)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Hey Music microphone",NotificationManager.IMPORTANCE_LOW))
        if(Build.VERSION.SDK_INT>=30)startForeground(NOTIFICATION,notification("Preparing offline voice…"),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIFICATION,notification("Preparing offline voice…"))
        update("Preparing offline voice…")
        prepareFeedback()
        worker.execute { listen() }
        return START_NOT_STICKY
    }
    private fun notification(status: String): Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,WakeVoiceService::class.java).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Hey Music · microphone on").setContentText(status).setContentIntent(open)
            .setOngoing(true).setSilent(true).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop listening",stop).build()
    }
    private fun update(status: String,heard: String=mutableState.value.heard) {
        main.post {
            if(running){mutableState.value=WakeVoiceState(true,status,heard);getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification(status))}
        }
    }
    private fun modelDirectory(): File {
        val root=File(filesDir,"voice-model-v1")
        val model=File(root,"vosk-model-small-en-us-0.15")
        val ready=File(root,"ready")
        if(ready.exists())return model
        root.mkdirs()
        ZipInputStream(assets.open("voice/vosk-model-small-en-us-0.15.zip")).use { zip ->
            while(running){
                val entry=zip.nextEntry?:break
                val file=File(root,entry.name)
                require(file.canonicalPath.startsWith(root.canonicalPath+File.separator))
                if(entry.isDirectory)file.mkdirs() else {file.parentFile?.mkdirs();file.outputStream().use { zip.copyTo(it) }}
                zip.closeEntry()
            }
        }
        check(running){"Listening stopped"}
        ready.writeText("1")
        return model
    }
    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun listen() {
        val lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RiffPlum:voice")
        lock.acquire()
        var model: Model?=null
        var decoder: OfflineVoiceDecoder?=null
        var titleModel: Model? = null
        var titleDecoder: Recognizer? = null
        fun closeTitle() {
            runCatching { titleDecoder?.close() }
            titleDecoder = null
            runCatching { titleModel?.close() }
            titleModel = null
        }
        var audio: AudioRecord?=null
        var noise: android.media.audiofx.NoiseSuppressor? = null
        var echo: android.media.audiofx.AcousticEchoCanceler? = null
        try {
            model=Model(modelDirectory().absolutePath)
            if(!running)return
            val recognizer=OfflineVoiceDecoder(model)
            decoder=recognizer
            val size=maxOf(AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT),8192)
            val recording=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,size)
            audio=recording;recorder=recording
            check(recording.state==AudioRecord.STATE_INITIALIZED){"Microphone could not start"}
            if(!running)return
            echo = runCatching {
                android.media.audiofx.AcousticEchoCanceler.create(recording.audioSessionId)
            }.getOrNull()
            runCatching { echo?.setEnabled(true) }
            noise = runCatching { android.media.audiofx.NoiseSuppressor.create(recording.audioSessionId) }.getOrNull()
            runCatching { noise?.setEnabled(true) }
            recording.startRecording()
            check(recording.recordingState==AudioRecord.RECORDSTATE_RECORDING){"Microphone unavailable"}
            val gate=WakeWordGate()
            var pausedForRoute = false
            var lastPartial = 0L
            var lastRoute = 0L
            val manager = getSystemService(AudioManager::class.java)
            val headsetTypes = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
            AssistantSession.show(AssistantPhase.READY)
            val input = VoiceInput()
            val audioWindow = VoiceAudio()
            val buffer = ShortArray(800)
            var suppressed = false
            var armed=false
            update("Say Hey Music, then a command")
            while(running){
                val tick = SystemClock.elapsedRealtime()
                if (tick - lastRoute >= 1000 || pausedForRoute) {
                    lastRoute = tick
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) break
                    recognizer.sensitivity = prefs.getInt("sensitivity", 1)
                    val call = manager.mode == AudioManager.MODE_IN_CALL || manager.mode == AudioManager.MODE_IN_COMMUNICATION
                    val missing = prefs.getBoolean("headsetOnly", false) &&
                        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in headsetTypes }
                    if (call || missing) {
                        if (!pausedForRoute) {
                            recording.stop()
                            pausedForRoute = true
                            resetRequested.set(true)
                            sequence.incrementAndGet()
                            main.post { (application as MuseApplication).music.wakeListening(false) }
                            update(if (call) "Paused during call" else "Waiting for earphones")
                            AssistantSession.show(AssistantPhase.RECOVERING, "Listening paused")
                        }
                        Thread.sleep(800)
                        continue
                    }
                    if (pausedForRoute) {
                        recording.startRecording()
                        pausedForRoute = false
                        update("Say Hey Music, then a command")
                        AssistantSession.show(AssistantPhase.READY)
                    }
                    val wanted = if (prefs.getBoolean("deviceMic", false)) AudioDeviceInfo.TYPE_BUILTIN_MIC else AudioDeviceInfo.TYPE_WIRED_HEADSET
                    val mic = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == wanted }
                    if (recording.preferredDevice?.id != mic?.id) runCatching { recording.setPreferredDevice(mic) }
                }
                if (resetRequested.getAndSet(false)) {
                    closeTitle(); recognizer.reset(); gate.reset(); audioWindow.clear()
                    armed = false
                    update("Say Hey Music, then a command")
                }
                val count=recording.read(buffer,0,buffer.size)
                if(count<=0){if(running)error("Microphone interrupted");break}
                // Drain the recorder during spoken replies so they cannot trigger commands.
                if (speaking) { suppressed = true; continue }
                if (suppressed) {
                    recognizer.reset()
                    gate.reset()
                    audioWindow.clear()
                    armed = false
                    suppressed = false
                }
                input.process(buffer, count)
                val now=SystemClock.elapsedRealtime()
                if (armRequested.getAndSet(false)) {
                    sequence.incrementAndGet()
                    audioWindow.clear()
                    recognizer.arm()
                    gate.arm(now, if (waitingForTitle) prefs.getInt("clarifySeconds", 10) else 12)
                }
                audioWindow.add(buffer, count)
                val title = titleDecoder
                val transcript = if (title == null) recognizer.accept(buffer,count)
                else if (title.acceptWaveForm(buffer, count)) {
                    val result = JSONObject(title.result).optString("text").trim()
                    VoiceTranscript(true, result)
                } else VoiceTranscript(false, "")
                // The English decoder can return an empty transcript for a non-English answer.
                // Only a confirmed, explicitly prompted window may send such audio to Whisper.
                val silentText = waitingForTitle && gate.listening && transcript.final &&
                    transcript.text.isBlank() && audioWindow.hasSpeech
                val command = if (silentText) {
                    gate.reset()
                    ""
                } else if (transcript.final) gate.result(transcript.text, now)
                else { gate.partial(transcript.text, now); null }
                gate.expire(now)
                if (transcript.final && command == null) audioWindow.clear()
                if (!gate.listening && command == null) waitingForTitle = false
                if (gate.listening && !armed) {
                    AssistantSession.begin()
                    sequence.incrementAndGet()
                }
                if (gate.listening && now-lastPartial >= 90) {
                    lastPartial = now
                    AssistantSession.partial(transcript.text, input.level)
                }
                if (!gate.listening && command == null && (armed || transcript.final)) {
                    recognizer.reset()
                    audioWindow.clear()
                    if (armed) AssistantSession.show(AssistantPhase.READY)
                }
                if(gate.listening!=armed){
                    armed=gate.listening
                    val capturing = armed
                    main.post {
                        if (running && !speaking) {
                            (application as MuseApplication).music.wakeListening(capturing)
                            if (capturing && prefs.getBoolean("feedback", true) && prefs.getBoolean("chime", true))
                                cue?.startTone(ToneGenerator.TONE_PROP_BEEP, 65)
                        }
                    }
                    if(armed && prefs.getBoolean("haptic", true)) getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(80,VibrationEffect.DEFAULT_AMPLITUDE))
                    update(if(armed)"Listening for your command..." else "Say Hey Music, then a command")
                }
                if (title != null && !gate.listening) {
                    closeTitle()
                    audioWindow.clear()
                    recognizer.reset()
                    if (!command.isNullOrBlank()) {
                        dispatch("play the song called $command", null, false)
                    }
                    continue
                }
                if(command!=null){
                    if (AssistantSession.state.value.phase != AssistantPhase.LISTENING) AssistantSession.begin()
                    main.post { if (running) (application as MuseApplication).music.supersede() }
                    AssistantSession.record("speech", command)
                    AssistantSession.show(AssistantPhase.UNDERSTANDING, command)
                    sequence.incrementAndGet()
                    val answer = waitingForTitle
                    waitingForTitle = false
                    val language = TitleLanguage.requested(command)
                    if (language != null && language.ready(this)) {
                        audioWindow.clear()
                        recognizer.reset()
                        update("Loading " + language.label + "...", command)
                        try {
                            val loaded = Model(language.directory(this).absolutePath)
                            titleModel = loaded
                            titleDecoder = Recognizer(loaded, 16000f)
                        } catch (_: Exception) {
                            closeTitle()
                            update("Could not load " + language.label, command)
                            continue
                        }
                        // Discard audio buffered during model loading, then invite a title.
                        for (attempt in 1..12) {
                            if (recording.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING) <= 0) break
                        }
                        gate.arm(SystemClock.elapsedRealtime())
                        update("Say the " + language.label + " title", command)
                        main.post {
                            if (running) {
                                (application as MuseApplication).music.wakeListening(true)
                                if (prefs.getBoolean("feedback", true) && prefs.getBoolean("chime", true))
                                    cue?.startTone(ToneGenerator.TONE_PROP_BEEP, 65)
                            }
                        }
                        if (prefs.getBoolean("haptic", true)) getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(80,VibrationEffect.DEFAULT_AMPLITUDE))
                        armed = true
                        continue
                    }
                    val useModel = language == null && needsWhisper(command) &&
                        getSharedPreferences("voice", 0).getBoolean("whisper", true)
                    val samples = if (useModel) audioWindow.take() else null
                    audioWindow.clear()
                    dispatch(if (language == null) command else "play a song", samples, answer)
                    recognizer.reset()
                }
            }
        } catch(error: Exception) {
            if(running)main.post{mutableState.value=WakeVoiceState(status=error.message?:"Voice listener stopped");stopSelf()}
        } catch(error: LinkageError) {
            if(running)main.post{mutableState.value=WakeVoiceState(status="Offline voice is unavailable on this device");stopSelf()}
        } finally {
            recorder=null
            runCatching { noise?.release() }
            runCatching { echo?.release() }
            runCatching{audio?.stop()};runCatching{audio?.release()}
            closeTitle()
            inference.execute {
                idleRelease?.cancel(false)
                whisper.close()
            }
            inference.shutdown()
            runCatching{decoder?.close()};runCatching{model?.close()}
            lock.release()
            main.post{stopSelf()}
        }
    }

    override fun onDestroy() {
        running=false
        AssistantSession.show(AssistantPhase.OFF)
        if (active === this) active = null
        main.removeCallbacks(finishSpeech)
        speaker?.shutdown()
        speaker = null
        cue?.release()
        cue = null
        (application as MuseApplication).music.wakeListening(false)
        runCatching {recorder?.stop()}
        worker.shutdown()
        if(mutableState.value.enabled)mutableState.value=WakeVoiceState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
