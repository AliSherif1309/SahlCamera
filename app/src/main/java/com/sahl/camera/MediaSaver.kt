package com.sahl.camera

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.location.Location
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.camera.core.ImageCapture
import androidx.camera.video.MediaStoreOutputOptions
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

object MediaSaver {
    const val ACTION_MEDIA_SAVED = "com.sahl.action.MEDIA_SAVED"

    private val fileDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)
        .withZone(ZoneId.systemDefault())

    fun notifyGallery(context: Context, uri: Uri, isVideo: Boolean) {
        try {
            context.contentResolver.notifyChange(uri, null)
        } catch (_: Exception) { }
        try {
            val intent = android.content.Intent(ACTION_MEDIA_SAVED).apply {
                setPackage("com.sahl.gallery")
                putExtra("uri", uri.toString())
                putExtra("is_video", isVideo)
            }
            context.sendBroadcast(intent, "com.sahl.permission.UNION")
        } catch (_: Exception) { }
    }

    fun buildPhotoFilename(now: Date = Date()): String = "IMG_${fileDateFormatter.format(now.toInstant())}"
    fun buildVideoFilename(now: Date = Date()): String = "VID_${fileDateFormatter.format(now.toInstant())}"

    fun createImageOutputOptions(
        context: Context,
        folder: SaveFolder,
        metadata: ImageCapture.Metadata,
        captureTimeMs: Long = System.currentTimeMillis()
    ): ImageCapture.OutputFileOptions {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, buildPhotoFilename(Date(captureTimeMs)))
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, captureTimeMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, folder.relativePath)
            }
        }
        return ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).setMetadata(metadata).build()
    }

    fun createVideoOutputOptions(context: Context, folder: SaveFolder): MediaStoreOutputOptions {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, buildVideoFilename())
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, folder.relativePath)
            }
        }
        return MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()
    }

    data class LatestMedia(val uri: Uri, val isVideo: Boolean, val thumbnail: Bitmap?)

    fun loadThumbnailForUri(
        context: Context,
        uri: Uri,
        cancellationSignal: android.os.CancellationSignal? = null
    ): Bitmap? = try {
        context.contentResolver.loadThumbnail(uri, Size(160, 160), cancellationSignal)
    } catch (_: Exception) {
        null
    }

    fun loadLatestMedia(context: Context, folder: SaveFolder): LatestMedia? {
        return try {
            val cr = context.contentResolver
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.DATE_ADDED
            )
            val selection =
                "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            val args = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
                "${folder.relativePath}%"
            )
            cr.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                "${MediaStore.Files.FileColumns.DATE_ADDED} DESC LIMIT 1"
            )?.use { c ->
                if (!c.moveToFirst()) return null
                val id = c.getLong(0)
                val type = c.getInt(1)
                val isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val uri = ContentUris.withAppendedId(baseUri, id)
                val thumb = try {
                    cr.loadThumbnail(uri, Size(160, 160), null)
                } catch (_: Exception) {
                    null
                }
                LatestMedia(uri, isVideo, thumb)
            }
        } catch (_: Exception) {
            null
        }
    }

    class ShutterAudio {
        private var sound: MediaActionSound? = null

        fun preload() {
            try {
                sound = MediaActionSound().apply {
                    load(MediaActionSound.SHUTTER_CLICK)
                    load(MediaActionSound.START_VIDEO_RECORDING)
                    load(MediaActionSound.STOP_VIDEO_RECORDING)
                }
            } catch (_: Exception) { }
        }

        fun playShutter(enabled: Boolean) {
            if (!enabled) return
            try { sound?.play(MediaActionSound.SHUTTER_CLICK) } catch (_: Exception) { }
        }

        fun playVideoStart(enabled: Boolean) {
            if (!enabled) return
            try { sound?.play(MediaActionSound.START_VIDEO_RECORDING) } catch (_: Exception) { }
        }

        fun playVideoStop(enabled: Boolean) {
            if (!enabled) return
            try { sound?.play(MediaActionSound.STOP_VIDEO_RECORDING) } catch (_: Exception) { }
        }

        fun release() {
            try { sound?.release() } catch (_: Exception) { }
            sound = null
        }
    }
}

object ExifHelper {
    private val exifDateFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val exifOffsetFormatter = DateTimeFormatter.ofPattern("xxx", Locale.US)

    private val PRESERVED_TAGS = arrayOf(
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_PROGRAM
    )

    private val STRIP_TAGS = PRESERVED_TAGS + arrayOf(
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD
    )

    fun formatExifDateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        exifDateFormatter.withZone(zone).format(Instant.ofEpochMilli(epochMs))

    fun formatExifSubSec(epochMs: Long): String =
        String.format(Locale.US, "%03d", Math.floorMod(epochMs, 1000L))

    fun formatExifOffset(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        exifOffsetFormatter.withZone(zone).format(Instant.ofEpochMilli(epochMs))

    fun applyCaptureTime(exif: ExifInterface, captureTimeMs: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val dt = formatExifDateTime(captureTimeMs, zone)
        val sub = formatExifSubSec(captureTimeMs)
        val offset = formatExifOffset(captureTimeMs, zone)
        exif.setAttribute(ExifInterface.TAG_DATETIME, dt)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt)
        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dt)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME, sub)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, sub)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, sub)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
    }

    fun copyExifToUri(
        context: Context,
        sourceJpegBytes: ByteArray,
        destUri: Uri,
        location: Location?,
        stripMetadata: Boolean,
        captureTimeMs: Long = System.currentTimeMillis()
    ) {
        if (stripMetadata) return
        try {
            val src = ExifInterface(ByteArrayInputStream(sourceJpegBytes))
            context.contentResolver.openFileDescriptor(destUri, "rw")?.use { pfd ->
                val dst = ExifInterface(pfd.fileDescriptor)
                for (tag in PRESERVED_TAGS) {
                    val v = src.getAttribute(tag)
                    if (v != null) dst.setAttribute(tag, v)
                }
                applyCaptureTime(dst, captureTimeMs)
                dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                if (location != null) {
                    dst.setGpsInfo(location)
                }
                dst.saveAttributes()
            }
        } catch (_: Exception) { }
    }

    fun stampCaptureTimeOnUri(context: Context, uri: Uri, captureTimeMs: Long) {
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                applyCaptureTime(exif, captureTimeMs)
                exif.saveAttributes()
            }
        } catch (_: Exception) { }
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DATE_TAKEN, captureTimeMs)
            }
            context.contentResolver.update(uri, values, null, null)
        } catch (_: Exception) { }
    }

    fun stripExifFromUri(context: Context, uri: Uri) {
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                val orientation = exif.getAttribute(ExifInterface.TAG_ORIENTATION)
                for (tag in STRIP_TAGS) {
                    exif.setAttribute(tag, null)
                }
                if (orientation != null) {
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation)
                }
                exif.saveAttributes()
            }
        } catch (_: Exception) { }
    }
}
