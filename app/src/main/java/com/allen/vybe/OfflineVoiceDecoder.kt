package com.allen.vybe

import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

data class VoiceTranscript(val final: Boolean,val text: String)

/** Open vocabulary for songs, plus a small parallel grammar for accurate controls. */
class OfflineVoiceDecoder(model: Model,private val onResult: (String,String,String)->Unit={_,_,_->}): AutoCloseable {
    private val speech=Recognizer(model,16000f).apply{setWords(true)}
    private val controls=Recognizer(model,16000f,grammar()).apply{setWords(true);setPartialWords(true)}
    // Only the restricted recognizer runs while idle. Replay the onset into
    // the open decoder when the grammar detects a possible wake phrase.
    private val preroll = VoiceAudio(48000)
    private var full = false
    private var frames = 0
    var sensitivity = 1
    fun arm() { reset(); full = true }
    private var controlResult=""
    private var wakeFrames = 0
    private val wakePrefix = Regex("^(hey|okay|ok) music( |$)")
    fun accept(audio: ShortArray,count: Int): VoiceTranscript {
        val finalControl = controls.acceptWaveForm(audio, count)
        if (finalControl) controlResult = controls.result
        val hint = if (finalControl) JSONObject(controlResult).optString("text")
            else JSONObject(controls.partialResult).optString("partial")
        val complete = if (!full) {
            preroll.add(audio, count)
            val match = wakePrefix.containsMatchIn(hint)
            frames = if (match) frames + 1 else 0
            if (!match || (!finalControl && frames < 3 - sensitivity.coerceIn(0, 2))) {
                if (finalControl) preroll.clear()
                return VoiceTranscript(false, "")
            }
            full = true
            val onset = preroll.take()
            speech.acceptWaveForm(onset, onset.size)
        } else speech.acceptWaveForm(audio, count)
        if (!complete) {
            val plain = JSONObject(speech.partialResult).optString("partial")
            // A stable grammar hypothesis can lower the music early. The gate still
            // requires a final wake phrase before any command may run.
            if (wakePrefix.containsMatchIn(plain)) return VoiceTranscript(false, plain)
            wakeFrames = if (wakePrefix.containsMatchIn(hint)) wakeFrames + 1 else 0
            return VoiceTranscript(false, if (wakeFrames >= 2) hint else plain)
        }
        wakeFrames = 0
        val spoken=JSONObject(speech.result)
        val plain=spoken.optString("text")
        val partial=JSONObject(controls.partialResult)
        val partialCandidate=JSONObject().put("text",partial.optString("partial")).put("result",partial.optJSONArray("partial_result")?:JSONArray()).toString()
        // Each decoder finds silence at slightly different times. Keep both streams
        // intact, and compare word times instead of flushing the next word's onset.
        val candidate=listOf(controlResult,partialCandidate).filter{it.isNotBlank()}
            .maxByOrNull{overlap(spoken,JSONObject(it))}.orEmpty()
            .takeIf{it.isNotBlank()&&overlap(spoken,JSONObject(it))>0}.orEmpty()
        val selected=choose(plain,candidate)
        onResult(plain,candidate,selected)
        return VoiceTranscript(true,selected)
    }
    fun finish(): VoiceTranscript {
        val plain=JSONObject(speech.finalResult).optString("text")
        val tail=controls.finalResult
        return VoiceTranscript(true,choose(plain,if(JSONObject(tail).optString("text").isNotBlank())tail else controlResult))
    }
    fun reset(){preroll.clear(); full=false; frames=0; wakeFrames=0;speech.reset();controls.reset();controlResult=""}
    override fun close(){controls.close();speech.close()}
    private fun overlap(first: JSONObject,second: JSONObject): Double {
        val a=first.optJSONArray("result")?:return 0.0
        val b=second.optJSONArray("result")?:return 0.0
        if(a.length()==0||b.length()==0)return 0.0
        val start=maxOf(a.getJSONObject(0).optDouble("start"),b.getJSONObject(0).optDouble("start"))
        val end=minOf(a.getJSONObject(a.length()-1).optDouble("end"),b.getJSONObject(b.length()-1).optDouble("end"))
        return (end-start).coerceAtLeast(0.0)
    }
    private fun choose(plain: String, json: String): String {
        if (json.isBlank() || plain.isBlank()) return plain
        val result = JSONObject(json)
        val candidate = result.optString("text")
        val words = result.optJSONArray("result") ?: return plain
        val verbIndex = if (wakePrefix.containsMatchIn(candidate)) 2 else 0
        val verb = words.optJSONObject(verbIndex) ?: return plain
        if (verb.optDouble("conf", 0.0) < .85) return plain
        // Preserve the original wake boundary and the unrestricted title.
        // Grammar alone must never create a wake phrase or replace an utterance.
        return recognizedSpeech(plain, listOf(candidate))
    }
    companion object {
        private fun grammar(): String {
            val commands=listOf("play [unk]", "pause","pause music","pause the music","resume","resume music","play","play music","play the music","stop","stop music","next","next song","skip","skip song","previous","previous song","restart song","shuffle","shuffle on","shuffle off","turn on shuffle","turn off shuffle","repeat all","repeat one","repeat this song","repeat off","go home","open home","open library","open downloads","open liked songs","open search","open queue","open player","open settings","cancel timer","cancel sleep timer")
            val collections = listOf("play my liked songs", "play liked songs", "shuffle my liked songs",
            "play my downloads", "shuffle my downloads", "play my recent songs", "play similar songs",
            "what song is this", "what is playing", "what song is playing", "what is next",
            "how much time is left", "volume up", "volume down", "turn it up", "turn it down",
            "play a song", "play a playlist", "play an album", "pause this song", "skip this track", "play it again", "cancel", "never mind", "help")
        val volume = listOf("lower volume", "reduce volume", "raise volume", "increase volume",
            "decrease volume", "slightly lower volume", "turn the volume down", "turn the volume up",
            "make it louder", "make it softer", "too loud", "too quiet")
        val all=commands+collections+volume+listOf("stop listening","turn off voice assistant","turn off wake word","like this song","save this song","add to liked songs","unlike this song","remove from liked songs")
            return JSONArray(listOf("hey music","okay music","[unk]")+all+all.map{"hey music $it"}).toString()
        }
    }
}
