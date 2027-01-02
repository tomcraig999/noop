package com.noop.personal

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.noop.R
import com.noop.ui.NoopType
import com.noop.ui.Palette

/**
 * Short looping clips of the rendered figure doing an exercise, for the exercises that have one.
 * Each clip was generated once, checked frame by frame against the exercise's description, cut to
 * one clean repetition and shipped with the app; nothing is fetched to play it. An exercise without
 * a clip keeps the drawn moving figure.
 */
object ExerciseVideos {
    /**
     * One clip: its raw resource, its file name (so a test can check it is there), its shape as width
     * over height, and where the figure is in the repetition through the clip. The track is one digit
     * per equal slice of the clip, 0 at the movement's start position and 9 at its far end, measured
     * from the clip's own frames, so the stage list beside the film follows what the film shows.
     *
     * [stages] is set only for an exercise that has no drawn movement, so the film brings its own list.
     * [sound] is true when the clip carries a sound track; it plays only if the user turns sound on.
     */
    class Clip(
        val resource: Int,
        val file: String,
        val aspect: Float,
        val track: String,
        val stages: List<MotionStage> = emptyList(),
        val sound: Boolean = false,
    ) {
        /** The movement's progress, 0 to 1, at [fraction] of the way through the clip; the clip loops, so the track wraps. */
        fun progressAt(fraction: Double): Double {
            if (track.isEmpty()) return 0.0
            val at = ((fraction % 1.0) + 1.0) % 1.0 * track.length
            val i = at.toInt().coerceIn(0, track.length - 1)
            val a = (track[i] - '0') / 9.0
            val b = (track[(i + 1) % track.length] - '0') / 9.0
            return a + (b - a) * (at - i)
        }
    }

    val BY_EXERCISE: Map<String, Clip> = mapOf(
        "One-Arm_Kettlebell_Swings" to Clip(R.raw.move_kettlebell_swing, "move_kettlebell_swing.mp4", 498f / 874f, "0001245678999999999999999999999988765321"),
        "Pushups" to Clip(R.raw.move_pushup, "move_pushup.mp4", 800f / 400f, "0113456789999875321000000123467889876521"),
        "Bodyweight_Walking_Lunge" to Clip(R.raw.move_walking_lunge, "move_walking_lunge.mp4", 560f / 630f, "1111223567899998753000135678888875321001"),
        "Goblet_Squat" to Clip(R.raw.move_goblet_squat, "move_goblet_squat.mp4", 440f / 866f, "7754210000013568999987531000123578887777"),
        "Bodyweight_Squat" to Clip(R.raw.move_bodyweight_squat, "move_bodyweight_squat.mp4", 440f / 866f, "8876410000012457899987542111112346789998"),
        "Dumbbell_Squat" to Clip(R.raw.move_dumbbell_squat, "move_dumbbell_squat.mp4", 480f / 848f, "8876421000012457899997631000123467899998"),
        "Split_Squat_with_Dumbbells" to Clip(R.raw.move_split_squat, "move_split_squat.mp4", 520f / 700f, "7653210000124689998754211111245789999887"),
        "Pullups" to Clip(
            R.raw.move_pullup, "move_pullup.mp4", 604f / 640f, "1110001123456678998877888765332211000000",
            stages = listOf(
                MotionStage(0.2, "Hang", "Dead hang, arms straight, hands a little wider than your shoulders."),
                MotionStage(0.85, "Pull", "Shoulders down first, then drive your elbows to your ribs. No swinging."),
                MotionStage(1.0, "Top", "Chin over the bar, then lower slowly until your arms are straight."),
            ),
            sound = true,
        ),
    )

    /**
     * A second kind of film: the anatomical figure doing the exercise while each working muscle group
     * lights up and is named in turn. Rendered once in Blender from the Z-Anatomy model (CC BY-SA 4.0)
     * and shipped with the app. It carries its own captions, so it has no stage list or track.
     */
    class MuscleFilm(val resource: Int, val file: String, val aspect: Float = 540f / 720f)

    private val SQUAT_MUSCLES = MuscleFilm(R.raw.muscles_squat, "muscles_squat.mp4")

