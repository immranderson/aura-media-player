package com.tomdroid.auramediaplayer.cinema.depth

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal const val DEPTH_SIZE = 256
private const val PIXELS = DEPTH_SIZE * DEPTH_SIZE
private const val MODEL = "depth/midas-v2-small-w8a8.tflite"

/** Relative inverse depth. Higher samples are nearer, with no assumed distance in meters. */
internal class MovieDepthEstimator(context: Context) : AutoCloseable {
    private val model = context.assets.openFd(MODEL).use { asset ->
        FileInputStream(asset.fileDescriptor).channel.use { channel ->
            channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.declaredLength)
        }
    }
    private val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
    private val rgb = ByteBuffer.allocateDirect(PIXELS * 3)
    private val depth = ByteBuffer.allocateDirect(PIXELS)
    private val histogram = IntArray(256)
    private val channelValues: ByteArray

    init {
        try {
            val input = interpreter.getInputTensor(0)
            val output = interpreter.getOutputTensor(0)
            check(input.dataType() == DataType.UINT8 && input.shape().contentEquals(intArrayOf(1, DEPTH_SIZE, DEPTH_SIZE, 3)))
            check(output.dataType() == DataType.UINT8 && output.numBytes() == PIXELS)
            val quantization = input.quantizationParams()
            channelValues = ByteArray(256) { value ->
                (quantization.zeroPoint + (value / (255f * quantization.scale)).roundToInt())
                    .coerceIn(0, 255).toByte()
            }
        } catch (failure: RuntimeException) {
            interpreter.close()
            throw failure
        }
    }

    fun estimate(rgba: ByteBuffer): ByteArray? {
        rgb.clear()
        // GL rows start at the bottom. MiDaS expects upright RGB in [0, 1], quantized
        // with the tensor's own scale and zero point.
        for (row in DEPTH_SIZE - 1 downTo 0) {
            var offset = row * DEPTH_SIZE * 4
            repeat(DEPTH_SIZE) {
                rgb.put(channelValues[rgba.get(offset).toInt() and 255])
                rgb.put(channelValues[rgba.get(offset + 1).toInt() and 255])
                rgb.put(channelValues[rgba.get(offset + 2).toInt() and 255])
                offset += 4
            }
        }
        rgb.rewind()
        depth.clear()
        interpreter.run(rgb, depth)

        histogram.fill(0)
        for (i in 0 until PIXELS step 4) histogram[depth.get(i).toInt() and 255]++
        val low = percentile(PIXELS / 4 * 5 / 100)
        val high = percentile(PIXELS / 4 * 95 / 100)
        if (high - low < 4) return null

        val normalized = ByteArray(PIXELS)
        for (y in 0 until DEPTH_SIZE) {
            val source = (DEPTH_SIZE - 1 - y) * DEPTH_SIZE
            for (x in 0 until DEPTH_SIZE) {
                val raw = depth.get(source + x).toInt() and 255
                normalized[y * DEPTH_SIZE + x] = ((raw - low) * 255 / (high - low)).coerceIn(0, 255).toByte()
            }
        }
        return normalized
    }

    private fun percentile(rank: Int): Int {
        var count = 0
        for (value in histogram.indices) {
            count += histogram[value]
            if (count > rank) return value
        }
        return histogram.lastIndex
    }

    override fun close() = interpreter.close()
}
