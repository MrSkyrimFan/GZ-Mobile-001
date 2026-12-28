package com.greenezone.gzphotoeditor

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularRawCameraSource
import com.greenezone.gzphotoeditor.editor.hasExposureOnlyPrecisionDevelop
import com.greenezone.gzphotoeditor.editor.writeDevelopedPng
import org.junit.Test
import org.junit.runner.RunWith

/** Direct generated-input control. No editor, camera asset, provider, preview, or saved state. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularGeneratedDevelopTest {
    @Test(timeout = 460_000L)
    fun calibratedGeneratedSensorWritesFullSizePng() {
        val start = SystemClock.elapsedRealtime()
        val cutoff = start + 420_000L
        val trace = Trace(start)
        val destination = GeneratedDevelopWitness { phase, bytes -> trace.step(phase, bytes) }
        val worker = Thread({
            try {
                develop(trace, destination, cutoff)
            } catch (failure: Throwable) {
                trace.fail(failure, destination.size)
            }
        }, "generated-develop")
        worker.isDaemon = true
        var interrupted = false
        try {
            trace.step("START")
            worker.start()
            joinUntil(worker, cutoff)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(!worker.isAlive && SystemClock.elapsedRealtime() < cutoff)
            check(trace.verified || trace.failure != null)
        } catch (failure: Throwable) {
            interrupted = failure is InterruptedException
            trace.fail(failure)
        } finally {
            val drain = minOf(cutoff, SystemClock.elapsedRealtime()) + 30_000L
            try {
                if (worker.isAlive) worker.interrupt()
                trace.step("DRAIN")
                while (worker.isAlive && SystemClock.elapsedRealtime() < drain) {
                    try {
                        joinUntil(worker, drain)
                    } catch (stop: InterruptedException) {
                        interrupted = true
                        trace.fail(stop)
                    }
                }
                check(!worker.isAlive && SystemClock.elapsedRealtime() < drain)
                // The worker is the sole writer and reader. Never clear a still-owned buffer.
                destination.release()
                check(SystemClock.elapsedRealtime() < drain)
                trace.step("RETIRED")
                trace.finish(drain)
            } catch (failure: Throwable) {
                if (failure is InterruptedException) interrupted = true
                trace.fail(failure)
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        trace.failure?.let { throw it }
    }

    private fun joinUntil(worker: Thread, deadline: Long) {
        while (worker.isAlive) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            worker.join(remaining)
        }
    }

    private fun develop(trace: Trace, destination: GeneratedDevelopWitness, cutoff: Long) {
        val thread = Thread.currentThread()
        fun active() {
            check(!thread.isInterrupted && trace.failure == null && SystemClock.elapsedRealtime() < cutoff)
        }
        fun phase(name: String) {
            active()
            trace.step(name, destination.size)
            active()
        }
        phase("INPUT")
        val identity = GeneratedSensorStream.identity
        val format = RegularPrecisionFormat.CANON_500D_CR2
        val source = GeneratedSensorStream.pinned(::active).use { input ->
            check(identity.matchesFormat(format))
            phase("PINNED")
            phase("OPEN")
            RegularDevelopSource.open(input, format, identity, ::active).also {
                check(input.read() == -1 && it is RegularRawCameraSource)
                check(it.identity == identity && it.format == format)
            }
        }
        phase("DECODED")
        val json = """{"image_width":4752,"image_height":3168,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[1600,0,2352,0,1600,1584,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0025,0,0,0,0]}}"""
        val profile = json.byteInputStream().use { OpenCvLensProfile.read(it, 4752, 3168, ::active) }
        check(profile.sha256 == "2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84")
        check(profile.focalX == 1600.0 && profile.focalY == 1600.0)
        check(profile.centerX == 2352.0 && profile.centerY == 1584.0 && profile.radial1 == .0025)
        check(profile.radial2 == 0.0 && profile.radial3 == 0.0 && profile.tangent1 == 0.0 && profile.tangent2 == 0.0)
        check(profile.matchesSource(format, identity))
        val document = EditDocument(grade = Grade(exposure = .5f),
            precisionLens = RegularLensEdits(calibrationProfile = profile))
        check(!document.hasExposureOnlyPrecisionDevelop())
        phase("WRITE")
        destination.use { stream ->
            val info = source.writeDevelopedPng(stream, document, scratchDirectory = null,
                sharpenOutput = false, checkActive = ::active)
            check(info == PrecisionPng16.Info(4752, 3168, false, 0))
            phase("ENCODED")
        }
        phase("CLOSED")
        phase("VERIFY")
        destination.verify(::active)
        phase("VERIFIED")
        trace.verified = true
    }

    // Sparse process-external evidence. Output milestones measure bytes, never inferred sensor rows.
    private class Trace(private val start: Long) {
        private var phase = "START"
        private var written = 0
        @Volatile var verified = false
        @Volatile var failure: AssertionError? = null
            private set

        private fun message(result: String): String =
            "GZ_GENERATED phase=$phase bytes=$written elapsedMs=${SystemClock.elapsedRealtime() - start} result=$result"

        @Synchronized fun step(name: String, count: Int = written) {
            phase = name
            written = count
            Log.i("GZGen519", message("STEP"))
        }

        @Synchronized fun fail(cause: Throwable, bytes: Int = written) {
            val existing = failure
            if (existing == null) {
                written = bytes
                val text = message("FAIL")
                failure = AssertionError(text, cause)
                Log.i("GZGen519", text)
            } else if (cause !== existing) {
                existing.addSuppressed(cause)
            }
        }

        fun finish(drain: Long) {
            fun guard() {
                val now = SystemClock.elapsedRealtime()
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                check(now < drain)
            }
            guard()
            if (failure != null) return
            check(phase == "RETIRED" && verified)
            val text = message("PASS")
            guard()
            Log.i("GZGen519", text)
            // Logging may block. A marker alone cannot establish successful completion.
            guard()
        }
    }
}