    val MUSCLE_FILMS: Map<String, MuscleFilm> = mapOf(
        // The same muscles work whether or not a weight is held, so the weighted squats share the film.
        "Bodyweight_Squat" to SQUAT_MUSCLES,
        "Goblet_Squat" to SQUAT_MUSCLES,
        "Dumbbell_Squat" to SQUAT_MUSCLES,
        "Bodyweight_Walking_Lunge" to MuscleFilm(R.raw.muscles_lunge, "muscles_lunge.mp4"),
        "Pushups" to MuscleFilm(R.raw.muscles_pushup, "muscles_pushup.mp4"),
        "Barbell_Deadlift" to MuscleFilm(R.raw.muscles_deadlift, "muscles_deadlift.mp4"),
        "Plank" to MuscleFilm(R.raw.muscles_plank, "muscles_plank.mp4"),
        "Butt_Lift_Bridge" to MuscleFilm(R.raw.muscles_bridge, "muscles_bridge.mp4"),
        "Single_Leg_Glute_Bridge" to MuscleFilm(R.raw.muscles_bridge_single, "muscles_bridge_single.mp4"),
        "Glute_Kickback" to MuscleFilm(R.raw.muscles_kickback, "muscles_kickback.mp4"),
        "Dead_Bug" to MuscleFilm(R.raw.muscles_deadbug, "muscles_deadbug.mp4"),
        "Flat_Bench_Lying_Leg_Raise" to MuscleFilm(R.raw.muscles_legraise, "muscles_legraise.mp4"),
        "Crunches" to MuscleFilm(R.raw.muscles_crunch, "muscles_crunch.mp4"),
        "Reverse_Crunch" to MuscleFilm(R.raw.muscles_reverse_crunch, "muscles_reverse_crunch.mp4"),
        "Bench_Dips" to MuscleFilm(R.raw.muscles_benchdip, "muscles_benchdip.mp4"),
        "Dips_-_Triceps_Version" to MuscleFilm(R.raw.muscles_dip, "muscles_dip.mp4"),
        "Seated_Leg_Tucks" to MuscleFilm(R.raw.muscles_tucks, "muscles_tucks.mp4"),
        "Flat_Bench_Leg_Pull-In" to MuscleFilm(R.raw.muscles_pullin, "muscles_pullin.mp4"),
        "Wind_Sprints" to MuscleFilm(R.raw.muscles_kneeraise, "muscles_kneeraise.mp4"),
        "Pullups" to MuscleFilm(R.raw.muscles_pullup, "muscles_pullup.mp4"),
        "Chin-Up" to MuscleFilm(R.raw.muscles_chinup, "muscles_chinup.mp4"),
        "Wide-Grip_Rear_Pull-Up" to MuscleFilm(R.raw.muscles_rearpull, "muscles_rearpull.mp4"),
    )

    /** The stage list a film is shown with: the drawn movement's when there is one, else the film's own. */
    fun stagesFor(clip: Clip, motion: Motion?): List<MotionStage> = motion?.stages ?: clip.stages

    private const val PREFS = "personal_ui"
    private const val SOUND = "film_sound"

    /** Whether films with a sound track play it. Off until the user turns it on, then remembered. */
    fun soundOn(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SOUND, false)

    fun setSoundOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(SOUND, on).apply()
    }
}

/** The muscles film: a looping, silent film across the card's width. Tap to pause. */
@Composable
fun MuscleFilmPlayer(exercise: Exercise, film: ExerciseVideos.MuscleFilm) {
    val clip = film.resource
    var paused by remember(clip) { mutableStateOf(false) }
    val holder = remember(clip) { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(clip) {
        onDispose { holder[0]?.release(); holder[0] = null }
    }
    key(clip) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().aspectRatio(film.aspect).clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = if (paused) "Play" else "Pause") {
                    paused = !paused
                    holder[0]?.let { runCatching { if (paused) it.pause() else it.start() } }
                }
                .semantics { contentDescription = "${exercise.name}: a film of an anatomical figure doing the exercise, with each working muscle group lit and named in turn" },
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            holder[0]?.release()
                            holder[0] = runCatching {
                                MediaPlayer().apply {
                                    setDataSource(context, Uri.parse("android.resource://${context.packageName}/$clip"))
                                    setSurface(Surface(texture))
                                    isLooping = true
                                    setVolume(0f, 0f)
                                    setOnPreparedListener { it.start() }
                                    prepareAsync()
                                }
                            }.getOrNull()
                        }

                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            holder[0]?.release(); holder[0] = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                    }
                }
            },
        )
    }
    Text(if (paused) "Paused. Tap the film to play." else "Tap the film to pause.", style = NoopType.caption, color = Palette.textTertiary)
}

