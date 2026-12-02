package com.mobiledivecontrol.ui.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.heifwriter.HeifWriter
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** Encode the processed still, preserving its crop and EXIF orientation, before publishing it. */
internal object PhotoFileEncoder {
    fun publish(context: Context, source: File, format: String, baseName: String, relativePath: String): Uri {
        require(format == "PNG" || format == "HEIF")
        val png = format == "PNG"
        val resolver = context.contentResolver
        var pending: Uri? = null
        var pngBitmap: Bitmap? = null
        var heifBitmap: CompletableFuture<Bitmap>? = null
        try {
            val size = if (png) {
                val bitmap = decodeSoftware(source)
                pngBitmap = bitmap
                Size(bitmap.width, bitmap.height)
            } else {
                // The header arrives before the full-resolution decode. Start the codec on this
                // capture's serial worker while the JPEG decoder finishes on a CPU worker.
                val header = CompletableFuture<Size>()
                heifBitmap = CompletableFuture.supplyAsync({
                    try {
                        decodeSoftware(source) { header.complete(it) }
                    } catch (error: Throwable) {
                        header.completeExceptionally(error)
                        throw error
                    }
                }, Dispatchers.Default.asExecutor())
                header.join()
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, if (png) "$baseName.png" else "$baseName.heic")
                put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/heic")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.WIDTH, size.width)
                put(MediaStore.Images.Media.HEIGHT, size.height)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            pending = uri
            values.clear()
            if (png) {
                checkNotNull(resolver.openOutputStream(uri)).buffered(64 * 1024).use {
                    check(checkNotNull(pngBitmap).compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } else {
                val pixels = checkNotNull(heifBitmap)
                fun encode(dimensions: Size, mode: String): Boolean {
                    checkNotNull(resolver.openFileDescriptor(uri, mode)).use { fd ->
                        HeifWriter.Builder(fd.fileDescriptor, dimensions.width, dimensions.height, HeifWriter.INPUT_MODE_BITMAP)
                            .setQuality(95).setMaxImages(1).build().use { writer ->
                                writer.start()
                                val bitmap = pixels.join()
                                if (bitmap.width != dimensions.width || bitmap.height != dimensions.height) return false
                                writer.addBitmap(bitmap)
                                writer.stop(30_000)
                            }
                    }
                    return true
                }
                if (!encode(size, "rw")) {
                    // A decoder that reports encoded rather than oriented bounds must still
                    // publish the complete image at the decoded size.
                    val bitmap = pixels.join()
                    check(encode(Size(bitmap.width, bitmap.height), "rwt"))
                    values.put(MediaStore.Images.Media.WIDTH, bitmap.width)
                    values.put(MediaStore.Images.Media.HEIGHT, bitmap.height)
                }
            }
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            return uri
        } catch (error: Throwable) {
            pending?.let { resolver.delete(it, null, null) }
            throw error
        } finally {
            pngBitmap?.recycle()
            heifBitmap?.handle { bitmap, _ -> bitmap?.recycle() }?.join()
            source.delete()
        }
    }

    private fun decodeSoftware(source: File, onSize: ((Size) -> Unit)? = null): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            onSize?.invoke(info.size)
        }
}
