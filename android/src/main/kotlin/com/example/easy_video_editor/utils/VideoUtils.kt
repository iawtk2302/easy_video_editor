package com.example.easy_video_editor.utils

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Presentation
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import androidx.core.graphics.scale
import com.otaliastudios.transcoder.Transcoder
import com.otaliastudios.transcoder.TranscoderListener
import com.otaliastudios.transcoder.common.ExactSize
import com.otaliastudios.transcoder.resize.AtMostResizer
import com.otaliastudios.transcoder.resize.Resizer
import com.otaliastudios.transcoder.source.UriDataSource
import com.otaliastudios.transcoder.strategy.DefaultAudioStrategy
import com.otaliastudios.transcoder.strategy.DefaultVideoStrategy
import java.text.SimpleDateFormat
import java.util.*
import androidx.core.net.toUri
import android.os.Build
import android.util.Size
import android.media.ThumbnailUtils
import androidx.media3.effect.Crop
import kotlin.math.roundToInt

@UnstableApi
class VideoUtils {
    companion object {
        /**
         * Gets metadata information about a video file
         * 
         * @param context Android context
         * @param videoPath Path to the video file
         * @return VideoMetadata object containing video information
         */
        suspend fun getVideoMetadata(context: Context, videoPath: String): VideoMetadata {
            return withContext(Dispatchers.IO) {
                val videoFile = File(videoPath)
                require(videoFile.exists()) { "Video file does not exist" }
                
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(videoPath)
                    
                    // Get basic metadata
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
                    
                    // Get title and author (may be null)
                    val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    val author = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) 
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                    
                    // Get rotation
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0

                    // Get date
                    val date = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)

                    // Get file size
                    val fileSize = videoFile.length()
                    
                    VideoMetadata(
                        duration = duration,
                        width = width,
                        height = height,
                        title = title,
                        author = author,
                        rotation = rotation,
                        fileSize = fileSize,
                        date = date
                    )
                } finally {
                    retriever.release()
                }
            }
        }
        /**
         * Compress a video while maintaining aspect ratio
         * @param context Android context
         * @param videoPath Path to the input video file
         * @param targetHeight Target height for the compressed video (default: 720p)
         * @return Path to the compressed video file
         */
        suspend fun compressVideo(
            context: Context,
            videoPath: String,
            targetHeight: Int = 720, // Default to 720p
        ): String {
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
                require(targetHeight > 0) { "Target height must be positive" }
            }
            
            // Create temp directory if it doesn't exist
            val tempDir: String = context.getExternalFilesDir("easy_video_editor")!!.absolutePath
            val outputFileName = "VID_${SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).format(Date())}_${videoPath.hashCode()}.mp4"
            val outputPath = "$tempDir${File.separator}$outputFileName"
            val outputFile = File(outputPath)
            if (outputFile.exists()) outputFile.delete()
            
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    // Define video compression strategy based on targetHeight
                    // atMost(targetHeight), raised to a size the device's encoder takes.
                    val videoTrackStrategy = DefaultVideoStrategy.Builder(
                        EncodableSizeResizer(AtMostResizer(targetHeight), defaultAvcEncoderCaps())
                    ).build()
                    
                    // Configure audio strategy - always include audio for the simple version
                    val audioTrackStrategy = DefaultAudioStrategy.builder()
                        .channels(DefaultAudioStrategy.CHANNELS_AS_INPUT)
                        .sampleRate(DefaultAudioStrategy.SAMPLE_RATE_AS_INPUT)
                        .build()
                    
                    // Create data source (no trimming in the simple version)
                    val dataSource = UriDataSource(context, videoPath.toUri())
                    
                    // Create a variable to store the transcode future for cancellation
                    val transcodeFuture = Transcoder.into(outputPath)
                        .addDataSource(dataSource)
                        .setVideoTrackStrategy(videoTrackStrategy)
                        .setAudioTrackStrategy(audioTrackStrategy)
                        .setListener(object : TranscoderListener {
                            override fun onTranscodeProgress(progress: Double) {
                                // Report progress to ProgressManager (0.0 to 1.0)
                                ProgressManager.getInstance().reportProgress(progress)
                            }
                            
                            override fun onTranscodeCompleted(successCode: Int) {
                                if (continuation.isActive) {
                                    // Mark progress as 100% complete
                                    ProgressManager.getInstance().reportProgress(1.0)
                                    
                                    // Return the output path to the caller
                                    continuation.resume(outputPath)
                                }
                            }
                            
                            override fun onTranscodeCanceled() {
                                if (continuation.isActive) {
                                    continuation.resumeWithException(
                                        VideoException("Video compression was canceled")
                                    )
                                }
                                // Clean up output file if canceled
                                outputFile.delete()
                            }
                            
                            override fun onTranscodeFailed(exception: Throwable) {
                                if (continuation.isActive) {
                                    continuation.resumeWithException(
                                        VideoException(
                                            "Failed to compress video: ${exception.message}",
                                            exception
                                        )
                                    )
                                }
                                // Clean up output file if failed
                                outputFile.delete()
                            }
                        }).transcode()
                    
                    // Set up cancellation handling
                    continuation.invokeOnCancellation {
                        transcodeFuture.cancel(true)
                        outputFile.delete()
                    }
                }
            }
        }
        suspend fun trimVideo(
                context: Context,
                videoPath: String,
                startTimeMs: Long,
                endTimeMs: Long
        ): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(startTimeMs >= 0) { "Start time must be non-negative" }
                require(endTimeMs > startTimeMs) { "End time must be greater than start time" }
                require(File(videoPath).exists()) { "Input video file does not exist" }
            }

            val outputFile =
                    withContext(Dispatchers.IO) {
                        File(context.cacheDir, "trimmed_video_${System.currentTimeMillis()}.mp4")
                                .apply { if (exists()) delete() }
                    }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                            MediaItem.Builder()
                                    .setUri(Uri.fromFile(File(videoPath)))
                                    .setClippingConfiguration(
                                            MediaItem.ClippingConfiguration.Builder()
                                                    .setStartPositionMs(startTimeMs)
                                                    .setEndPositionMs(endTimeMs)
                                                    .build()
                                    )
                                    .build()

                    val transformer =
                            Transformer.Builder(context)
                                    .addListener(
                                            object : Transformer.Listener {
                                                override fun onCompleted(
                                                        composition: Composition,
                                                        exportResult: ExportResult
                                                ) {
                                                    if (continuation.isActive) {
                                                        continuation.resume(outputFile.absolutePath)
                                                    }
                                                }

                                                override fun onError(
                                                        composition: Composition,
                                                        exportResult: ExportResult,
                                                        exportException: ExportException
                                                ) {
                                                    if (continuation.isActive) {
                                                        continuation.resumeWithException(
                                                                VideoException(
                                                                        "Failed to trim video: ${exportException.message}",
                                                                        exportException
                                                                )
                                                        )
                                                    }
                                                    outputFile.delete()
                                                }
                                            }
                                    )
                                    .build()

                    transformer.start(mediaItem, outputFile.absolutePath)
                    
                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        suspend fun mergeVideos(context: Context, videoPaths: List<String>): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(videoPaths.isNotEmpty()) { "Video paths list cannot be empty" }
                videoPaths.forEachIndexed { index, path ->
                    require(File(path).exists()) {
                        "Video file at index $index does not exist: $path"
                    }
                }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "merged_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }
            val mergeLayout = withContext(Dispatchers.IO) {
                MergeLayout.from(
                    videoPaths.map { path -> getVideoDisplayDimensions(path) }
                )
            }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val presentation = Presentation.createForWidthAndHeight(
                        mergeLayout.canvas.width,
                        mergeLayout.canvas.height,
                        Presentation.LAYOUT_SCALE_TO_FIT
                    )
                    val editedMediaItems =
                        videoPaths.map { path ->
                            EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(File(path)))
                            )
                            .setEffects(Effects(emptyList(), listOf(presentation)))
                            .build()
                        }

                    val sequence = EditedMediaItemSequence(editedMediaItems)

                    val composition = Composition.Builder(listOf(sequence)).build()

                    val transformer =
                        Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(
                                                outputFile.absolutePath
                                            )
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to merge videos: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()

                    transformer.start(composition, outputFile.absolutePath)
                    
                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                    }
                }
            }

        suspend fun extractAudio(context: Context, videoPath: String): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
            }

            val outputFile =
                    withContext(Dispatchers.IO) {
                        File(context.cacheDir, "extracted_audio_${System.currentTimeMillis()}.aac")
                                .apply { if (exists()) delete() }
                    }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                            MediaItem.Builder().setUri(Uri.fromFile(File(videoPath))).build()

                    val editedMediaItem =
                            EditedMediaItem.Builder(mediaItem).setRemoveVideo(true).build()

                    val transformer =
                            Transformer.Builder(context)
                                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                                    .addListener(
                                            object : Transformer.Listener {
                                                override fun onCompleted(
                                                        composition: Composition,
                                                        exportResult: ExportResult
                                                ) {
                                                    if (continuation.isActive) {
                                                        continuation.resume(outputFile.absolutePath)
                                                    }
                                                }

                                                override fun onError(
                                                        composition: Composition,
                                                        exportResult: ExportResult,
                                                        exportException: ExportException
                                                ) {
                                                    if (continuation.isActive) {
                                                        continuation.resumeWithException(
                                                                VideoException(
                                                                        "Failed to extract audio: ${exportException.message}",
                                                                        exportException
                                                                )
                                                        )
                                                    }
                                                    outputFile.delete()
                                                }
                                            }
                                    )
                                    .build()

                    transformer.start(editedMediaItem, outputFile.absolutePath)

                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        private fun getVideoDisplayDimensions(videoPath: String): VideoDimensions {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoPath)
                val width = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                val height = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                val rotation = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0

                require(width > 0 && height > 0) {
                    "Could not read video dimensions: $videoPath"
                }

                return if (rotation == 90 || rotation == 270) {
                    VideoDimensions(width = height, height = width)
                } else {
                    VideoDimensions(width = width, height = height)
                }
            } finally {
                retriever.release()
            }
        }
        suspend fun adjustVideoSpeed(
            context: Context,
            videoPath: String,
            speedMultiplier: Float
        ): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
                require(speedMultiplier > 0) { "Speed multiplier must be positive" }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "speed_adjusted_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                        MediaItem.Builder().setUri(Uri.fromFile(File(videoPath))).build()

                    val videoEffect = SpeedChangeEffect(speedMultiplier)
                    val audio = SonicAudioProcessor()
                    
                    audio.setSpeed(speedMultiplier)

                    val effects = Effects(listOf(audio), listOf(videoEffect))
                    
                    val editedMediaItem = EditedMediaItem.Builder(mediaItem).setEffects(effects).build()
                    
                    val transformer = Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(outputFile.absolutePath)
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to adjust video speed: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()
                    
                    transformer.start(editedMediaItem, outputFile.absolutePath)
                    
                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )
                    
                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        suspend fun removeAudioFromVideo(context: Context, videoPath: String): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "muted_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                        MediaItem.Builder().setUri(Uri.fromFile(File(videoPath))).build()

                    val editedMediaItem =
                        EditedMediaItem.Builder(mediaItem)
                            .setRemoveAudio(true) // Remove audio
                            .build()

                    val transformer =
                        Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(outputFile.absolutePath)
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to remove audio: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()

                    transformer.start(editedMediaItem, outputFile.absolutePath)

                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        suspend fun cropVideo(
            context: Context,
            videoPath: String,
            aspectRatio: String
        ): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
                require(aspectRatio.matches(Regex("\\d+:\\d+"))) { "Aspect ratio must be in format 'width:height' (e.g., '16:9')" }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "cropped_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }

            // Get video dimensions
            val retriever = MediaMetadataRetriever()
            val (videoWidth, videoHeight) = withContext(Dispatchers.IO) {
                try {
                    retriever.setDataSource(videoPath)
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloat() ?: 0f
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloat() ?: 0f
                    width to height
                } finally {
                    retriever.release()
                }
            }

            if (videoWidth <= 0f || videoHeight <= 0f) {
                throw IllegalArgumentException("Could not read video dimensions")
            }

            // Calculate crop dimensions based on aspect ratio
            val (targetWidth, targetHeight) = aspectRatio.split(":").map { it.toFloat() }
            val targetAspectRatio = targetWidth / targetHeight
            val videoAspectRatio = videoWidth / videoHeight

            // Calculate cropping area (pixels)
            val cropWidthPx: Float
            val cropHeightPx: Float
            if (videoAspectRatio >= targetAspectRatio) {
                //Video wider than target ->Maintain height, cut left and right
                cropHeightPx = videoHeight
                cropWidthPx = videoHeight * targetAspectRatio
            } else {
                //Video higher than target ->Maintain width, cut up and down
                cropWidthPx = videoWidth
                cropHeightPx = videoWidth / targetAspectRatio
            }

            val widthFrac = cropWidthPx / videoWidth
            val heightFrac = cropHeightPx / videoHeight
            val leftNdc = -widthFrac
            val rightNdc = widthFrac
            val bottomNdc = -heightFrac
            val topNdc = heightFrac

            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem = MediaItem.Builder()
                        .setUri(Uri.fromFile(File(videoPath)))
                        .build()

                    val scaleEffect = ScaleAndRotateTransformation.Builder()
                        .setScale(1f, 1f)
                        .setRotationDegrees(0f)
                        .build()

                    val cropEffect = Crop(leftNdc, rightNdc, bottomNdc, topNdc)

                    val editedMediaItem = EditedMediaItem.Builder(mediaItem)
                        .setEffects(
                            Effects(
                                emptyList(),
                                listOf(
                                    scaleEffect,
                                    cropEffect
                                )
                            )
                        )
                        .build()

                    val transformer =
                        Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(outputFile.absolutePath)
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to crop video: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()

                    transformer.start(editedMediaItem, outputFile.absolutePath)

                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        suspend fun rotateVideo(context: Context, videoPath: String, rotationDegrees: Float): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
                require(rotationDegrees % 90 == 0f) { "Rotation must be a multiple of 90 degrees" }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "rotated_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                        MediaItem.Builder().setUri(Uri.fromFile(File(videoPath))).build()

                    val effects =
                        Effects(
                            emptyList(),
                            listOf(
                                ScaleAndRotateTransformation.Builder()
                                    .setRotationDegrees(rotationDegrees)
                                    .build()
                            )
                        )

                    val editedMediaItem =
                        EditedMediaItem.Builder(mediaItem).setEffects(effects).build()

                    val transformer =
                        Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(outputFile.absolutePath)
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to rotate video: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()

                    transformer.start(editedMediaItem, outputFile.absolutePath)

                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }
                                
                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        transformer.cancel()
                        outputFile.delete()
                    }
                }
            }
        }

        suspend fun generateThumbnail(
            context: Context,
            videoPath: String,
            positionMs: Long,            
            width: Int? = null,
            height: Int? = null,
            exactFrame: Boolean = false,
            quality: Int = 80
        ): String = withContext(Dispatchers.IO) {
            require(File(videoPath).exists()) { "Video file does not exist" }
            require(positionMs >= 0) { "Position must be non-negative" }
            require(quality in 0..100) { "Quality must be between 0 and 100" }
            width?.let { require(it > 0) { "Width must be positive" } }
            height?.let { require(it > 0) { "Height must be positive" } }

            val retriever = MediaMetadataRetriever().apply { setDataSource(videoPath) }
            return@withContext try {
                val option = if (exactFrame)
                    MediaMetadataRetriever.OPTION_CLOSEST
                else
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC                
                // ── choose best method to obtain (possibly pre-scaled) Bitmap ─────────
                val bitmap: Bitmap = when {
                    // API 27+  and  at least ONE dimension ⇒ let retriever scale for us
                    Build.VERSION.SDK_INT >= 27 && (width != null || height != null) -> {
                        val primary = width ?: height!!
                        val secondary = Int.MAX_VALUE          // so only 'primary' is respected
                        retriever.getScaledFrameAtTime(
                            positionMs * 1000,
                            option,
                            primary, secondary
                        ) ?: throw VideoException("Failed to generate thumbnail")
                    }

                    // ── every other case (stretch OR old API) → full frame
                    else -> {
                        retriever.getFrameAtTime(
                            positionMs * 1000,
                            option
                        ) ?: throw VideoException("Failed to generate thumbnail")
                    }
                }

                // ── post-process if we still need to scale / stretch ──────────────────
                val finalBitmap: Bitmap = when {
                    // Both given → always stretch / fit EXACTLY WxH
                    width != null && height != null ->
                        Bitmap.createScaledBitmap(bitmap, width, height, /*filter*/ false)

                    // Only width → compute height to keep aspect (when platform didn’t already do it)
                    width != null && (Build.VERSION.SDK_INT < 27 || height == null) -> {
                        val newH = (bitmap.height * width / bitmap.width.toFloat()).roundToInt()
                        Bitmap.createScaledBitmap(bitmap, width, newH, false)
                    }

                    // Only height → compute width to keep aspect
                    height != null && (Build.VERSION.SDK_INT < 27 || width == null) -> {
                        val newW = (bitmap.width * height / bitmap.height.toFloat()).roundToInt()
                        Bitmap.createScaledBitmap(bitmap, newW, height, false)
                    }

                    else -> bitmap   // no resize needed
                }

                val outputFile = File(context.cacheDir, "thumbnail_${UUID.randomUUID()}.jpg").apply {
                    if (exists()) delete()
                }

                FileOutputStream(outputFile).use { out ->
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                }

                if (finalBitmap != bitmap) finalBitmap.recycle()
                if (bitmap != finalBitmap) bitmap.recycle()

                outputFile.absolutePath
            } catch (e: OutOfMemoryError) {
                throw VideoException("Out of memory while generating thumbnail", e)
            } catch (e: Exception) {
                throw VideoException("Error generating thumbnail: ${e.message}", e)
            } finally {
                retriever.release()
            }
        }

        suspend fun getFrame(
            videoPath: String,
            positionMs: Long,
            width: Int? = null,
            height: Int? = null,
            exactFrame: Boolean = false
        ): Map<String, Any> = withContext(Dispatchers.IO) {
            require(File(videoPath).exists()) { "Video file does not exist" }
            require(positionMs >= 0) { "Position must be non-negative" }
            width?.let { require(it > 0) { "Width must be positive" } }
            height?.let { require(it > 0) { "Height must be positive" } }

            val retriever = MediaMetadataRetriever().apply { setDataSource(videoPath) }
            return@withContext try {
                val option = if (exactFrame)
                    MediaMetadataRetriever.OPTION_CLOSEST
                else
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC

                val bitmap: Bitmap = when {
                    Build.VERSION.SDK_INT >= 27 && (width != null || height != null) -> {
                        val primary = width ?: height!!
                        val secondary = Int.MAX_VALUE
                        retriever.getScaledFrameAtTime(
                            positionMs * 1000,
                            option,
                            primary,
                            secondary
                        ) ?: throw VideoException("Failed to extract frame")
                    }

                    else -> {
                        retriever.getFrameAtTime(
                            positionMs * 1000,
                            option
                        ) ?: throw VideoException("Failed to extract frame")
                    }
                }

                val finalBitmap: Bitmap = when {
                    width != null && height != null ->
                        Bitmap.createScaledBitmap(bitmap, width, height, false)

                    width != null && (Build.VERSION.SDK_INT < 27 || height == null) -> {
                        val newH = (bitmap.height * width / bitmap.width.toFloat()).roundToInt()
                        Bitmap.createScaledBitmap(bitmap, width, newH, false)
                    }

                    height != null && (Build.VERSION.SDK_INT < 27 || width == null) -> {
                        val newW = (bitmap.width * height / bitmap.height.toFloat()).roundToInt()
                        Bitmap.createScaledBitmap(bitmap, newW, height, false)
                    }

                    else -> bitmap
                }

                val pixels = IntArray(finalBitmap.width * finalBitmap.height)
                finalBitmap.getPixels(
                    pixels,
                    0,
                    finalBitmap.width,
                    0,
                    0,
                    finalBitmap.width,
                    finalBitmap.height
                )

                val bytes = ByteArray(pixels.size * 4)
                pixels.forEachIndexed { index, pixel ->
                    val offset = index * 4
                    bytes[offset] = ((pixel shr 16) and 0xff).toByte()
                    bytes[offset + 1] = ((pixel shr 8) and 0xff).toByte()
                    bytes[offset + 2] = (pixel and 0xff).toByte()
                    bytes[offset + 3] = ((pixel ushr 24) and 0xff).toByte()
                }

                val frame = mapOf(
                    "bytes" to bytes,
                    "width" to finalBitmap.width,
                    "height" to finalBitmap.height,
                    "positionMs" to positionMs
                )

                if (finalBitmap != bitmap) finalBitmap.recycle()
                if (bitmap != finalBitmap) bitmap.recycle()

                frame
            } catch (e: OutOfMemoryError) {
                throw VideoException("Out of memory while extracting frame", e)
            } catch (e: Exception) {
                throw VideoException("Error extracting frame: ${e.message}", e)
            } finally {
                retriever.release()
            }
        }


        suspend fun flipVideo(context: Context, videoPath: String, flipDirection: String): String {
            // File operations on IO thread
            withContext(Dispatchers.IO) {
                require(File(videoPath).exists()) { "Input video file does not exist" }
                require(flipDirection.isNotEmpty()) { "Direction must not empty" }
            }

            val outputFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "flip_video_${System.currentTimeMillis()}.mp4")
                    .apply { if (exists()) delete() }
            }

            // Transformer operations on Main thread
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val mediaItem =
                        MediaItem.Builder().setUri(Uri.fromFile(File(videoPath))).build()

                    val flipEffect = when (flipDirection.lowercase()) {
                        "horizontal" -> ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
                        "vertical" -> ScaleAndRotateTransformation.Builder().setScale(1f, -1f).build()
                        else -> ScaleAndRotateTransformation.Builder().setScale(1f, 1f).build()
                    }

                    val effects =
                        Effects(
                            emptyList(),
                            listOf(
                                flipEffect
                            )
                        )

                    val editedMediaItem =
                        EditedMediaItem.Builder(mediaItem).setEffects(effects).build()

                    val transformer =
                        Transformer.Builder(context)
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(
                                        composition: Composition,
                                        exportResult: ExportResult
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resume(outputFile.absolutePath)
                                        }
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (continuation.isActive) {
                                            continuation.resumeWithException(
                                                VideoException(
                                                    "Failed to rotate video: ${exportException.message}",
                                                    exportException
                                                )
                                            )
                                        }
                                        outputFile.delete()
                                    }
                                }
                            )
                            .build()

                    transformer.start(editedMediaItem, outputFile.absolutePath)

                    // Set up progress tracking
                    val progressHolder = androidx.media3.transformer.ProgressHolder()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    mainHandler.post(
                        object : Runnable {
                            override fun run() {
                                val progressState = transformer.getProgress(progressHolder)
                                // Report progress to ProgressManager
                                // Send progress updates more frequently
                                // Always report progress as long as we have a valid progress value
                                if (progressHolder.progress >= 0) {
                                    // Report progress to ProgressManager
                                    ProgressManager.getInstance().reportProgress(progressHolder.progress / 100.0)
                                }

                                // Continue polling if the transformer has started (simplified condition)
                                // The original Media3 example uses this condition, which might be more reliable
                                if (progressState != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                    mainHandler.postDelayed(this, 200) // Update every 200ms - better balance
                                }
                            }
                        }
                    )

                    continuation.invokeOnCancellation {
                        if (transformer.getProgress(progressHolder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                            transformer.cancel()
                            outputFile.delete()
                        }
                    }
                }
            }
        }
    }
}