/** The clip beside the movement's stages: tap to pause. It loops for as long as it is on screen, and is silent unless it has a sound track and sound is on. */
@Composable
fun MovingClip(exercise: Exercise, stageList: List<MotionStage>, film: ExerciseVideos.Clip) {
    val clip = film.resource
    val context = LocalContext.current
    var sound by remember { mutableStateOf(ExerciseVideos.soundOn(context)) }
    val volume = if (film.sound && sound) 1f else 0f
    var paused by remember(clip) { mutableStateOf(false) }
    val holder = remember(clip) { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(clip) {
        onDispose { holder[0]?.release(); holder[0] = null }
    }
    // Where the film is, read from the player on every frame, so the lit stage is the one on screen.
    var fraction by remember(clip) { mutableFloatStateOf(0f) }
    LaunchedEffect(clip) {
        while (true) withFrameNanos {
            holder[0]?.let { player ->
                runCatching {
                    val length = player.duration
                    if (length > 0) fraction = player.currentPosition.toFloat() / length
                }
            }
        }
    }
    val stage = stageIndex(stageList, film.progressAt(fraction.toDouble()))
    val colours = bodyColours()
    val player: @Composable (Modifier) -> Unit = { shape ->
        // Keyed on the clip, so moving to another exercise builds a fresh player and does not keep showing the last film.
        key(clip) {
        AndroidView(
            modifier = shape.clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = if (paused) "Play" else "Pause") {
                    paused = !paused
                    holder[0]?.let { runCatching { if (paused) it.pause() else it.start() } }
                }
                .semantics { contentDescription = "${exercise.name}: a short looping film of the figure doing the exercise" },
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            holder[0]?.release()
                            holder[0] = runCatching {
                                MediaPlayer().apply {
                                    setDataSource(context, Uri.parse("android.resource://${context.packageName}/$clip"))
                                    setSurface(Surface(texture))
                                    isLooping = true
                                    setVolume(volume, volume)
                                    setOnPreparedListener { it.start() }
                                    prepareAsync()
                                }
                            }.getOrNull()
                        }

                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            holder[0]?.release(); holder[0] = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                    }
                }
            },
        )
        }
    }
    val stages: @Composable (Modifier) -> Unit = { side ->
        Column(side, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MotionStages(stageList, stage, colours, if (paused) "Paused. Tap the film to play." else "Tap the film to pause.")
            if (film.sound) {
                Text(
                    if (sound) "Sound is on. Tap to turn it off." else "Sound is off. Tap to turn it on.",
                    style = NoopType.caption,
                    color = Palette.accent,
                    modifier = Modifier.clickable(onClickLabel = if (sound) "Turn sound off" else "Turn sound on") {
                        sound = !sound
                        ExerciseVideos.setSoundOn(context, sound)
                        val v = if (sound) 1f else 0f
                        holder[0]?.let { runCatching { it.setVolume(v, v) } }
                    },
                )
            }
        }
    }
    // A movement lying along the floor gets the full width with its stages underneath; an upright one sits beside them.
    if (film.aspect > 1.2f) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            player(Modifier.fillMaxWidth().aspectRatio(film.aspect))
            stages(Modifier.fillMaxWidth())
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            // Upright films share one height budget; a squarer one is allowed to be wider, up to a limit.
            val wide = (263f * film.aspect).coerceAtMost(190f)
            player(Modifier.width(wide.dp).height((wide / film.aspect).dp))
            Column(Modifier.weight(1f)) { stages(Modifier.fillMaxWidth()) }
        }
    }
}
