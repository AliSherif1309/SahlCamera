package com.sahl.camera

import android.os.Handler
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Abstraction over delayed watchdog scheduling so [CaptureGuard] can be unit-tested
 * deterministically without an Android Looper.
 */
interface WatchdogScheduler {
    interface Handle {
        fun cancel()
    }

    fun schedule(delayMs: Long, task: () -> Unit): Handle
}

class HandlerWatchdogScheduler(private val handler: Handler) : WatchdogScheduler {
    override fun schedule(delayMs: Long, task: () -> Unit): WatchdogScheduler.Handle {
        val runnable = Runnable { task() }
        handler.postDelayed(runnable, delayMs)
        return object : WatchdogScheduler.Handle {
            override fun cancel() {
                handler.removeCallbacks(runnable)
            }
        }
    }
}

/**
 * Serializes photo captures so overlapping `takePicture()` calls cannot stack in CameraX's
 * TakePictureManager, and provides a watchdog timeout to recover if the Camera2 HAL stalls.
 */
class CaptureGuard(
    private val scheduler: WatchdogScheduler,
    private val defaultTimeoutMs: Long = DEFAULT_WATCHDOG_TIMEOUT_MS
) {
    private val lock = Any()
    private var seq: Long = 0L
    private var activeToken: Long = 0L
    private var activeHandle: WatchdogScheduler.Handle? = null

    fun isInFlight(): Boolean = synchronized(lock) { activeToken != 0L }

    fun tryAcquire(
        timeoutMs: Long = defaultTimeoutMs,
        onTimeout: (token: Long) -> Unit
    ): Long? {
        val token: Long
        synchronized(lock) {
            if (activeToken != 0L) return null
            seq += 1L
            token = seq
            activeToken = token
            activeHandle = scheduler.schedule(timeoutMs) {
                val timedOut = synchronized(lock) {
                    if (activeToken == token) {
                        activeToken = 0L
                        activeHandle = null
                        true
                    } else {
                        false
                    }
                }
                if (timedOut) {
                    onTimeout(token)
                }
            }
        }
        return token
    }

    fun renewWatchdog(
        token: Long,
        timeoutMs: Long = defaultTimeoutMs,
        onTimeout: (token: Long) -> Unit
    ): Boolean {
        synchronized(lock) {
            if (activeToken != token || token == 0L) return false
            activeHandle?.cancel()
            activeHandle = scheduler.schedule(timeoutMs) {
                val timedOut = synchronized(lock) {
                    if (activeToken == token) {
                        activeToken = 0L
                        activeHandle = null
                        true
                    } else {
                        false
                    }
                }
                if (timedOut) {
                    onTimeout(token)
                }
            }
            return true
        }
    }

    fun release(token: Long): Boolean {
        val handle: WatchdogScheduler.Handle?
        synchronized(lock) {
            if (activeToken != token || token == 0L) return false
            activeToken = 0L
            handle = activeHandle
            activeHandle = null
        }
        handle?.cancel()
        return true
    }

    fun forceReset() {
        val handle: WatchdogScheduler.Handle?
        synchronized(lock) {
            seq += 1L
            activeToken = 0L
            handle = activeHandle
            activeHandle = null
        }
        handle?.cancel()
    }

    companion object {
        const val DEFAULT_WATCHDOG_TIMEOUT_MS = 6_000L
    }
}

/**
 * Single-worker coalescing queue for thumbnail decodes: intermediate rapid-shot requests are
 * dropped before starting, and any superseded result is discarded instead of delivered to the UI.
 */
class ThumbnailCoalescer<Req : Any, Res : Any>(
    private val decodeExecutor: Executor,
    private val deliverExecutor: Executor,
    private val decoder: (request: Req, isSuperseded: () -> Boolean) -> Res?,
    private val onDiscard: (Res) -> Unit = {},
    private val onCancelInFlight: () -> Unit = {}
) {
    private val lock = Any()
    private var latestSeq: Long = 0L
    private var pendingRequest: Req? = null
    private var pendingSeq: Long = 0L
    private var pendingDeliver: ((Res?) -> Unit)? = null
    private var workerRunning: Boolean = false
    private var decodingInFlight: Boolean = false
    private var cancelled: Boolean = false

    fun submit(request: Req, onResult: (Res?) -> Unit): Long {
        val seq: Long
        var shouldStartWorker = false
        var shouldCancelInFlight = false
        synchronized(lock) {
            cancelled = false
            latestSeq += 1L
            seq = latestSeq
            pendingRequest = request
            pendingSeq = seq
            pendingDeliver = onResult
            if (decodingInFlight) {
                shouldCancelInFlight = true
            }
            if (!workerRunning) {
                workerRunning = true
                shouldStartWorker = true
            }
        }
        if (shouldCancelInFlight) {
            try {
                onCancelInFlight()
            } catch (_: Exception) { }
        }
        if (shouldStartWorker) {
            try {
                decodeExecutor.execute { drain() }
            } catch (_: RejectedExecutionException) {
                synchronized(lock) {
                    workerRunning = false
                }
            }
        }
        return seq
    }

    private fun drain() {
        while (true) {
            val req: Req
            val seq: Long
            val deliver: (Res?) -> Unit
            synchronized(lock) {
                val nextReq = pendingRequest
                val nextDeliver = pendingDeliver
                if (cancelled || nextReq == null || nextDeliver == null) {
                    workerRunning = false
                    decodingInFlight = false
                    return
                }
                req = nextReq
                seq = pendingSeq
                deliver = nextDeliver
                pendingRequest = null
                pendingDeliver = null
                decodingInFlight = true
            }

            val res: Res? = try {
                decoder(req) {
                    synchronized(lock) { cancelled || seq != latestSeq }
                }
            } catch (_: Exception) {
                null
            } finally {
                synchronized(lock) {
                    decodingInFlight = false
                }
            }

            val supersededBeforePost = synchronized(lock) { cancelled || seq != latestSeq }
            if (supersededBeforePost) {
                if (res != null) {
                    try { onDiscard(res) } catch (_: Exception) { }
                }
                continue
            }

            try {
                deliverExecutor.execute {
                    val supersededAtDelivery = synchronized(lock) { cancelled || seq != latestSeq }
                    if (supersededAtDelivery) {
                        if (res != null) {
                            try { onDiscard(res) } catch (_: Exception) { }
                        }
                    } else {
                        deliver(res)
                    }
                }
            } catch (_: RejectedExecutionException) {
                if (res != null) {
                    try { onDiscard(res) } catch (_: Exception) { }
                }
            }
        }
    }

    fun cancelAll() {
        var shouldCancelInFlight = false
        synchronized(lock) {
            cancelled = true
            latestSeq += 1L
            pendingRequest = null
            pendingDeliver = null
            if (decodingInFlight) {
                shouldCancelInFlight = true
            }
        }
        if (shouldCancelInFlight) {
            try {
                onCancelInFlight()
            } catch (_: Exception) { }
        }
    }
}
