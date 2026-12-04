package com.sahl.camera

import java.io.File
import java.io.IOException

/**
 * Owns the directory, frame list, and in-flight/cleanup synchronization for a single burst capture
 * session so late CameraX callbacks or overlapping bursts cannot race with directory deletion.
 */
class BurstSession<T>(
    val dir: File,
    val maxFrames: Int = 20
) {
    data class WrittenFrame(
        val file: File,
        val index: Int
    )

    private val lock = Any()
    private val frames = mutableListOf<T>()
    private var acceptingFrames = true
    private var inFlight = false
    private var writing = false
    private var cleanupRequested = false
    private var frameCounter = 0

    fun currentCount(): Int = synchronized(lock) { frameCounter }

    fun tryBeginFrame(): Boolean = synchronized(lock) {
        if (!acceptingFrames || cleanupRequested || inFlight || frameCounter >= maxFrames) {
            false
        } else {
            inFlight = true
            true
        }
    }

    fun writeFrame(bytes: ByteArray): WrittenFrame? {
        val idx: Int = synchronized(lock) {
            if (!acceptingFrames || cleanupRequested) return null
            writing = true
            frameCounter + 1
        }

        val targetFile = File(dir, "frame_$idx.jpg")
        val wroteOk = try {
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
                false
            } else {
                targetFile.writeBytes(bytes)
                true
            }
        } catch (_: IOException) {
            runCatching { targetFile.delete() }
            false
        }

        val shouldDeleteDir: Boolean
        val accepted: Boolean
        synchronized(lock) {
            writing = false
            if (wroteOk && acceptingFrames && !cleanupRequested) {
                frameCounter = idx
                accepted = true
            } else {
                accepted = false
            }
            shouldDeleteDir = cleanupRequested && !inFlight && !writing
        }

        if (!accepted) {
            runCatching { targetFile.delete() }
        }
        if (shouldDeleteDir) {
            runCatching { dir.deleteRecursively() }
        }
        return if (accepted) WrittenFrame(targetFile, idx) else null
    }

    fun addFrameIfOpen(frame: T): Boolean = synchronized(lock) {
        if (!acceptingFrames || cleanupRequested) {
            false
        } else {
            frames.add(frame)
            true
        }
    }

    fun finishFrame() {
        val shouldDeleteDir = synchronized(lock) {
            inFlight = false
            cleanupRequested && !writing
        }
        if (shouldDeleteDir) {
            runCatching { dir.deleteRecursively() }
        }
    }

    fun closeAndSnapshot(): List<T> = synchronized(lock) {
        acceptingFrames = false
        frames.toList()
    }

    fun requestCleanup() {
        val shouldDeleteDir = synchronized(lock) {
            acceptingFrames = false
            cleanupRequested = true
            !inFlight && !writing
        }
        if (shouldDeleteDir) {
            runCatching { dir.deleteRecursively() }
        }
    }

    companion object {
        fun <T> create(
            cacheDir: File,
            sessionId: Long,
            nowMs: Long = System.currentTimeMillis(),
            maxFrames: Int = 20
        ): BurstSession<T> {
            val dir = File(cacheDir, "burst_${nowMs}_$sessionId").apply { mkdirs() }
            return BurstSession(dir, maxFrames)
        }
    }
}
