package com.noop.personal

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
    /** One clip: its raw resource, its file name (so a test can check it is there) and its shape as width over height. */
    class Clip(val resource: Int, val file: String, val aspect: Float)

    val BY_EXERCISE: Map<String, Clip> = mapOf(
        "One-Arm_Kettlebell_Swings" to Clip(R.raw.move_kettlebell_swing, "move_kettlebell_swing.mp4", 498f / 874f),
        "Pushups" to Clip(R.raw.move_pushup, "move_pushup.mp4", 800f / 400f),
    )
}

/** The clip beside the movement's stages: tap to pause. The clip is silent and loops for as long as it is on screen. */
@Composable
fun MovingClip(exercise: Exercise, motion: Motion, film: ExerciseVideos.Clip) {
    val clip = film.resource
    var paused by remember(clip) { mutableStateOf(false) }
    val holder = remember(clip) { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(clip) {
        onDispose { holder[0]?.release(); holder[0] = null }
    }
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
    }
    val stages: @Composable (Modifier) -> Unit = { side ->
        Column(side, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in motion.stages) {
                Column {
                    Text(s.title, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                    Text(s.text, style = NoopType.caption, color = Palette.textSecondary)
                }
            }
            Text(if (paused) "Paused. Tap the film to play." else "Tap the film to pause.", style = NoopType.caption, color = Palette.textTertiary)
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
            player(Modifier.width(150.dp).height((150f / film.aspect).dp))
            Column(Modifier.weight(1f)) { stages(Modifier.fillMaxWidth()) }
        }
    }
}
