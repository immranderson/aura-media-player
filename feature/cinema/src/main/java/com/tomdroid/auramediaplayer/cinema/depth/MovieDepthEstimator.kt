package com.tomdroid.auramediaplayer.cinema.depth

import android.content.Context
import android.util.Log
import com.tomdroid.auramediaplayer.cinema.DepthModel
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Arrays
import kotlin.math.exp
import kotlin.math.roundToInt
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal const val DEPTH_SIZE = 256

internal data class DepthInput(val width: Int, val height: Int) {
    data class Fit(val x: Float, val y: Float)

    fun fit(aspect: Float): Fit {
        val relative = aspect / (width.toFloat() / height)
        return Fit(relative.coerceAtMost(1f), (1f / relative).coerceAtMost(1f))
    }
}

/** Relative inverse depth. Higher samples are nearer, with no assumed distance in meters. */
internal class MovieDepthEstimator private constructor(
    private val model: Model,
    private val interpreter: Interpreter,
) : AutoCloseable {
    private enum class Model(val label: String, val asset: String, val input: DepthInput, val type: DataType) {
        ZIP_DEPTH("ZipDepth", "depth/zipdepth-320x192-fp16.tflite", DepthInput(320, 192), DataType.FLOAT32),
        ZIP_DEPTH_FAST("ZipDepth Fast", "depth/zipdepth-320x192-int8.tflite", DepthInput(320, 192), DataType.FLOAT32),
        MIDAS("MiDaS", "depth/midas-v2-small-w8a8.tflite", DepthInput(256, 256), DataType.UINT8),
    }

    val name get() = model.label
    val input get() = model.input
    private val pixels = input.width * input.height
    private val isFloat = model.type == DataType.FLOAT32
    private val rgb = buffer(interpreter.getInputTensor(0).numBytes())
    private val depth = buffer(interpreter.getOutputTensor(0).numBytes())
    private val distribution = FloatArray((input.width + 1) / 2 * ((input.height + 1) / 2))
    private val normalization = DepthNormalization()
    private val quantizedValues = if (isFloat) null else interpreter.getInputTensor(0).quantizationParams().let { params ->
        ByteArray(256) { value ->
            (params.zeroPoint + (value / (255f * params.scale)).roundToInt()).coerceIn(0, 255).toByte()
        }
    }

    fun estimate(
        rgba: ByteBuffer,
        shot: Int = 0,
        capturedAt: Long = 0,
        fit: DepthInput.Fit = DepthInput.Fit(1f, 1f),
    ): ByteArray? {
        rgb.clear()
        // GL rows start at the bottom. Both models expect upright RGB in [0, 1].
        for (row in input.height - 1 downTo 0) {
            var offset = row * input.width * 4
            repeat(input.width) {
                repeat(3) { channel ->
                    val value = rgba.get(offset + channel).toInt() and 255
                    if (quantizedValues == null) rgb.putFloat(value / 255f) else rgb.put(quantizedValues[value])
                }
                offset += 4
            }
        }
        rgb.rewind()
        depth.clear()
        interpreter.run(rgb, depth)

        val columns = (input.width * fit.x).roundToInt().coerceIn(1, input.width)
        val rows = (input.height * fit.y).roundToInt().coerceIn(1, input.height)
        val left = (input.width - columns) / 2
        val top = (input.height - rows) / 2
        var count = 0
        for (y in top until top + rows step 2) {
            for (x in left until left + columns step 2) {
                val value = inverseDepth(y * input.width + x)
                if (value.isFinite()) distribution[count++] = value
            }
        }
        if (count < 16) return null
        Arrays.sort(distribution, 0, count)
        val low = distribution[(count - 1) * 5 / 100]
        val high = distribution[(count - 1) * 95 / 100]
        if (high - low < if (isFloat) .0001f else 4f) return null

        val range = normalization.update(low, high, shot, capturedAt)
        val normalized = ByteArray(DEPTH_SIZE * DEPTH_SIZE)
        for (y in 0 until DEPTH_SIZE) {
            val sourceRow = top + ((DEPTH_SIZE - 1 - y) * rows + rows / 2) / DEPTH_SIZE
            for (x in 0 until DEPTH_SIZE) {
                val sourceColumn = left + (x * columns + columns / 2) / DEPTH_SIZE
                val raw = inverseDepth(sourceRow * input.width + sourceColumn)
                val value = if (raw.isFinite()) ((raw - range.low) * range.scale).toInt().coerceIn(0, 255) else 107
                normalized[y * DEPTH_SIZE + x] = value.toByte()
            }
        }
        return normalized
    }

    private fun inverseDepth(index: Int): Float =
        if (isFloat) depth.getFloat(index * Float.SIZE_BYTES) else (depth.get(index).toInt() and 255).toFloat()

    override fun close() = interpreter.close()

    companion object {
        fun open(context: Context, choice: DepthModel = DepthModel.ZIP_DEPTH): MovieDepthEstimator {
            val model = when (choice) {
                DepthModel.ZIP_DEPTH -> Model.ZIP_DEPTH
                DepthModel.ZIP_DEPTH_FAST -> Model.ZIP_DEPTH_FAST
                DepthModel.MIDAS -> Model.MIDAS
            }
            if (model == Model.MIDAS) return open(context, model)
            return try {
                open(context, model)
            } catch (failure: Exception) {
                Log.w("CinemaDepth", "Using MiDaS because ${model.label} could not initialize", failure)
                open(context, Model.MIDAS)
            }
        }

        private fun open(context: Context, model: Model): MovieDepthEstimator {
            val weights = context.assets.openFd(model.asset).use { asset ->
                FileInputStream(asset.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.declaredLength)
                }
            }
            val interpreter = Interpreter(weights, Interpreter.Options().setNumThreads(2))
            try {
                val input = interpreter.getInputTensor(0)
                val output = interpreter.getOutputTensor(0)
                val (width, height) = model.input
                val sampleBytes = if (model.type == DataType.FLOAT32) Float.SIZE_BYTES else 1
                check(input.dataType() == model.type && input.shape().contentEquals(intArrayOf(1, height, width, 3)))
                check(output.dataType() == model.type && output.numBytes() == width * height * sampleBytes)
                return MovieDepthEstimator(model, interpreter)
            } catch (failure: RuntimeException) {
                interpreter.close()
                throw failure
            }
        }

        private fun buffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    }
}

/** Stabilizes the inverse-depth scale within each shot so a changing histogram cannot pump the picture. */
internal class DepthNormalization {
    internal data class Range(val low: Float, val scale: Float)
    private var scene: Int? = null
    private var low = 0f
    private var span = 0f
    private var previous = 0L

    fun update(minimum: Float, maximum: Float, shot: Int, time: Long): Range {
        val width = maximum - minimum
        if (scene != shot) {
            scene = shot
            low = minimum
            span = width
        } else {
            val elapsed = (time - previous).coerceIn(0L, 350L)
            val alpha = (1f - exp(-elapsed / 520f)).coerceAtLeast(.12f)
            low += (minimum - low) * alpha
            span += (width - span) * alpha
        }
        previous = time
        return Range(low, 255f / span)
    }
}
