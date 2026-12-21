package com.noop.personal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.WindowManager
import kotlin.math.abs

/**
 * The front camera for a face scan, through Android's own camera interface so the app takes on no
 * camera library. Frames go to one reader and nowhere else: each is averaged over the face region,
 * every third one is also shrunk into the small picture shown on screen, and then it is released.
 * Nothing is written to storage.
 *
 * Not run on a phone by its author. The pieces that decide what the numbers are (the region average
 * and the upright picture) are pure and unit-tested in FaceScanTest.
 */
internal class FaceCamera(
    private val context: Context,
    private val onFrame: (mean: FrameMean, timeMs: Double) -> Unit,
    private val onPicture: (Bitmap) -> Unit,
    private val onFailure: (String) -> Unit,
    /** Ask for a fixed daylight colour balance, so colour can be compared between scans. */
    private val fixedColour: Boolean = false,
    /** Looked up for every frame while [collectSkin] is set, so a new scan can swap in a fresh one. */
    private val skin: (() -> SkinAccumulator)? = null,
) {
    @Volatile var collectSkin = false

    /** Whether the camera took the fixed colour balance. False until the camera has opened. */
    @Volatile var colourFixed = false
        private set

    private val thread = HandlerThread("face-scan").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var request: CaptureRequest.Builder? = null
    private var turn = 270
    private var frames = 0
    @Volatile private var closed = false

    @SuppressLint("MissingPermission") // The screen opens the camera only after the permission is granted.
    fun open() {
        handler.post {
            try {
                val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = manager.cameraIdList.firstOrNull {
                    manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                }
                if (id == null) {
                    onFailure("This phone has no front camera.")
                    return@post
                }
                val traits = manager.getCameraCharacteristics(id)
                val sensor = traits.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
                // A front camera faces the same way as the screen, so the two turns add.
                turn = (sensor + displayDegrees()) % 360
                val sizes = traits.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                val size = pickSize(sizes)
                if (size == null) {
                    onFailure("The front camera offers no picture format the scan can read.")
                    return@post
                }
                val balances = traits.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)
                colourFixed = fixedColour && CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT in balances
                val rate = pickRate(traits.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES))
                val made = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
                reader = made
                made.setOnImageAvailableListener({ source -> read(source) }, handler)
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (closed) {
                            camera.close()
                            return
                        }
                        device = camera
                        start(camera, made.surface, rate)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (!closed) onFailure("The camera was taken by another app.")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (!closed) onFailure("The front camera couldn't be opened.")
                    }
                }, handler)
            } catch (_: Exception) {
                onFailure("The front camera couldn't be opened.")
            }
        }
    }

    @Suppress("DEPRECATION") // The list form works on every Android version this app supports.
    private fun start(camera: CameraDevice, surface: Surface, rate: Range<Int>?) {
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            if (rate != null) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, rate)
            if (colourFixed) builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
            request = builder
            camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (closed) return
                    session = configured
                    runCatching { configured.setRepeatingRequest(builder.build(), null, handler) }
                        .onFailure { onFailure("The front camera couldn't be started.") }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    if (!closed) onFailure("The front camera couldn't be started.")
                }
            }, handler)
        } catch (_: Exception) {
            onFailure("The front camera couldn't be started.")
        }
    }

    private fun read(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            if (closed) return
            val planes = image.planes
            if (planes.size < 3) return
            val y = planes[0].buffer
            val u = planes[1].buffer
            val v = planes[2].buffer
            val mean = FaceRegion.mean(
                y, u, v, planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride,
                image.width, image.height, turn,
            ) ?: return
            onFrame(mean, image.timestamp / 1_000_000.0)
            if (collectSkin) {
                skin?.invoke()?.add(y, u, v, planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride, image.width, image.height, turn)
            }
            if (frames++ % PICTURE_EVERY == 0) {
                val step = (minOf(image.width, image.height) / PICTURE_SHORT_SIDE).coerceAtLeast(1)
                FacePreview.picture(
                    y, u, v, planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride,
                    image.width, image.height, turn, mirror = true, step = step,
                )?.let { onPicture(Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888)) }
            }
        } catch (_: Exception) {
            // One unreadable frame is skipped; a scan with too few frames is refused by the analysis.
        } finally {
            image.close()
        }
    }

    /** Holds exposure and white balance still, so the camera's own adjustments don't look like a pulse. */
    fun holdExposure() {
        handler.post {
            val builder = request ?: return@post
            val active = session ?: return@post
            runCatching {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
                if (!colourFixed) builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                active.setRepeatingRequest(builder.build(), null, handler)
            }
        }
    }

    fun close() {
        closed = true
        handler.post {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader?.close() }
            session = null
            device = null
            reader = null
            thread.quitSafely()
        }
    }

    @Suppress("DEPRECATION")
    private fun displayDegrees(): Int = runCatching {
        when ((context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    companion object {
        private const val PICTURE_EVERY = 3
        private const val PICTURE_SHORT_SIDE = 240
        private const val WANTED_WIDTH = 640
        private const val WANTED_HEIGHT = 480

        /** 640 by 480 when offered; otherwise the 4:3 size nearest to it, then any size nearest to it. */
        fun pickSize(sizes: List<Size>): Size? {
            if (sizes.isEmpty()) return null
            fun distance(s: Size) = abs(s.width * s.height - WANTED_WIDTH * WANTED_HEIGHT)
            val fourByThree = sizes.filter { it.width * 3 == it.height * 4 && it.width >= 320 }
            return (fourByThree.ifEmpty { sizes.filter { it.width >= 320 } }.ifEmpty { sizes }).minByOrNull { distance(it) }
        }

        /** A steady 30 frames a second when the camera offers it, so dim light can't halve the rate. */
        fun pickRate(ranges: Array<Range<Int>>?): Range<Int>? {
            val usable = ranges?.filter { it.upper == 30 } ?: return null
            return usable.maxByOrNull { it.lower }
        }
    }
}
