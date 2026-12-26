package com.noop.personal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.noop.R
import com.noop.ui.NoopType
import com.noop.ui.Palette

/**
 * Which muscle each part of the rendered figure is. Beside each figure picture the app ships a small
 * grey map of the same shape, in which every muscle group is one number; the lists below say which
 * muscle each number stands for. A map's grey value is the number times [STEP].
 */
object BodyMuscles {
    const val STEP = 20

    /** Index 0 is "no muscle shown here": the head, hands, feet, joints and the background. */
    val FRONT = listOf("", "Chest", "Abs", "Quads", "Biceps", "Shoulders", "Forearms", "Traps", "Calves")
    val BACK = listOf("", "Glutes", "Hamstrings", "Calves", "Lats", "Lower back", "Upper back", "Traps", "Shoulders", "Triceps", "Forearms")

    /** For each number on a map, how that muscle is worked. */
    fun states(labels: List<String>, main: List<String>, also: List<String>): List<MuscleState> =
        labels.map { if (it.isEmpty()) MuscleState.OFF else MuscleMap.strongest(listOf(it), main, also) }

    /** The number a map's grey value stands for, or 0 when it is not one of the map's numbers. */
    fun index(grey: Int, labels: List<String>): Int = ((grey + STEP / 2) / STEP).takeIf { it in labels.indices } ?: 0
}

/**
 * The rendered figure, front and back, with the muscles an exercise works coloured in. The colour is
 * laid over the picture so that the figure's own shading shows through it.
 */
@Composable
fun RenderedMuscleMap(exercise: Exercise) {
    val described = "Body map. Main muscles: ${exercise.muscles.joinToString(", ")}." +
        if (exercise.alsoWorks.isEmpty()) "" else " Also: ${exercise.alsoWorks.joinToString(", ")}."
    val main = Palette.zone5
    val also = lerp(Palette.zone5, Color.White, 0.55f)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = described }) {
        MusclePicture("Front", R.drawable.body_front, R.drawable.body_front_muscles, BodyMuscles.FRONT, exercise, main, also, Modifier.weight(1f))
        MusclePicture("Back", R.drawable.body_back, R.drawable.body_back_muscles, BodyMuscles.BACK, exercise, main, also, Modifier.weight(1f))
    }
}

@Composable
private fun MusclePicture(label: String, picture: Int, map: Int, labels: List<String>, exercise: Exercise, main: Color, also: Color, modifier: Modifier) {
    val context = LocalContext.current
    val figure = ImageBitmap.imageResource(picture)
    val tint = remember(exercise.id, map, main, also) {
        val states = BodyMuscles.states(labels, exercise.muscles, exercise.alsoWorks)
        // Unscaled: every pixel of the map must keep its exact grey value.
        val source = BitmapFactory.decodeResource(context.resources, map, BitmapFactory.Options().apply { inScaled = false }) ?: return@remember null
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val white = Color.White.toArgb()
        val colours = states.map { when (it) { MuscleState.MAIN -> main.toArgb(); MuscleState.ALSO -> also.toArgb(); MuscleState.OFF -> white } }
        // White leaves the picture as it is when the two are multiplied together.
        for (i in pixels.indices) pixels[i] = colours[BodyMuscles.index(pixels[i] and 0xFF, labels)]
        Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(figure.width.toFloat() / figure.height).clip(RoundedCornerShape(12.dp))) {
            val area = IntSize(size.width.toInt(), size.height.toInt())
            drawImage(figure, dstSize = area, filterQuality = FilterQuality.High)
            if (tint != null) drawImage(tint, dstSize = area, blendMode = BlendMode.Multiply, filterQuality = FilterQuality.Medium)
        }
        Text(label, style = NoopType.caption, color = Palette.textTertiary)
    }
}