class VideoException : Exception {
    constructor(message: String) : super(message)
    constructor(message: String, cause: Throwable) : super(message, cause)
}

data class VideoDimensions(val width: Int, val height: Int)

/**
 * [width]x[height] if the encoder takes it ([supported]: its
 * `VideoCapabilities.isSizeSupported`), else the smallest size above it, the
 * same shape, that it does. Each side steps by its alignment. Null when nothing
 * up to [maxScale] times the height fits: the caller keeps the size, and the
 * encoder's own error.
 *
 * A hardware encoder can have a floor: the Galaxy A17's c2.mtk.avc.encoder
 * takes nothing under 160x128, so compressing a 160x120 clip failed to
 * configure the encoder (BAD_VALUE) and `compressVideo` returned no output.
 */
internal fun smallestEncodableSize(
    width: Int,
    height: Int,
    widthAlignment: Int,
    heightAlignment: Int,
    supported: (Int, Int) -> Boolean,
    maxScale: Int = 4
): VideoDimensions? {
    require(width > 0 && height > 0) { "Video dimensions must be positive" }
    if (supported(width, height)) return VideoDimensions(width, height)
    val wStep = widthAlignment.coerceAtLeast(1)
    val hStep = heightAlignment.coerceAtLeast(1)
    fun alignUp(value: Int, step: Int) = (value + step - 1) / step * step
    val aspect = width.toDouble() / height.toDouble()
    var h = alignUp(height, hStep)
    while (h <= height * maxScale) {
        val w = alignUp((h * aspect).roundToInt().coerceAtLeast(width), wStep)
        if (supported(w, h)) return VideoDimensions(w, h)
        h += hStep
    }
    return null
}

