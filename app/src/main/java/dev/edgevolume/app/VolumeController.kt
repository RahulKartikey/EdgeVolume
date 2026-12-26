package dev.edgevolume.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class VolumeController(context: Context, private val prefs: Prefs) {

    enum class RingerResult {
        OK,
        NEEDS_DND_ACCESS,
        FAILED
    }

    data class AudioSnapshot(
        val volumes: Map<Int, Int>,
        val ringerMode: Int,
        val inCall: Boolean
    )

    private class PendingRequest(
        val target: Int,
        val onComplete: ((stream: Int, actual: Int, ok: Boolean) -> Unit)?
    )

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager =
        context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val minCache = ConcurrentHashMap<Int, Int>()
    private val maxCache = ConcurrentHashMap<Int, Int>()

    // Single lightweight worker keeps ALL AudioService Binder IPC off the 60/90Hz UI thread.
    private val pendingTargets = ConcurrentHashMap<Int, PendingRequest>()
    private val workerRunning = AtomicBoolean(false)
    private val ringerTransitioning = AtomicBoolean(false)

    // When OEM ROMs like Realme UI / ColorOS silently ignore setStreamVolume() during
    // foreground media playback, remember it for the current panel session to avoid wasted IPC.
    private val blockedDirectStreams = ConcurrentHashMap.newKeySet<Int>()

    fun resetSessionHints() {
        blockedDirectStreams.clear()
    }

    fun isInCall(): Boolean {
        val mode = try {
            audioManager.mode
        } catch (_: Throwable) {
            AudioManager.MODE_NORMAL
        }
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }

    fun hasPendingChange(stream: Int): Boolean = pendingTargets.containsKey(stream)

    fun isRingerTransitioning(): Boolean = ringerTransitioning.get()

    /**
     * Triggers the phone's own built-in stock volume overlay (Realme UI slider),
     * identical to pressing a hardware volume button once.
     */
    fun showNativeVolumeUi() {
        audioExecutor.execute {
            try {
                val stream = if (isInCall()) {
                    AudioManager.STREAM_VOICE_CALL
                } else {
                    AudioManager.STREAM_MUSIC
                }
                audioManager.adjustStreamVolume(
                    stream,
                    AudioManager.ADJUST_SAME,
                    AudioManager.FLAG_SHOW_UI
                )
            } catch (_: Throwable) {
                try {
                    audioManager.adjustVolume(AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                } catch (_: Throwable) {
                    // Ignored
                }
            }
        }
    }

    fun getMinVolume(stream: Int): Int {
        minCache[stream]?.let { return it }
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                audioManager.getStreamMinVolume(stream)
            } catch (_: Throwable) {
                0
            }
        } else {
            if (stream == AudioManager.STREAM_VOICE_CALL || stream == AudioManager.STREAM_ALARM) 1 else 0
        }
        minCache[stream] = min
        return min
    }

    fun getMaxVolume(stream: Int): Int {
        maxCache[stream]?.let { return it }
        val max = try {
            audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
        } catch (_: Throwable) {
            15
        }
        maxCache[stream] = max
        return max
    }

    fun getVolume(stream: Int): Int {
        return try {
            audioManager.getStreamVolume(stream)
        } catch (_: Throwable) {
            0
        }
    }

    fun readSnapshotSync(): AudioSnapshot {
        val inCall = isInCall()
        val map = HashMap<Int, Int>(5)
        if (inCall) {
            map[AudioManager.STREAM_VOICE_CALL] = getVolume(AudioManager.STREAM_VOICE_CALL)
        }
        map[AudioManager.STREAM_MUSIC] = getVolume(AudioManager.STREAM_MUSIC)
        map[AudioManager.STREAM_RING] = getVolume(AudioManager.STREAM_RING)
        map[AudioManager.STREAM_NOTIFICATION] = getVolume(AudioManager.STREAM_NOTIFICATION)
        map[AudioManager.STREAM_ALARM] = getVolume(AudioManager.STREAM_ALARM)
        return AudioSnapshot(
            volumes = map,
            ringerMode = getRingerMode(),
            inCall = inCall
        )
    }

    fun runAsync(task: () -> Unit) {
        audioExecutor.execute(task)
    }

    fun readSnapshotAsync(onResult: (AudioSnapshot) -> Unit) {
        audioExecutor.execute {
            val snap = readSnapshotSync()
            mainHandler.post { onResult(snap) }
        }
    }

    /**
     * Non-blocking volume change with per-stream latest-target coalescing and
     * per-request callback binding (prevents stale cross-stream callbacks).
     */
    fun setVolumeAsync(
        stream: Int,
        value: Int,
        onComplete: ((stream: Int, actual: Int, ok: Boolean) -> Unit)? = null
    ) {
        val min = getMinVolume(stream)
        val max = getMaxVolume(stream)
        val clamped = value.coerceIn(min, max)
        pendingTargets[stream] = PendingRequest(clamped, onComplete)
        if (workerRunning.compareAndSet(false, true)) {
            audioExecutor.execute { drainPendingTargets() }
        }
    }

    private fun drainPendingTargets() {
        try {
            while (true) {
                val entry = pendingTargets.entries.firstOrNull() ?: break
                val stream = entry.key
                val req = entry.value
                val (actual, ok) = applyVolumeBlocking(stream, req.target)

                // Only remove and invoke callback if no newer target replaced this request while running.
                if (pendingTargets.remove(stream, req)) {
                    val cb = req.onComplete
                    if (cb != null) {
                        mainHandler.post { cb(stream, actual, ok) }
                    }
                }
            }
        } finally {
            workerRunning.set(false)
            if (pendingTargets.isNotEmpty() && workerRunning.compareAndSet(false, true)) {
                audioExecutor.execute { drainPendingTargets() }
            }
        }
    }

    private fun applyVolumeBlocking(stream: Int, value: Int): Pair<Int, Boolean> {
        return try {
            val min = getMinVolume(stream)
            val max = getMaxVolume(stream)
            val target = value.coerceIn(min, max)

            // If user slides Ringtone up while phone is in Vibrate/Silent/DND mode,
            // exit DND and switch ringer back to NORMAL first so the volume change applies.
            if (stream == AudioManager.STREAM_RING && target > 0) {
                if (hasDndAccess()) {
                    try {
                        val filter = notificationManager.currentInterruptionFilter
                        if (filter == NotificationManager.INTERRUPTION_FILTER_ALARMS ||
                            filter == NotificationManager.INTERRUPTION_FILTER_NONE
                        ) {
                            notificationManager.setInterruptionFilter(
                                NotificationManager.INTERRUPTION_FILTER_ALL
                            )
                        }
                    } catch (_: Throwable) {
                        // Ignore
                    }
                }
                val ringer = getRawRingerMode()
                if (ringer != AudioManager.RINGER_MODE_NORMAL) {
                    try {
                        audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    } catch (_: Throwable) {
                        // Ignore if blocked by DND policy
                    }
                }
            }

            var current = getVolume(stream)
            if (current == target) {
                if (stream == AudioManager.STREAM_MUSIC && target > min) {
                    prefs.lastMediaVolume = target
                }
                return current to true
            }

            // 1) Try direct setStreamVolume if not already known blocked during this session.
            if (!blockedDirectStreams.contains(stream)) {
                audioManager.setStreamVolume(stream, target, 0)
                current = getVolume(stream)
                if (current != target) {
                    blockedDirectStreams.add(stream)
                }
            }

            // 2) Realme UI / ColorOS silently drops setStreamVolume() while another app plays media.
            //    Step cleanly via public adjustStreamVolume(); abort immediately if user moved slider.
            if (current != target) {
                val maxSteps = (max - min).coerceAtLeast(1)
                var steps = 0
                while (current != target && steps < maxSteps) {
                    val latest = pendingTargets[stream]
                    if (latest != null && latest.target != target) {
                        return current to false
                    }
                    val dir = if (target > current) {
                        AudioManager.ADJUST_RAISE
                    } else {
                        AudioManager.ADJUST_LOWER
                    }
                    audioManager.adjustStreamVolume(stream, dir, 0)
                    val next = getVolume(stream)
                    if (next == current) break
                    current = next
                    steps++
                }
            }

            // 3) Final public-API fallback if adjustStreamVolume stalled on media/call stream.
            if (current != target &&
                (stream == AudioManager.STREAM_MUSIC || stream == AudioManager.STREAM_VOICE_CALL)
            ) {
                val maxSteps = (max - min).coerceAtLeast(1)
                var steps = 0
                while (current != target && steps < maxSteps) {
                    val latest = pendingTargets[stream]
                    if (latest != null && latest.target != target) {
                        return current to false
                    }
                    val dir = if (target > current) {
                        AudioManager.ADJUST_RAISE
                    } else {
                        AudioManager.ADJUST_LOWER
                    }
                    audioManager.adjustSuggestedStreamVolume(dir, stream, 0)
                    val next = getVolume(stream)
                    if (next == current) break
                    current = next
                    steps++
                }
            }

            if (stream == AudioManager.STREAM_MUSIC && current > min) {
                prefs.lastMediaVolume = current
            }
            val ok = current == target
            if (!ok) {
                Log.d(TAG, "setVolume incomplete stream=$stream target=$target actual=$current")
            }
            current to ok
        } catch (_: SecurityException) {
            getVolume(stream) to false
        } catch (_: Throwable) {
            getVolume(stream) to false
        }
    }

    fun toggleMediaMute(
        currentDisplayedVol: Int,
        onComplete: ((stream: Int, actual: Int, ok: Boolean) -> Unit)? = null
    ): Int {
        val min = getMinVolume(AudioManager.STREAM_MUSIC)
        val max = getMaxVolume(AudioManager.STREAM_MUSIC)
        val target = if (currentDisplayedVol > min) {
            prefs.lastMediaVolume = currentDisplayedVol
            min
        } else {
            (prefs.lastMediaVolume.takeIf { it > min }
                ?: (max / 2).coerceAtLeast(min + 1)).coerceAtMost(max)
        }
        setVolumeAsync(AudioManager.STREAM_MUSIC, target, onComplete)
        return target
    }

    private fun getRawRingerMode(): Int {
        return try {
            audioManager.ringerMode
        } catch (_: Throwable) {
            AudioManager.RINGER_MODE_NORMAL
        }
    }

    private fun isDndSilentActive(): Boolean {
        return try {
            val filter = notificationManager.currentInterruptionFilter
            filter == NotificationManager.INTERRUPTION_FILTER_ALARMS ||
                filter == NotificationManager.INTERRUPTION_FILTER_NONE
        } catch (_: Throwable) {
            false
        }
    }

    fun getRingerMode(): Int {
        val raw = getRawRingerMode()
        if (raw == AudioManager.RINGER_MODE_SILENT) return AudioManager.RINGER_MODE_SILENT
        if (isDndSilentActive()) return AudioManager.RINGER_MODE_SILENT
        return raw
    }

    fun hasDndAccess(): Boolean {
        return try {
            notificationManager.isNotificationPolicyAccessGranted
        } catch (_: Throwable) {
            false
        }
    }

    fun setRingerModeAsync(mode: Int, onResult: (RingerResult, AudioSnapshot?) -> Unit) {
        if (mode == AudioManager.RINGER_MODE_SILENT && !hasDndAccess()) {
            mainHandler.post { onResult(RingerResult.NEEDS_DND_ACCESS, null) }
            return
        }
        ringerTransitioning.set(true)
        audioExecutor.execute {
            val result = try {
                when (mode) {
                    AudioManager.RINGER_MODE_SILENT -> {
                        // 1) Try native RINGER_MODE_SILENT first
                        audioManager.ringerMode = AudioManager.RINGER_MODE_SILENT
                        if (getRawRingerMode() != AudioManager.RINGER_MODE_SILENT) {
                            // 2) Try stepping via VIBRATE -> SILENT
                            audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                            try {
                                Thread.sleep(50L)
                            } catch (_: InterruptedException) {
                                // Ignore
                            }
                            audioManager.ringerMode = AudioManager.RINGER_MODE_SILENT
                        }
                        // 3) Realme UI / ColorOS silently drops AudioManager.setRingerMode(SILENT)
                        //    whenever the caller is an overlay over another app (Launcher, WhatsApp, etc.).
                        //    Fall back to official NotificationManager INTERRUPTION_FILTER_ALARMS
                        //    (silences all calls, messages & vibrations while keeping alarms active).
                        if (getRawRingerMode() != AudioManager.RINGER_MODE_SILENT && hasDndAccess()) {
                            audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                            notificationManager.setInterruptionFilter(
                                NotificationManager.INTERRUPTION_FILTER_ALARMS
                            )
                        }
                    }

                    else -> {
                        // Exiting Silent / DND cleanly before switching to Ring or Vibrate
                        if (hasDndAccess() && isDndSilentActive()) {
                            notificationManager.setInterruptionFilter(
                                NotificationManager.INTERRUPTION_FILTER_ALL
                            )
                            try {
                                Thread.sleep(35L)
                            } catch (_: InterruptedException) {
                                // Ignore
                            }
                        }
                        audioManager.ringerMode = mode
                    }
                }

                if (getRingerMode() == mode) {
                    RingerResult.OK
                } else if (!hasDndAccess()) {
                    RingerResult.NEEDS_DND_ACCESS
                } else {
                    RingerResult.FAILED
                }
            } catch (_: SecurityException) {
                RingerResult.NEEDS_DND_ACCESS
            } catch (_: Throwable) {
                RingerResult.FAILED
            } finally {
                ringerTransitioning.set(false)
            }
            val snap = if (result == RingerResult.OK || result == RingerResult.FAILED) {
                readSnapshotSync()
            } else {
                null
            }
            mainHandler.post { onResult(result, snap) }
        }
    }

    companion object {
        private const val TAG = "EdgeVolume"
        private val audioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "ev-audio").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY + 1
            }
        }
    }
}
