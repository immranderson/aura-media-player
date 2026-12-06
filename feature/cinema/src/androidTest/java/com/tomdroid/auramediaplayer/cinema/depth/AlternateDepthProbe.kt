package com.tomdroid.auramediaplayer.cinema.depth

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter
import kotlin.math.abs
import kotlin.math.ceil

@RunWith(AndroidJUnit4::class)
class AlternateDepthProbe {
    @Test fun measureCandidateModels() {
        val directory = InstrumentationRegistry.getInstrumentation().context.filesDir
        val names = InstrumentationRegistry.getArguments().getString("candidateModels")
            ?.split(',') ?: listOf("depth_anything_v2_small_wi8_afp32.tflite")
        val files = names.map { File(directory, it) }.filter { it.isFile }
        assumeTrue(files.isNotEmpty())
        for (threads in listOf(2, 3, 4)) {
            var reference: FloatArray? = null
            for (file in files) {
                val sample = measure(file, threads)
                val prior = reference?.takeIf { it.size == sample.size }
                if (prior != null) {
                    val errors = sample.indices.map { abs(sample[it] - prior[it]) }.sorted()
                    Log.i("CinemaDepthProbe", "${file.name} meanError=${errors.average()} p95Error=${errors[(errors.size * .95).toInt()]}")
                }
                reference = reference ?: sample
            }
        }
    }

    private fun measure(file: File, threads: Int): FloatArray = RandomAccessFile(file, "r").use { stream ->
        val weights = stream.channel.map(FileChannel.MapMode.READ_ONLY, 0L, stream.length())
        Interpreter(weights, Interpreter.Options().setNumThreads(threads)).use { model ->
            model.allocateTensors()
            val input = ByteBuffer.allocateDirect(model.getInputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
            val floats = input.asFloatBuffer()
            for (i in 0 until floats.capacity()) floats.put(((i * 19 + i / 73) % 253) / 252f)
            val output = ByteBuffer.allocateDirect(model.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
            val samples = List(24) {
                input.rewind()
                output.rewind()
                val start = SystemClock.elapsedRealtimeNanos()
                model.run(input, output)
                (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            }
            val steady = samples.drop(4).sorted()
            Log.i("CinemaDepthProbe", "${file.name} threads=$threads warmup=${samples.take(4)} " +
                "p50=${steady[(steady.size - 1) / 2]} p95=${steady[ceil(steady.size * .95).toInt() - 1]}")
            output.clear()
            FloatArray(output.capacity() / Float.SIZE_BYTES).also { output.asFloatBuffer().get(it) }
        }
    }
}