/**
 * The H.264 encoder the transcoder gets: it calls
 * `MediaCodec.createEncoderByType`, which takes the first listed (by rank).
 * Null if the list can't be read.
 */
internal fun defaultAvcEncoderCaps(): MediaCodecInfo.VideoCapabilities? = try {
    val mime = MediaFormat.MIMETYPE_VIDEO_AVC
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        ?.getCapabilitiesForType(mime)
        ?.videoCapabilities
} catch (e: Exception) {
    null
}

/**
 * [inner]'s size, raised by [smallestEncodableSize] when [encoder] refuses
 * it. Laid out as `DefaultVideoStrategy` does: an [ExactSize] as is, else the
 * major side along the input's longer one.
 */
internal class EncodableSizeResizer(
    private val inner: Resizer,
    private val encoder: MediaCodecInfo.VideoCapabilities?
) : Resizer {
    override fun getOutputSize(
        inputSize: com.otaliastudios.transcoder.common.Size
    ): com.otaliastudios.transcoder.common.Size {
        val out = inner.getOutputSize(inputSize)
        val caps = encoder ?: return out
        val landscape = inputSize !is ExactSize || inputSize.width >= inputSize.height
        val (width, height) = when {
            out is ExactSize -> out.width to out.height
            landscape -> out.major to out.minor
            else -> out.minor to out.major
        }
        val fit = smallestEncodableSize(
            width,
            height,
            caps.widthAlignment,
            caps.heightAlignment,
            caps::isSizeSupported
        ) ?: return out
        if (fit.width == width && fit.height == height) return out
        return ExactSize(fit.width, fit.height)
    }
}

