package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ComponentName
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.DisplayMetrics
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.roundToInt

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
internal annotation class UseNativeCompactProfile

/** Holds the current user's compact profile through the marked fixture's Activity lifetime. */
internal object AndroidNativeCompactProfile {
    private const val COMPACT_WIDTH_DP = 320
    private const val COMPACT_FONT_SCALE = 2f
    private const val FONT_SCALE = "font_scale"
    private const val FORCED_DENSITY = "display_density_forced"
    private const val MIN_FORCED_DPI = 72
    private const val SETTLE_MS = 10_000L
    private const val POLL_MS = 100L
    private val decimal = Regex("[+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

    internal data class Snapshot(
        val userId: Int,
        val widthPx: Int,
        val heightPx: Int,
        val physicalDensityDpi: Int,
        val effectiveDensityDpi: Int,
        val forcedDensitySetting: String?,
        val fontScaleSetting: String?,
        val densityDpi: Int,
        val screenWidthDp: Int,
        val screenHeightDp: Int,
        val fontScale: Float,
        val orientation: Int,
    )

    private data class DisplaySize(val widthPx: Int, val heightPx: Int)

    private data class DisplayValue<T : Any>(val physical: T, val forced: T?) {
        val effective: T get() = forced ?: physical
    }

    private data class FontState(val scale: Float, val setting: String?)
    private data class ActivityOwner(val taskId: Int, val component: ComponentName)

    /** Place this outside the Compose rule so setup precedes launch and cleanup follows close. */
    fun rule(): TestRule = TestRule { base, description ->
        if (description.getAnnotation(UseNativeCompactProfile::class.java) == null) {
            base
        } else {
            object : Statement() {
                override fun evaluate() = withCompactProfile { base.evaluate() }
            }
        }
    }

    fun snapshot(): Snapshot {
        val userId = currentUser()
        val size = displayValue("size", ::readSize).effective
        val density = displayValue("density", String::toIntOrNull)
        val forcedDensity = setting(userId, "secure", FORCED_DENSITY)
        val fontScale = setting(userId, "system", FONT_SCALE)
        val config = configuration()
        return Snapshot(
            userId, size.widthPx, size.heightPx, density.physical, density.effective,
            forcedDensity, fontScale, config.densityDpi, config.screenWidthDp,
            config.screenHeightDp, config.fontScale, config.orientation,
        )
    }

    /**
     * Runs a fixture while the current user's actual display density and font scale are compact.
     * The block launches and closes its Activity inside this scope.
     * If instrumentation is killed, the host must restore or dispose of the guest before reuse.
     */
    fun <T> withCompactProfile(block: () -> T): T {
        val before = snapshot()
        val compactDpi = (before.widthPx * DisplayMetrics.DENSITY_DEFAULT.toFloat() / COMPACT_WIDTH_DP)
            .roundToInt()
        val changesDensity = before.effectiveDensityDpi != compactDpi
        checkRestorable(before, changesDensity)
        check(compactDpi >= MIN_FORCED_DPI) {
            "Display width ${before.widthPx}px needs unsupported density $compactDpi"
        }

        var densityAttempted = false
        var fontAttempted = false
        var fontSettled = false
        var activitiesBefore: Set<ActivityOwner>? = null
        var primary: Throwable? = null
        try {
            if (changesDensity) {
                checkCurrentUser(before.userId)
                densityAttempted = true
                shell("wm density $compactDpi")
            }
            if (before.fontScale != COMPACT_FONT_SCALE) {
                fontAttempted = true
                changeFont(before.userId, COMPACT_FONT_SCALE)
                fontSettled = true
            }
            await("Apply native ${COMPACT_WIDTH_DP}dp at ${COMPACT_FONT_SCALE} font scale", ::configuration) {
                it.densityDpi == compactDpi && it.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    it.screenWidthDp == COMPACT_WIDTH_DP && it.fontScale == COMPACT_FONT_SCALE
            }
            val compact = snapshot()
            check(compact.userId == before.userId && compact.widthPx == before.widthPx &&
                compact.heightPx == before.heightPx && compact.physicalDensityDpi == before.physicalDensityDpi &&
                compact.effectiveDensityDpi == compactDpi && compact.densityDpi == compactDpi &&
                compact.orientation == Configuration.ORIENTATION_PORTRAIT &&
                compact.screenWidthDp == COMPACT_WIDTH_DP && compact.fontScale == COMPACT_FONT_SCALE
            ) {
                "Compact profile at ${compactDpi}dpi must preserve the portrait display. Before $before. Observed $compact"
            }
            activitiesBefore = onMain("read live fixture Activities") {
                liveActivities().mapTo(mutableSetOf(), ::owner)
            }
            return block()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            val cleanup = mutableListOf<Throwable>()
            val earlierActivities = activitiesBefore
            if (primary != null && earlierActivities != null) {
                recover(cleanup, "Close any surviving Activity from the failed compact fixture") {
                    finishFixtureActivities(earlierActivities)
                }
            }
            if (densityAttempted) {
                recover(cleanup, "Restore effective display density") { restoreDensity(before) }
                recover(cleanup, "Restore the original density setting") {
                    restoreSetting(before.userId, "secure", FORCED_DENSITY, before.forcedDensitySetting)
                }
            }
            if (fontAttempted) {
                if (!fontSettled) {
                    recover(cleanup, "Settle the interrupted font change") { settleInterruptedFont(before) }
                }
                recover(cleanup, "Restore effective font scale") {
                    if (configuration().fontScale != before.fontScale) {
                        changeFont(before.userId, before.fontScale)
                    }
                }
                recover(cleanup, "Restore the original font scale setting") {
                    restoreSetting(before.userId, "system", FONT_SCALE, before.fontScaleSetting)
                }
            }
            recover(cleanup, "Verify the original native profile") {
                await("Restore $before", ::snapshot) { it == before }
            }
            val original = primary
            if (original != null) {
                cleanup.forEach(original::addSuppressed)
            } else if (cleanup.isNotEmpty()) {
                throw cleanup.first().also { first -> cleanup.drop(1).forEach(first::addSuppressed) }
            }
        }
    }

    private fun checkRestorable(before: Snapshot, changesDensity: Boolean) {
        check(before.orientation == Configuration.ORIENTATION_PORTRAIT && before.widthPx < before.heightPx) {
            "Compact fixture needs a portrait display. Observed $before"
        }
        val rawDensity = before.forcedDensitySetting
        val storedDensity = if (rawDensity.isNullOrEmpty()) before.physicalDensityDpi else rawDensity.toIntOrNull()
        val densityCanBeSet = before.effectiveDensityDpi == before.physicalDensityDpi ||
            before.effectiveDensityDpi >= MIN_FORCED_DPI
        check(storedDensity == before.effectiveDensityDpi &&
            before.densityDpi == before.effectiveDensityDpi && densityCanBeSet
        ) { "Cannot restore the starting density exactly. Observed $before" }
        // Android 15 can retain a forced flag at the physical DPI. Both WindowManager setters
        // clear that flag at this DPI, and the density readback hides it.
        val ambiguousDensityOverride = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            !rawDensity.isNullOrEmpty() && storedDensity == before.physicalDensityDpi
        check(!changesDensity || !ambiguousDensityOverride) {
            "Cannot verify exact restoration of an explicit override at the physical DPI. Observed $before"
        }

        val rawFont = before.fontScaleSetting
        val storedFont = if (rawFont == null) 1f else rawFont.takeIf(decimal::matches)?.toFloatOrNull()
        check(storedFont == before.fontScale && before.fontScale.isFinite() && before.fontScale > 0f) {
            "Cannot restore the starting font scale exactly. Observed $before"
        }
    }

    private fun restoreDensity(before: Snapshot) {
        checkCurrentUser(before.userId)
        val density = displayValue("density", String::toIntOrNull).effective
        val rawDensity = setting(before.userId, "secure", FORCED_DENSITY)
        if (density != before.effectiveDensityDpi || (before.forcedDensitySetting == "" && rawDensity != "")) {
            if (before.effectiveDensityDpi == before.physicalDensityDpi) {
                shell("wm density reset")
            } else {
                shell("wm density ${before.effectiveDensityDpi}")
            }
        }
    }

    private fun settleInterruptedFont(before: Snapshot) {
        val original = FontState(before.fontScale, before.fontScaleSetting)
        val compact = FontState(COMPACT_FONT_SCALE, COMPACT_FONT_SCALE.toString())
        await("Resolve the interrupted native font change", { fontState(before.userId) }) {
            it == original || it == compact
        }
    }

    private fun changeFont(userId: Int, scale: Float) {
        checkCurrentUser(userId)
        // Android persists its own canonical value after updating the configuration. A different
        // spelling of the same number lets us observe that write before restoring raw presence.
        shell("settings --user $userId put system $FONT_SCALE 0$scale")
        val expected = FontState(scale, scale.toString())
        await("Settle native font scale $scale", { fontState(userId) }) { it == expected }
    }

    private fun fontState(userId: Int): FontState =
        FontState(configuration().fontScale, setting(userId, "system", FONT_SCALE))

    private fun restoreSetting(userId: Int, table: String, key: String, expected: String?) {
        val actual = setting(userId, table, key)
        if (actual == expected) return
        when (expected) {
            null -> shell("settings --user $userId delete $table $key")
            "" -> error("Reset $table/$key should have restored the empty value. Observed $actual")
            else -> shell("settings --user $userId put $table $key $expected")
        }
    }

    private fun currentUser(): Int {
        val result = shell("am get-current-user").trim()
        return checkNotNull(result.toIntOrNull()?.takeIf { it >= 0 }) {
            "Cannot identify the current Android user. Observed $result"
        }
    }

    private fun checkCurrentUser(expected: Int) {
        val actual = currentUser()
        check(actual == expected) { "Expected Android user $expected. Observed $actual" }
    }

    private fun setting(userId: Int, table: String, key: String): String? {
        val output = shell("settings --user $userId get $table $key")
        val line = output.removeSuffix("\n").removeSuffix("\r")
        check(output.endsWith('\n') && '\n' !in line && '\r' !in line) {
            "Cannot read $table/$key for user $userId. Observed $output"
        }
        return line.takeUnless { it == "null" }
    }

    private fun <T : Any> displayValue(name: String, parse: (String) -> T?): DisplayValue<T> {
        val output = shell("wm $name").trim()
        val lines = output.lines()
        val physicalPrefix = "Physical $name: "
        val overridePrefix = "Override $name: "
        check(lines.size in 1..2 && lines[0].startsWith(physicalPrefix) &&
            (lines.size == 1 || lines[1].startsWith(overridePrefix))
        ) { "Cannot read wm $name. Observed $output" }
        val physical = checkNotNull(parse(lines[0].removePrefix(physicalPrefix))) {
            "Invalid wm $name. Observed $output"
        }
        val forced = lines.getOrNull(1)?.let {
            checkNotNull(parse(it.removePrefix(overridePrefix))) { "Invalid wm $name override. Observed $output" }
        }
        return DisplayValue(physical, forced)
    }

    private fun readSize(size: String): DisplaySize? {
        val dimensions = size.split('x')
        if (dimensions.size != 2) return null
        val width = dimensions[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val height = dimensions[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return DisplaySize(width, height)
    }

    private fun configuration(): Configuration = onMain("read application Configuration") {
        Configuration(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration)
    }

    private fun liveActivities(): List<Activity> {
        val targetPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        return Stage.values().filter { it != Stage.DESTROYED }
            .flatMap { monitor.getActivitiesInStage(it) }
            .filter { it.componentName.packageName == targetPackage }
    }

    private fun owner(activity: Activity): ActivityOwner = ActivityOwner(activity.taskId, activity.componentName)

    private fun finishFixtureActivities(earlier: Set<ActivityOwner>) {
        val finishing = onMain("finish Activities opened within the compact fixture") {
            liveActivities().filter { owner(it) !in earlier }.onEach { it.finish() }.mapTo(mutableSetOf(), ::owner)
        }
        if (finishing.isEmpty()) return
        await("Wait for compact fixture Activities to close", {
            onMain("read remaining compact fixture Activities") {
                liveActivities().map(::owner).filter { it in finishing }
            }
        }) { it.isEmpty() }
    }

    private fun <T> onMain(operation: String, block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "$operation requires the instrumentation test thread" }
        val task = FutureTask<T> { block() }
        check(Handler(Looper.getMainLooper()).post(task)) { "Cannot $operation" }
        try {
            return task.get(SETTLE_MS, TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: TimeoutException) {
            task.cancel(false)
            throw IllegalStateException("Timed out trying to $operation", failure)
        } catch (failure: InterruptedException) {
            task.cancel(false)
            Thread.currentThread().interrupt()
            throw failure
        }
    }

    private fun <T> await(operation: String, read: () -> T, ready: (T) -> Boolean): T {
        val deadline = SystemClock.elapsedRealtime() + SETTLE_MS
        var last = read()
        while (!ready(last) && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(POLL_MS)
            last = read()
        }
        check(ready(last)) { "$operation. Timed out with $last" }
        return last
    }

    private fun recover(failures: MutableList<Throwable>, operation: String, action: () -> Unit) {
        val interrupted = Thread.interrupted()
        try {
            action()
        } catch (failure: Throwable) {
            failures += IllegalStateException(operation, failure)
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun shell(command: String): String {
        val automation = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation) {
            "UiAutomation is unavailable for $command"
        }
        return ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    }
}
