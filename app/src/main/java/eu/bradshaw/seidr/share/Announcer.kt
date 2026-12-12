package eu.bradshaw.seidr.share

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log

/**
 * Says something over the music (which dips), for a driver who can't look:
 * "Jake joined your queue". The phone's own voice, so whatever's said is in its
 * language; with none installed it stays quiet.
 */
internal class Announcer(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    // As directions are: the car mixes it with the music rather than swapping to it.
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
    private var voice: TextToSpeech? = null
    private var ready = false
    private val waiting = mutableListOf<String>()

    fun say(text: String) {
        waiting += text
        if (ready) { speak(); return }
        if (voice == null) voice = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) { Log.i(ShareSession.TAG, "no voice: $status"); waiting.clear(); voice = null; return@TextToSpeech }
            ready = true
            voice?.setAudioAttributes(attributes)
            voice?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) = quiet()
                @Deprecated("Deprecated in Java") override fun onError(id: String?) = quiet()
            })
            speak()
        }
    }

    private fun speak() {
        val v = voice ?: return
        audio.requestAudioFocus(focus)
        for (t in waiting) v.speak(t, TextToSpeech.QUEUE_ADD, null, t)
        waiting.clear()
    }

    private fun quiet() { if (voice?.isSpeaking != true) audio.abandonAudioFocusRequest(focus) }

    fun close() {
        audio.abandonAudioFocusRequest(focus)
        voice?.shutdown()
        voice = null
        ready = false
    }
}