data class FittedVideoFrame(
    val width: Int,
    val height: Int,
    val offsetX: Int,
    val offsetY: Int
) {
    val aspectRatio: Double = width.toDouble() / height.toDouble()
}

data class MergeLayout(val canvas: VideoDimensions) {
    fun fit(source: VideoDimensions): FittedVideoFrame {
        require(source.width > 0 && source.height > 0) { "Source dimensions must be positive" }

        val scale = minOf(
            canvas.width.toDouble() / source.width.toDouble(),
            canvas.height.toDouble() / source.height.toDouble()
        )
        val fittedWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
        val fittedHeight = (source.height * scale).roundToInt().coerceAtLeast(1)

        return FittedVideoFrame(
            width = fittedWidth,
            height = fittedHeight,
            offsetX = (canvas.width - fittedWidth) / 2,
            offsetY = (canvas.height - fittedHeight) / 2
        )
    }

    companion object {
        fun from(sources: List<VideoDimensions>): MergeLayout {
            require(sources.isNotEmpty()) { "Video dimensions list cannot be empty" }

            val canvasWidth = sources.maxOf { it.width }
            val canvasHeight = sources.maxOf { it.height }

            require(canvasWidth > 0 && canvasHeight > 0) { "Video dimensions must be positive" }

            return MergeLayout(
                canvas = VideoDimensions(
                    width = canvasWidth.roundUpToEven(),
                    height = canvasHeight.roundUpToEven()
                )
            )
        }

        private fun Int.roundUpToEven(): Int = if (this % 2 == 0) this else this + 1
    }
}

/**
 * Data class representing video metadata
 */
data class VideoMetadata(
    val duration: Long, // Duration in milliseconds
    val width: Int,
    val height: Int,
    val title: String?,
    val author: String?,
    val rotation: Int, // 0, 90, 180, or 270 degrees
    val fileSize: Long, // in bytes
    val date: String?
)
