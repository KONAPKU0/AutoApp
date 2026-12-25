package com.konpaku.autoapp.device

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import com.konpaku.autoapp.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Shizuku UserService. No application process, launcher activity or UI references. */
class GameDevice @JvmOverloads constructor(private val application: Context? = null) : IGameDevice.Stub() {
    private val shell: Context by lazy {
        // A UserService gets a package Context on modern Shizuku. An older server
        // only has ActivityThread's system context, so use that as a fallback.
        val base = application ?: run {
            val type = Class.forName("android.app.ActivityThread")
            val thread = type.getMethod("currentActivityThread").invoke(null)
                ?: type.getMethod("systemMain").invoke(null)
            type.getMethod("getSystemContext").invoke(thread) as Context
        }
        base.createPackageContext("com.android.shell", 0)
    }
    private val displays by lazy {
        // A shared system DisplayManager would attribute the display to "android".
        // Construct a manager with the Shizuku process' actual package identity.
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(shell)
    }
    private val tasks by lazy { checkNotNull(shell.getSystemService(ActivityManager::class.java)) }
    private val handoff = DisplayHandoff()
    private val displayField by lazy {
        ActivityManager.RunningTaskInfo::class.java.getField("displayId").apply { isAccessible = true }
    }
    private val input by lazy { DisplayTouch(shell) }
    private var game = ""
    private var manualOnly = false
    private var virtual: VirtualDisplay? = null
    private val displayId get() = virtual?.display?.displayId ?: -1
    private var source: Surface? = null
    private var screen: Bitmap? = null
    private var density = 0
    private var nativeReady = false
    private var lastActivity = 0L

    // Never inherit the caller's Binder identity for nested system service calls.
    private inline fun <T> asService(fallback: T, block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        return try { block() } catch (e: Throwable) {
            Log.e(TAG, "Game display operation failed", e)
            fallback
        } finally { Binder.restoreCallingIdentity(token) }
    }

