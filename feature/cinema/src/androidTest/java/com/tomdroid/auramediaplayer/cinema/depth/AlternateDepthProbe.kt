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

@RunWith(AndroidJUnit4::class)
class AlternateDepthProbe {
    @Test fun measureCandidateModels() {
        val directory = InstrumentationRegistry.getInstrumentation().context.filesDir
        val file = File(directory, "depth_anything_v2_small_wi8_afp32.tflite")
        assumeTrue(file.isFile)
        RandomAccessFile(file, "r").use { stream ->
            val weights = stream.channel.map(FileChannel.MapMode.READ_ONLY, 0L, stream.length())
            for (threads in listOf(2, 4)) {
                Interpreter(weights, Interpreter.Options().setNumThreads(threads)).use { model ->
                    model.allocateTensors()
                    val input = ByteBuffer.allocateDirect(model.getInputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
                    val floats = input.asFloatBuffer()
                    for (i in 0 until floats.capacity()) floats.put((i % 173) / 86f - 1f)
                    val output = ByteBuffer.allocateDirect(model.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
                    val milliseconds = List(5) {
                        input.rewind()
                        output.rewind()
                        val start = SystemClock.elapsedRealtime()
                        model.run(input, output)
                        SystemClock.elapsedRealtime() - start
                    }
                    Log.i("CinemaDepthProbe", "Depth Anything V2 Small, CPU threads=$threads inferenceMs=$milliseconds input=${model.getInputTensor(0).shape().toList()}")
                }
            }
        }
    }
}
