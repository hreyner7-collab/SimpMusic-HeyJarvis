package com.maxrave.simpmusic.alarm

import com.maxrave.logger.Logger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

private const val TAG = "WakeUpAlarmSchedulerJvm"
private const val WATCHDOG_INTERVAL_MS = 60_000L
private const val DRIFT_REARM_THRESHOLD_MS = 5_000L

actual class WakeUpAlarmScheduler actual constructor() {
    private data class ArmedAlarm(
        val triggerAtEpochMs: Long,
        val onTrigger: (String) -> Unit,
    )

    private val futures = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val armedAlarms = ConcurrentHashMap<String, ArmedAlarm>()

    // Lazily created single daemon thread so zero threads exist when no alarms are scheduled.
    private val executorLock = Any()
    @Volatile
    private var executor: ScheduledExecutorService? = null
    @Volatile
    private var watchdogFuture: ScheduledFuture<*>? = null

    private fun ensureExecutor(): ScheduledExecutorService =
        executor ?: synchronized(executorLock) {
            executor ?: Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "SimpMusic-AlarmScheduler").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY + 1
                }
            }.also { executor = it }
        }

    actual fun schedule(
        alarmId: String,
        triggerAtEpochMs: Long,
        onTrigger: (String) -> Unit,
    ) {
        cancel(alarmId)
        val armed = ArmedAlarm(triggerAtEpochMs, onTrigger)
        armedAlarms[alarmId] = armed
        scheduleInternal(alarmId, armed)
        ensureWatchdogRunning()
        val delayMs = (triggerAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
        Logger.i(TAG, "Scheduled desktop alarm '$alarmId' in ${delayMs}ms")
    }

    private fun scheduleInternal(
        alarmId: String,
        armed: ArmedAlarm,
    ) {
        val delayMs = (armed.triggerAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val ref = AtomicReference<ScheduledFuture<*>?>()
        val future =
            ensureExecutor().schedule(
                {
                    val own = ref.get()
                    if (own != null) {
                        futures.remove(alarmId, own)
                    }
                    if (!armedAlarms.remove(alarmId, armed)) {
                        // Cancelled or replaced before firing.
                        return@schedule
                    }
                    stopWatchdogIfIdle()
                    runCatching { armed.onTrigger(alarmId) }
                        .onFailure { Logger.e(TAG, "Alarm callback failed for '$alarmId': ${it.message}", it) }
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        ref.set(future)
        futures[alarmId] = future
        // If delayMs == 0 and the task already completed before futures[alarmId] was written, clean up.
        if (future.isDone) {
            futures.remove(alarmId, future)
        }
    }

    private fun ensureWatchdogRunning() {
        synchronized(executorLock) {
            if (armedAlarms.isEmpty()) return
            if (watchdogFuture?.let { !it.isCancelled && !it.isDone } == true) return
            watchdogFuture =
                ensureExecutor().scheduleWithFixedDelay(
                    { reconcileWallClockDrift() },
                    WATCHDOG_INTERVAL_MS,
                    WATCHDOG_INTERVAL_MS,
                    TimeUnit.MILLISECONDS,
                )
        }
    }

    private fun stopWatchdogIfIdle() {
        synchronized(executorLock) {
            if (armedAlarms.isEmpty()) {
                watchdogFuture?.cancel(false)
                watchdogFuture = null
            }
        }
    }

    /**
     * Reconciles ScheduledExecutorService's monotonic nanoTime queue against wall-clock epoch time
     * so alarms recover cleanly after Windows Sleep/Hibernate or NTP/DST clock jumps.
     */
    private fun reconcileWallClockDrift() {
        if (armedAlarms.isEmpty()) {
            stopWatchdogIfIdle()
            return
        }
        val now = System.currentTimeMillis()
        for ((alarmId, armed) in armedAlarms.entries.toList()) {
            val expectedDelayMs = armed.triggerAtEpochMs - now
            val existingFuture = futures[alarmId]
            if (expectedDelayMs <= 0L) {
                if (armedAlarms.remove(alarmId, armed)) {
                    if (existingFuture != null) {
                        futures.remove(alarmId, existingFuture)
                        existingFuture.cancel(false)
                    }
                    Logger.i(TAG, "Alarm '$alarmId' caught up after sleep/clock jump (${-expectedDelayMs}ms past due)")
                    runCatching { armed.onTrigger(alarmId) }
                        .onFailure { Logger.e(TAG, "Alarm callback failed for '$alarmId': ${it.message}", it) }
                }
            } else if (existingFuture == null || existingFuture.isCancelled || existingFuture.isDone) {
                scheduleInternal(alarmId, armed)
            } else {
                val remainingMonotonicMs = existingFuture.getDelay(TimeUnit.MILLISECONDS)
                if (abs(remainingMonotonicMs - expectedDelayMs) > DRIFT_REARM_THRESHOLD_MS) {
                    if (futures.remove(alarmId, existingFuture)) {
                        existingFuture.cancel(false)
                    }
                    Logger.i(TAG, "Re-arming alarm '$alarmId' after clock drift (monotonic=${remainingMonotonicMs}ms, wall=${expectedDelayMs}ms)")
                    scheduleInternal(alarmId, armed)
                }
            }
        }
        stopWatchdogIfIdle()
    }

    actual fun cancel(alarmId: String) {
        armedAlarms.remove(alarmId)
        futures.remove(alarmId)?.cancel(false)
        stopWatchdogIfIdle()
    }

    actual fun cancelAll() {
        armedAlarms.clear()
        val entries = futures.keys.toList()
        entries.forEach { futures.remove(it)?.cancel(false) }
        synchronized(executorLock) {
            watchdogFuture?.cancel(false)
            watchdogFuture = null
            executor?.shutdownNow()
            executor = null
        }
    }
}
