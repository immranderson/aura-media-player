package com.tomdroid.auramediaplayer.cinema.depth

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20.*
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.tomdroid.auramediaplayer.cinema.DepthSynthesis
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The decoder writes to a SurfaceTexture. Only the small model input is read back to the CPU.
 * One EGL thread owns motion, textures and the destination surface. Inference may lag independently.
 */
internal class StereoVideoBridge(
    context: Context,
    scope: CoroutineScope,
    private val output: Surface,
    private val width: Int,
    private val height: Int,
) {
    private data class Sample(
        val rgba: ByteBuffer,
        val generation: Int,
        val capturedAt: Long,
        val motion: MovieMotion.Frame,
    )

    private data class DepthMap(
        val texture: Int,
        val capturedAt: Long,
        val motion: MovieMotion.Frame,
        val uploadedAt: Long,
    )

    private val thread = HandlerThread("Cinema stereo GL").also { it.start() }
    private val handler = Handler(thread.looper)
    private val inputReady = CompletableDeferred<Surface>()
    private val modelReady = CompletableDeferred<Unit>()
    private val firstFrame = CompletableDeferred<Unit>()
    private val error = CompletableDeferred<Throwable>()
    private val samples = Channel<Sample>(capacity = 1)

    private var display = EGL14.EGL_NO_DISPLAY
    private var window = EGL14.EGL_NO_SURFACE
    private var contextHandle = EGL14.EGL_NO_CONTEXT
    private var decoderTexture: SurfaceTexture? = null
    private var decoderSurface: Surface? = null
    private var program = 0
    private var videoTexture = 0
    private val depthTextures = IntArray(2)
    private var captureTexture = 0
    private var motionTexture = 0
    private var alignedDepthTexture = 0
    private val localTextures = IntArray(2)
    private val textures = IntArray(8)
    private val framebuffers = IntArray(3)
    private val localMotion = Array(2) { LocalDepthMotion() }
    private val motion = MovieMotion()
    private val thumbnail = ByteBuffer.allocateDirect(MovieMotion.WIDTH * MovieMotion.HEIGHT * 4)
    private var confidence = 0f
    private var previousFrame = 0L
    private var previousTimestamp = Long.MIN_VALUE
    private var lastMotion: MovieMotion.Frame? = null
    private data class Presentation(val flat: Boolean, val synthesis: DepthSynthesis)
    private var presentation = Presentation(false, DepthSynthesis.SMOOTH)
    private var lastDrawnPresentation = presentation
    private var strength = .018f
    private var inFlight: Sample? = null
    private var queuedCut: Sample? = null
    private var generation = 0
    private var lastCapture = 0L
    private val metrics = DepthPlaybackMetrics()
    private var stopped = false
    private var currentMap: DepthMap? = null
    private var fadingMap: DepthMap? = null
    private var reportedInference = false
    private val coordinates = ByteBuffer.allocateDirect(VERTICES.size * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(VERTICES); rewind() }
    private val captures = Array(2) { ByteBuffer.allocateDirect(DEPTH_SIZE * DEPTH_SIZE * 4) }
    private val upload = ByteBuffer.allocateDirect(DEPTH_SIZE * DEPTH_SIZE)
    private val transform = FloatArray(16)
    private var positionAttribute = 0
    private var transformUniform = 0
    private var strengthUniform = 0
    private var inputUniform = 0
    private var depthOffsetUniform = 0
    private var fadingOffsetUniform = 0
    private var blendUniform = 0
    private var edgeAwareUniform = 0

    private val inference = scope.launch(Dispatchers.Default) {
        try {
            MovieDepthEstimator(context.applicationContext).use { model ->
                modelReady.complete(Unit)
                for (sample in samples) {
                    val start = SystemClock.uptimeMillis()
                    val depth = model.estimate(sample.rgba, sample.generation, sample.capturedAt)
                    val elapsed = SystemClock.uptimeMillis() - start
                    handler.post {
                        val accepted = sample.generation == generation && !stopped && depth != null
                        metrics.estimate(elapsed, accepted, SystemClock.uptimeMillis())
                        if (accepted) {
                            try {
                                uploadDepth(depth, sample)
                                if (!reportedInference) {
                                    Log.i(TAG, "MiDaS depth rendered, inference ${elapsed} ms")
                                    reportedInference = true
                                }
                            } catch (failure: RuntimeException) {
                                fail(failure)
                            }
                        }
                        inFlight = null
                        val priority = queuedCut
                        queuedCut = null
                        if (!stopped && priority != null && priority.generation == generation) submit(priority)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            modelReady.completeExceptionally(failure)
            error.complete(failure)
        } catch (failure: LinkageError) {
            val problem = IllegalStateException("Depth runtime is unavailable", failure)
            modelReady.completeExceptionally(problem)
            error.complete(problem)
        }
    }

    suspend fun start(): Surface {
        modelReady.await()
        handler.post {
            try { inputReady.complete(initialize()) } catch (failure: RuntimeException) { fail(failure) }
        }
        return inputReady.await()
    }

    suspend fun awaitFirstFrame() = firstFrame.await()
    suspend fun awaitFailure(): Nothing = throw error.await()

    fun setStrength(value: Float) { handler.post { strength = value.coerceIn(0f, .03f) } }

    fun setPresentation(flat: Boolean, paused: Boolean, synthesis: DepthSynthesis = DepthSynthesis.SMOOTH) {
        handler.post {
            if (stopped) return@post
            presentation = Presentation(flat, synthesis)
            val frame = lastMotion
            if (paused && frame != null && lastDrawnPresentation != presentation) {
                try {
                    submitPicture(frame, SystemClock.uptimeMillis(), System.nanoTime())
                } catch (failure: RuntimeException) {
                    fail(failure)
                }
            }
        }
    }

    fun resetDepth() {
        handler.post {
            motion.reset()
            lastMotion = null
            invalidateDepth()
        }
    }

    private fun invalidateDepth() {
        generation++
        currentMap = null
        fadingMap = null
        queuedCut = null
        confidence = 0f
        lastCapture = 0L
    }

    suspend fun close() = withContext(NonCancellable) {
        val finished = CompletableDeferred<Unit>()
        handler.post {
            stopped = true
            generation++
            try {
                releaseGl()
            } finally {
                finished.complete(Unit)
                thread.quitSafely()
            }
        }
        samples.close()
        inference.cancelAndJoin()
        finished.await()
    }

    private fun fail(problem: RuntimeException) {
        stopped = true
        inputReady.completeExceptionally(problem)
        firstFrame.completeExceptionally(problem)
        error.complete(problem)
    }

    private fun initialize(): Surface {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY)
        check(EGL14.eglInitialize(display, null, 0, null, 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
        ), 0, configs, 0, 1, count, 0) && count[0] > 0) { "No EGL window configuration" }
        val config = checkNotNull(configs[0])
        contextHandle = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(contextHandle != EGL14.EGL_NO_CONTEXT) { "Could not create stereo GL context" }
        window = EGL14.eglCreateWindowSurface(display, config, output, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, contextHandle)) {
            "Could not attach stereo output surface"
        }

        glGenTextures(textures.size, textures, 0)
        videoTexture = textures[0]
        depthTextures[0] = textures[1]
        depthTextures[1] = textures[2]
        captureTexture = textures[3]
        motionTexture = textures[4]
        alignedDepthTexture = textures[5]
        localTextures[0] = textures[6]
        localTextures[1] = textures[7]

        glActiveTexture(GL_TEXTURE0)
        configureTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture)
        glActiveTexture(GL_TEXTURE1)
        for (texture in depthTextures) {
            configureTexture(GL_TEXTURE_2D, texture)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, DEPTH_SIZE, DEPTH_SIZE,
                0, GL_LUMINANCE, GL_UNSIGNED_BYTE, null)
        }
        glGenFramebuffers(framebuffers.size, framebuffers, 0)
        configureCapture(framebuffers[0], captureTexture, DEPTH_SIZE, DEPTH_SIZE)
        configureCapture(framebuffers[1], motionTexture, MovieMotion.WIDTH, MovieMotion.HEIGHT)
        configureCapture(framebuffers[2], alignedDepthTexture, DEPTH_SIZE, DEPTH_SIZE)
        for (texture in localTextures) {
            configureTexture(GL_TEXTURE_2D, texture)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, LocalDepthMotion.COLUMNS, LocalDepthMotion.ROWS,
                0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        }
        glBindTexture(GL_TEXTURE_2D, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)

        program = link()
        glUseProgram(program)
        glUniform1i(glGetUniformLocation(program, "movie"), 0)
        glUniform1i(glGetUniformLocation(program, "depth"), 1)
        glUniform1i(glGetUniformLocation(program, "fadingDepth"), 2)
        glUniform1i(glGetUniformLocation(program, "localMotion"), 3)
        glUniform1i(glGetUniformLocation(program, "fadingMotion"), 4)
        glUniform1i(glGetUniformLocation(program, "alignedDepth"), 5)
        depthOffsetUniform = glGetUniformLocation(program, "depthOffset")
        fadingOffsetUniform = glGetUniformLocation(program, "fadingOffset")
        blendUniform = glGetUniformLocation(program, "depthBlend")
        edgeAwareUniform = glGetUniformLocation(program, "edgeAware")
        positionAttribute = glGetAttribLocation(program, "point")
        transformUniform = glGetUniformLocation(program, "textureTransform")
        strengthUniform = glGetUniformLocation(program, "strength")
        inputUniform = glGetUniformLocation(program, "modelInput")
        glEnableVertexAttribArray(positionAttribute)
        glVertexAttribPointer(positionAttribute, 2, GL_FLOAT, false, 0, coordinates)
        check(glGetError() == GL_NO_ERROR) { "Could not initialize the stereo shaders" }

        val texture = SurfaceTexture(videoTexture)
        decoderTexture = texture
        texture.setDefaultBufferSize(width / 2, height)
        texture.setOnFrameAvailableListener({ available ->
            if (!stopped) {
                try { render(available) } catch (failure: RuntimeException) { fail(failure) }
            }
        }, handler)
        return Surface(texture).also { decoderSurface = it }
    }

    private fun configureTexture(target: Int, texture: Int) {
        glBindTexture(target, texture)
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    private fun configureCapture(framebuffer: Int, texture: Int, width: Int, height: Int) {
        configureTexture(GL_TEXTURE_2D, texture)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "Depth input buffer incomplete" }
    }

    private fun render(texture: SurfaceTexture) {
        val start = SystemClock.uptimeMillis()
        texture.updateTexImage()
        val timestamp = texture.timestamp
        if (timestamp == previousTimestamp) return
        previousTimestamp = timestamp
        texture.getTransformMatrix(transform)
        glUniformMatrix4fv(transformUniform, 1, false, transform, 0)

        readVideo(framebuffers[1], MovieMotion.WIDTH, MovieMotion.HEIGHT, thumbnail, 2)
        val movieFrame = motion.update(thumbnail)
        if (movieFrame.cut) {
            metrics.cut(start)
            invalidateDepth()
        }

        lastMotion = movieFrame
        val map = currentMap
        val frameDelta = (start - previousFrame).coerceIn(0L, 75L)
        previousFrame = start
        if (map != null) {
            val age = start - map.capturedAt
            val freshness = falloff(age.toFloat(), 350f, 620f)
            // Each patch evaluates its own match. Use the global confidence only for map age.
            val target = freshness
            val timeConstant = if (target < confidence) 40f else 75f
            confidence += (target - confidence) * (1f - exp(-frameDelta / timeConstant))
        }
        submitPicture(movieFrame, start, timestamp)
        metrics.frame(start, SystemClock.uptimeMillis(), map?.capturedAt?.takeIf { confidence > .02f && !presentation.flat })
        firstFrame.complete(Unit)

        val running = inFlight
        if (movieFrame.cut || (running == null && start - lastCapture >= 90L)) {
            val capture = if (running?.rgba === captures[0]) captures[1] else captures[0]
            readVideo(framebuffers[0], DEPTH_SIZE, DEPTH_SIZE, capture, 1)
            val sample = Sample(capture, generation, start, movieFrame)
            lastCapture = start
            // A native inference cannot be interrupted. Keep the cut frame in the spare
            // buffer and submit it as soon as the worker returns, without waiting for another frame.
            if (running == null) submit(sample) else queuedCut = sample
        }
    }

    private fun submitPicture(movieFrame: MovieMotion.Frame, now: Long, timestamp: Long) {
        val map = currentMap
        if (map == null || presentation.flat) {
            glUniform1i(inputUniform, 3)
        } else {
            reprojectDepth(map, movieFrame, now)
            glUniform1f(strengthUniform, strength * confidence)
            glUniform1i(edgeAwareUniform, if (presentation.synthesis == DepthSynthesis.EDGE_AWARE) 1 else 0)
            glUniform1i(inputUniform, 0)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, window, timestamp)
        check(EGL14.eglSwapBuffers(display, window)) { "Stereo output stopped accepting frames" }
        lastDrawnPresentation = presentation
    }

    /** Reproject on the small depth grid once per decoder frame, before either eye samples it. */
    private fun reprojectDepth(map: DepthMap, movieFrame: MovieMotion.Frame, now: Long) {
        val blend = ((now - map.uploadedAt) / 100f).coerceIn(0f, 1f)
        val fading = fadingMap?.takeIf { blend < 1f }
        bindDepth(GL_TEXTURE1, map, movieFrame, depthOffsetUniform)
        bindMotion(GL_TEXTURE3, map, movieFrame, now)
        if (fading != null) {
            bindDepth(GL_TEXTURE2, fading, movieFrame, fadingOffsetUniform)
            bindMotion(GL_TEXTURE4, fading, movieFrame, now)
        } else {
            // Both samplers must have a complete texture even when the blend skips the older map.
            glActiveTexture(GL_TEXTURE2)
            glBindTexture(GL_TEXTURE_2D, map.texture)
            glActiveTexture(GL_TEXTURE4)
            glBindTexture(GL_TEXTURE_2D, localTextures[if (map.texture == depthTextures[0]) 0 else 1])
        }
        glUniform1f(blendUniform, if (fading == null) 1f else blend * blend * (3f - 2f * blend))
        glActiveTexture(GL_TEXTURE5)
        // Keep the sampler complete while ensuring it does not reference the render target.
        glBindTexture(GL_TEXTURE_2D, map.texture)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[2])
        glViewport(0, 0, DEPTH_SIZE, DEPTH_SIZE)
        glUniform1i(inputUniform, 4)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glBindTexture(GL_TEXTURE_2D, alignedDepthTexture)
    }

    private fun bindMotion(unit: Int, map: DepthMap, frame: MovieMotion.Frame, now: Long) {
        val slot = if (map.texture == depthTextures[0]) 0 else 1
        glActiveTexture(unit)
        glBindTexture(GL_TEXTURE_2D, localTextures[slot])
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, LocalDepthMotion.COLUMNS, LocalDepthMotion.ROWS,
            GL_RGBA, GL_UNSIGNED_BYTE, localMotion[slot].encode(frame, map.motion, now))
    }

    private fun submit(sample: Sample) {
        if (samples.trySend(sample).isSuccess) inFlight = sample
    }

    private fun readVideo(framebuffer: Int, width: Int, height: Int, pixels: ByteBuffer, pass: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glViewport(0, 0, width, height)
        glUniform1i(inputUniform, pass)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        pixels.clear()
        glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        check(glGetError() == GL_NO_ERROR) { "Could not sample the video frame for depth" }
    }

    private fun bindDepth(unit: Int, map: DepthMap, frame: MovieMotion.Frame, offsetUniform: Int) {
        glActiveTexture(unit)
        glBindTexture(GL_TEXTURE_2D, map.texture)
        glUniform2f(offsetUniform, frame.x - map.motion.x, frame.y - map.motion.y)
    }

    private fun falloff(value: Float, minimum: Float, maximum: Float): Float {
        val t = ((value - minimum) / (maximum - minimum)).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }

    private fun uploadDepth(depth: ByteArray, sample: Sample) {
        val texture = if (currentMap?.texture == depthTextures[0]) depthTextures[1] else depthTextures[0]
        upload.clear()
        upload.put(depth)
        upload.flip()
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, texture)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, DEPTH_SIZE, DEPTH_SIZE, GL_LUMINANCE, GL_UNSIGNED_BYTE, upload)
        check(glGetError() == GL_NO_ERROR) { "Could not upload the depth map" }
        fadingMap = currentMap
        currentMap = DepthMap(texture, sample.capturedAt, sample.motion, SystemClock.uptimeMillis())
    }

    private fun link(): Int {
        val vertex = compile(GL_VERTEX_SHADER, VERTEX)
        val fragment = compile(GL_FRAGMENT_SHADER, FRAGMENT)
        val linked = glCreateProgram()
        glAttachShader(linked, vertex)
        glAttachShader(linked, fragment)
        glLinkProgram(linked)
        glDeleteShader(vertex)
        glDeleteShader(fragment)
        val result = IntArray(1)
        glGetProgramiv(linked, GL_LINK_STATUS, result, 0)
        check(result[0] != 0) { glGetProgramInfoLog(linked) }
        return linked
    }

    private fun compile(type: Int, source: String): Int {
        val shader = glCreateShader(type)
        glShaderSource(shader, source)
        glCompileShader(shader)
        val result = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, result, 0)
        check(result[0] != 0) { glGetShaderInfoLog(shader) }
        return shader
    }

    private fun releaseGl() {
        decoderTexture?.setOnFrameAvailableListener(null)
        decoderSurface?.release()
        decoderTexture?.release()
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (window != EGL14.EGL_NO_SURFACE && contextHandle != EGL14.EGL_NO_CONTEXT) {
                if (program != 0) glDeleteProgram(program)
                glDeleteTextures(textures.size, textures, 0)
                glDeleteFramebuffers(framebuffers.size, framebuffers, 0)
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (contextHandle != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, contextHandle)
            EGL14.eglTerminate(display)
        }
    }

    private companion object {
        const val TAG = "CinemaDepth"
        val VERTICES = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        const val VERTEX = """
            attribute vec2 point;
            varying vec2 uv;
            void main() {
                uv = point * 0.5 + 0.5;
                gl_Position = vec4(point, 0.0, 1.0);
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES movie;
            uniform sampler2D depth;
            uniform sampler2D fadingDepth;
            uniform sampler2D localMotion;
            uniform sampler2D fadingMotion;
            uniform sampler2D alignedDepth;
            uniform vec2 depthOffset;
            uniform vec2 fadingOffset;
            uniform float depthBlend;
            uniform mat4 textureTransform;
            uniform float strength;
            uniform int modelInput;
            uniform int edgeAware;
            varying vec2 uv;

            float disparity(sampler2D map, sampler2D motion, vec2 uv, vec2 offset) {
                vec3 match = texture2D(motion, uv).rgb;
                vec2 correction = (match.rg * 255.0 - 128.0) / 127.0 *
                    vec2(${LocalDepthMotion.SEARCH}.0 / ${MovieMotion.WIDTH}.0,
                         ${LocalDepthMotion.SEARCH}.0 / ${MovieMotion.HEIGHT}.0);
                vec2 shifted = uv - offset - correction;
                vec2 edge = min(shifted, 1.0 - shifted);
                float validity = smoothstep(0.0, 0.04, min(edge.x, edge.y));
                return (texture2D(map, shifted).r - 0.42) * validity * match.b;
            }

            float movieDepth(vec2 uv) {
                return texture2D(alignedDepth, uv).r - 0.42;
            }

            vec3 colorAt(vec2 uv) {
                return texture2D(movie, (textureTransform * vec4(uv, 0.0, 1.0)).xy).rgb;
            }

            void main() {
                vec2 source = uv;
                if (modelInput == 4) {
                    float current = disparity(depth, localMotion, uv, depthOffset);
                    if (depthBlend < 1.0) current = mix(disparity(fadingDepth, fadingMotion, uv, fadingOffset), current, depthBlend);
                    gl_FragColor = vec4(current + 0.42, 0.0, 0.0, 1.0);
                    return;
                }
                if (modelInput == 2) {
                    vec2 delta = vec2(0.25 / ${MovieMotion.WIDTH}.0, 0.25 / ${MovieMotion.HEIGHT}.0);
                    gl_FragColor = vec4(0.25 * (colorAt(uv + delta) + colorAt(uv - delta) +
                        colorAt(uv + vec2(delta.x, -delta.y)) + colorAt(uv + vec2(-delta.x, delta.y))), 1.0);
                    return;
                }
                if (modelInput == 0 || modelInput == 3) {
                    bool right = uv.x >= 0.5;
                    vec2 eye = vec2(uv.x * 2.0 - (right ? 1.0 : 0.0), uv.y);
                    source = eye;
                    if (modelInput == 0 && strength > 0.0) {
                        // Converge at an intermediate depth and mask disparity at the frame boundary.
                        float edge = smoothstep(0.0, 0.065, min(eye.x, 1.0 - eye.x));
                        float direction = (right ? -1.0 : 1.0) * edge * strength;
                        float first = movieDepth(eye);
                        float second = movieDepth(eye + vec2(-direction * first, 0.0));
                        vec2 shift = vec2(-direction, 0.0);
                    source = eye + shift * mix(first, second, 0.55);
                    if (edgeAware == 1 && abs(first - second) > 0.10) {
                        // At a discontinuity, choose the source that reprojects closest to this
                        // pixel. Attenuate stereo where neither source consistently covers it.
                        vec2 firstSource = eye + shift * first;
                        vec2 secondSource = eye + shift * second;
                        float firstError = abs(second - first);
                        float secondError = abs(movieDepth(secondSource) - second);
                        vec2 nearMatch = firstError <= secondError ? firstSource : secondSource;
                        float confidence = 1.0 - smoothstep(0.10, 0.38, min(firstError, secondError));
                        float blend = smoothstep(0.10, 0.22, firstError);
                        source = mix(source, mix(eye, nearMatch, confidence), blend);
                    }
                    source = clamp(source, 0.0, 1.0);
                    }
                }
                gl_FragColor = vec4(colorAt(source), 1.0);
            }
        """
    }
}