    private fun loadCapture() {
        if (nativeReady) return
        try {
            System.loadLibrary("autoapp_capture")
        } catch (error: UnsatisfiedLinkError) {
            @Suppress("DEPRECATION")
            val libraryDir = shell.packageManager.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)
                .nativeLibraryDir ?: throw error
            System.load(File(libraryDir, "libautoapp_capture.so").absolutePath)
        }
        nativeReady = true
    }

    @Synchronized
    override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = asService(-1) {
        require(pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")))
        require(width in 240..2560 && height in 240..2560 && dpi in 80..640)
        val bitmap = screen
        if (pkg == game && bitmap?.width == width && bitmap.height == height && dpi == density &&
            current(pkg)) return@asService displayId
        releaseDisplay()
        // Some devices remove a released display asynchronously. Do not allocate a
        // second surface or launch another game while the old one is still visible.
        if (!handoff.awaitRelease({ displays.getDisplay(it)?.isValid == true }, SystemClock::sleep))
            return@asService DISPLAY_BUSY
        try {
            val app = checkNotNull(shell.packageManager.getLaunchIntentForPackage(pkg)?.component) {
                "No launcher activity for $pkg"
            }
            check(app.packageName == pkg)
            val vd = DisplayAllocation(displays).allocate {
                loadCapture()
                game = pkg
                density = dpi
                val surface = checkNotNull(CaptureBridge.open(width, height))
                session = SystemClock.elapsedRealtimeNanos()
                source = surface
                screen = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
                newDisplay(width, height, dpi, surface).also { virtual = it }
            } ?: return@asService DISPLAY_BUSY
            val id = displayId
            check(id > Display.DEFAULT_DISPLAY && vd.display.isValid)
            // am is the shell launcher. The package manager supplies the exact activity.
            // No shell interpretation, stop flag, or arbitrary command received via Binder.
            val launch = ProcessBuilder("/system/bin/am", "start", "--display", id.toString(),
                "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                "-f", "0x10800000", "-n", app.flattenToString()).redirectErrorStream(true).start()
            if (!launch.waitFor(12, TimeUnit.SECONDS)) {
                launch.destroy()
                error("Launching game timed out")
            }
            val response = launch.inputStream.bufferedReader().use { it.readText() }
            check(launch.exitValue() == 0 && !response.contains("Error:")) {
                "Launching on display $id failed: " + response.take(384)
            }
            val deadline = SystemClock.uptimeMillis() + 10000L
            while (SystemClock.uptimeMillis() < deadline) {
                if (current(pkg)) return@asService id
                SystemClock.sleep(125)
            }
            error("No visible game task and frame on display $id")
        } catch (e: Throwable) {
            releaseDisplay()
            throw e
        }
    }

    // MAA-Meow VirtualDisplayManager tiers. Never mirror the physical display.
    private fun newDisplay(width: Int, height: Int, dpi: Int, surface: Surface): VirtualDisplay {
        val base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            (1 shl 6) or (1 shl 8) // supports touch, destroy display contents on removal
        val feedback = if (Build.VERSION.SDK_INT >= 33) 1 shl 13 else 0
        val trusted = if (Build.VERSION.SDK_INT >= 33) (1 shl 10) or (1 shl 11) or (1 shl 12) else 0
        val focus = if (Build.VERSION.SDK_INT >= 34) (1 shl 14) or (1 shl 16) else 0
        val group = if (Build.VERSION.SDK_INT >= 34) 1 shl 15 else 0
        for (extra in listOf(trusted or group or focus, trusted or focus, focus, 0).distinct()) {
            try {
                val flags = base or feedback or extra
                val vd = displays.createVirtualDisplay(GAME_DISPLAY, width, height, dpi, surface, flags)
                    ?: continue
                Log.i(TAG, "Virtual display ${vd.display.displayId} ${width}x$height flags=$flags")
                return vd
            } catch (e: RuntimeException) {
                Log.w(TAG, "Display tier $extra unavailable", e)
            }
        }
        error("No supported virtual-display configuration")
    }

    @Suppress("DEPRECATION")
    private fun current(pkg: String): Boolean {
        val id = displayId
        if (id <= Display.DEFAULT_DISPLAY || pkg != game || virtual?.display?.isValid != true ||
            !CaptureBridge.hasFrame()) return false
        val top = tasks.getRunningTasks(100).firstOrNull { displayField.getInt(it) == id }
            ?: return false
        if (Build.VERSION.SDK_INT >= 34 && !top.isVisible) return false
        val component = top.topActivity ?: return false
        if (component.packageName != game) return false
        manualOnly = manualScreen(component.className)
        val now = SystemClock.uptimeMillis()
        if (now - lastActivity > 4000) {
            lastActivity = now
            DisplayActivity.pulse(id, now)
        }
        return true
    }

    @Synchronized
    override fun valid(pkg: String): Boolean = asService(false) {
        current(pkg).also { if (!it && pkg == game && displayId > 0) input.cancel(displayId) }
    }

    @Synchronized
    override fun preview(surface: Surface?) {
        try {
            asService(Unit) {
                loadCapture()
                CaptureBridge.attach(surface?.takeIf { it.isValid })
            }
        } finally {
            // The Binder parcel has its own reference. EGL retains the native window.
            surface?.release()
        }
    }

    @Synchronized
    override fun frame(): ByteArray? = asService<ByteArray?>(null) {
        val bitmap = screen ?: return@asService null
        if (!current(game)) return@asService null
        // SDK windows stay out of recordings, failure diagnostics, and AI requests.
        if (manualOnly) return@asService ByteArray(0)
        encodeFrame(bitmap)
    }

    @Synchronized
    override fun localFrame(pkg: String): ByteArray? = asService<ByteArray?>(null) {
        val bitmap = screen ?: return@asService null
        if (!current(pkg)) return@asService null
        // A game can use the same SDK activity for its menus and sign-in. Local
        // playback checks the actual screen. Recheck ownership after compression.
        encodeFrame(bitmap)?.takeIf { current(pkg) }
    }

    private var session = 0L
    @Synchronized
    override fun snapshot(pkg: String?, stamp: LongArray?): ByteArray? = asService<ByteArray?>(null) {
        val bitmap = screen ?: return@asService null
        if (stamp == null || stamp.size != 4 || !current(game)) return@asService null
        if (!pkg.isNullOrEmpty() && pkg != game) return@asService null
        stamp[0] = session
        stamp[3] = if (manualOnly) 1L else 0L
        if (manualOnly && pkg.isNullOrEmpty()) return@asService ByteArray(0)
        encodeFrame(bitmap, stamp)?.takeIf { current(game) && (pkg == game || !manualOnly) }?.also {
            if (manualOnly) stamp[3] = 1L
        }
    }

    private fun encodeFrame(bitmap: Bitmap, stamp: LongArray = LongArray(4)): ByteArray? {
        if (!CaptureBridge.copy(bitmap,stamp)) return null
        val stream = ByteArrayOutputStream(192 * 1024)
        for (quality in intArrayOf(89, 72, 50, 32)) {
            stream.reset()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)) return null
            if (stream.size() < 700 * 1024) return stream.toByteArray()
        }
        return null
    }

    @Synchronized
    override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean = asService(false) {
        val id = displayId
        if (id <= Display.DEFAULT_DISPLAY) return@asService false
        if (action == MotionEvent.ACTION_CANCEL) return@asService input.cancel(id)
        val bitmap = screen ?: return@asService false
        if (x !in 0 until bitmap.width || y !in 0 until bitmap.height ||
            (action == MotionEvent.ACTION_DOWN && !current(game))) {
            input.cancel(id)
            return@asService false
        }
        input.send(id, action, x, y, contact)
    }

    private fun releaseDisplay() {
        val id = displayId
        handoff.releasing(id)
        if (id > 0) runCatching { input.cancel(id) }
        game = ""
        // If the binder call fails, keep the handle so the next stop can retry it.
        runCatching { virtual?.release() }.onSuccess { virtual = null }
        source?.release()
        source = null
        if (nativeReady) CaptureBridge.close()
        screen?.recycle()
        screen = null
    }

    @Synchronized
    override fun stop() = asService(Unit) {
        releaseDisplay()
        if (nativeReady) CaptureBridge.attach(null)
    }

    @Synchronized
    override fun destroy() {
        asService(Unit) {
            releaseDisplay()
            if (nativeReady) CaptureBridge.shutdown()
        }
        exitProcess(0)
    }

    private companion object {
        const val TAG = "AutoApp.Device"
    }
}

private val privateActivity = Regex(
    "(?:Login|SignIn|Password|Captcha|Verification|Payment|Checkout|RealName|AccountAuth)Activity$",
    RegexOption.IGNORE_CASE
)

internal fun manualScreen(activity: String) =
    activity.endsWith(".FoundationActivity", ignoreCase = true) || privateActivity.containsMatchIn(activity)

internal object CaptureBridge {
    external fun open(width: Int, height: Int): Surface?
    external fun copy(bitmap: Bitmap, stamp: LongArray): Boolean
    external fun hasFrame(): Boolean
    external fun attach(surface: Surface?)
    external fun close()
    external fun shutdown()
}
