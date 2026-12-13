package com.noop.personal

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.noop.ui.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/** The voice settings, in their own preferences file like the fork's other stores. */
class VoiceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("personal_voice", Context.MODE_PRIVATE)

    fun settings(): VoiceSettings = VoiceSettings(
        enabled = prefs.getBoolean("enabled", false),
        headphonesOnly = prefs.getBoolean("headphonesOnly", true),
        eachKilometre = prefs.getBoolean("eachKilometre", true),
        heartRateEveryMinutes = prefs.getInt("heartRateEveryMinutes", 10),
        ceilingBpm = prefs.getInt("ceilingBpm", 0),
        zoneCue = ZoneCueMode.fromKey(prefs.getString("zoneCue", null)),
        paceCoach = prefs.getBoolean("paceCoach", false),
        targetPaceSecPerKm = prefs.getInt("targetPaceSecPerKm", 330),
        runPaceSecPerKm = prefs.getInt("runPaceSecPerKm", 360),
        paceEverySeconds = prefs.getInt("paceEverySeconds", 60),
    )

    /** The running part of each coached workout, newest first. */
    fun runs(): List<PaceRun> = PaceRunCodec.decode(prefs.getString("paceRuns", null))

    /** Kilometre splits by workout start (epoch milliseconds). */
    fun splits(): Map<Long, List<KmSplit>> = KmSplitCodec.decode(prefs.getString("kmSplits", null))

    fun saveSplits(startMs: Long, splits: List<KmSplit>) {
        if (splits.isEmpty()) return
        prefs.edit().putString("kmSplits", KmSplitCodec.encode(splits() + (startMs to splits))).apply()
    }

    fun saveRun(run: PaceRun) {
        prefs.edit().putString("paceRuns", PaceRunCodec.encode(PaceRunCodec.upsert(runs(), run))).apply()
    }

    fun save(s: VoiceSettings) {
        prefs.edit()
            .putBoolean("enabled", s.enabled)
            .putBoolean("headphonesOnly", s.headphonesOnly)
            .putBoolean("eachKilometre", s.eachKilometre)
            .putInt("heartRateEveryMinutes", s.heartRateEveryMinutes)
            .putInt("ceilingBpm", s.ceilingBpm)
            .putString("zoneCue", s.zoneCue.key)
            .putBoolean("paceCoach", s.paceCoach)
            .putInt("targetPaceSecPerKm", s.targetPaceSecPerKm)
            .putInt("runPaceSecPerKm", s.runPaceSecPerKm)
            .putInt("paceEverySeconds", s.paceEverySeconds)
            .apply()
    }
}

/**
 * Speech through the phone's own text-to-speech engine. Nothing leaves the phone: the engine is the
 * one installed in Android's settings, and the app only hands it a sentence.
 *
 * Other audio is lowered for the length of a sentence and restored after it, the way navigation
 * prompts behave, so music or a podcast carries on underneath.
 */
object VoiceOutput {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = ArrayList<String>()
    private var outstanding = 0
    private var focus: AudioFocusRequest? = null
    private var counter = 0

    /** Set when the phone has no usable speech engine or voice; shown on the settings screen. */
    @Volatile var problem: String? = null
        private set

    /** Output types that count as headphones: Bluetooth audio, wired and USB headsets, hearing aids. */
    private fun headphoneTypes(): Set<Int> {
        val types = hashSetOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) types.add(AudioDeviceInfo.TYPE_HEARING_AID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) types.add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        return types
    }

    /**
     * Whether sound would currently come out of headphones. Android reports a Bluetooth speaker or a
     * car stereo as the same kind of device as Bluetooth earphones, so those count too.
     */
    fun headphonesConnected(context: Context): Boolean = runCatching {
        val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val types = headphoneTypes()
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in types }
    }.getOrDefault(false)

    fun state(context: Context, settings: VoiceSettings = VoiceStore(context).settings()): VoiceState =
        VoiceRules.state(settings, headphonesConnected(context))

    /** Says [text] if the settings allow it now. Returns the state that decided it. */
    fun say(context: Context, text: String, settings: VoiceSettings = VoiceStore(context).settings()): VoiceState {
        val state = state(context, settings)
        if (state == VoiceState.READY) speak(context.applicationContext, text)
        return state
    }

    private fun speak(app: Context, text: String) {
        main.post {
            val engine = tts
            if (engine == null) {
                waiting.add(text)
                tts = TextToSpeech(app) { status -> main.post { onInit(app, status) } }
            } else if (!ready) {
                waiting.add(text)
            } else {
                utter(app, engine, text)
            }
        }
    }

    private fun onInit(app: Context, status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            problem = "This phone has no working text-to-speech engine. Install or enable one in Android's settings."
            waiting.clear()
            tts = null
            return
        }
        // The sentences are English, so an English voice reads them, whatever the phone's language.
        val locale = Locale.getDefault().takeIf { it.language == "en" } ?: Locale.UK
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            problem = "No English voice is installed for text-to-speech. Download one in Android's settings."
        } else {
            problem = null
        }
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finished(app)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished(app)
            override fun onError(utteranceId: String?, errorCode: Int) = finished(app)
        })
        ready = true
        val queued = ArrayList(waiting)
        waiting.clear()
        queued.forEach { utter(app, engine, it) }
    }

    private fun utter(app: Context, engine: TextToSpeech, text: String) {
        requestFocus(app)
        outstanding++
        val result = engine.speak(text, TextToSpeech.QUEUE_ADD, null, "noop-voice-${counter++}")
        if (result != TextToSpeech.SUCCESS) finished(app)
    }

    private fun finished(app: Context) {
        main.post {
            outstanding = (outstanding - 1).coerceAtLeast(0)
            if (outstanding == 0) abandonFocus(app)
        }
    }

    private fun requestFocus(app: Context) {
        if (focus != null) return
        runCatching {
            val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .build()
            audio.requestAudioFocus(request)
            focus = request
        }
    }

    private fun abandonFocus(app: Context) {
        val request = focus ?: return
        focus = null
        runCatching { (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(request) }
    }
}

/** The two places the app calls into the voice: a running workout, and a heart-rate zone alert. */
object PersonalVoice {
    private const val TICK_MS = 2_000L
    private const val SAVE_EVERY_SECONDS = 60L

    /**
     * Follows the workout in progress and speaks what [VoiceCoach] says is due. Started once by the
     * view model. While no workout is running it does nothing at all; during one it looks every two
     * seconds, which keeps working with the screen off because the workout already holds the app awake.
     */
    fun attach(context: Context, scope: CoroutineScope, workout: StateFlow<AppViewModel.ActiveWorkout?>, bpm: StateFlow<Int?>) {
        val app = context.applicationContext
        scope.launch {
            // collect, not collectLatest: the loop below ends by itself when its workout does, and must
            // not be cancelled first, because the pace coach's closing summary is spoken after it.
            workout.map { it?.startMs }.distinctUntilChanged().collect { startMs ->
                if (startMs == null) return@collect
                // Settings are read once per workout; a change made mid-run applies from the next one.
                val store = VoiceStore(app)
                // With the voice off nothing is spoken (say() checks), but the running part is still measured.
                val settings = store.settings()
                val coach = VoiceCoach(settings)
                val pace = PaceCoach(settings, startMs)
                val recorder = SplitRecorder()
                var savedSeconds = 0L
                var savedSplits = 0
                while (workout.value?.startMs == startMs) {
                    val w = workout.value
                    if (w != null && w.pausedAtMs == null) {
                        val active = ((System.currentTimeMillis() - w.startMs - w.pausedDurationMs) / 1000L).coerceAtLeast(0)
                        val tick = VoiceTick(active, w.distanceM, bpm.value?.takeIf { it >= 30 }, w.avgHr.takeIf { it > 0 }, w.gpsEnabled)
                        runCatching { coach.tick(tick).forEach { VoiceOutput.say(app, it, settings) } }
                        runCatching { pace.tick(active, w.distanceM, w.gpsEnabled).forEach { VoiceOutput.say(app, it, settings) } }
                        if (w.gpsEnabled) runCatching {
                            recorder.tick(active, w.distanceM, tick.bpm)
                            if (recorder.splits.size > savedSplits) {
                                store.saveSplits(startMs, recorder.splits)
                                savedSplits = recorder.splits.size
                            }
                        }
                        // Kept up to date as the run goes, so a run is not lost if the app is closed mid-way.
                        runCatching {
                            pace.record()?.takeIf { it.runSeconds - savedSeconds >= SAVE_EVERY_SECONDS }?.let {
                                store.saveRun(it)
                                savedSeconds = it.runSeconds
                            }
                        }
                    }
                    delay(TICK_MS)
                }
                runCatching {
                    pace.finish()?.let { VoiceOutput.say(app, it, settings) }
                    pace.record()?.let { store.saveRun(it) }
                    store.saveSplits(startMs, recorder.withPartial())
                }
            }
        }
    }

    /**
     * A heart-rate zone alert is about to buzz the strap. Speaks it when the wearer chose that, and
     * returns whether the strap should still vibrate.
     */
    fun zoneCue(context: Context, zone: Int): Boolean = runCatching {
        val settings = VoiceStore(context).settings()
        val state = VoiceOutput.state(context, settings)
        val (speak, vibrate) = VoiceRules.zoneCue(settings.zoneCue, state)
        if (speak) VoicePhrases.zone(zone)?.let { VoiceOutput.say(context, it, settings) }
        vibrate
    }.getOrDefault(true)
}
