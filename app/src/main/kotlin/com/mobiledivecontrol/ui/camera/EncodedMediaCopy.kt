package com.mobiledivecontrol.ui.camera

import android.os.Build
import android.os.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** Allow Android to copy between file descriptors without staging encoded media on the app heap. */
internal fun File.copyEncodedMediaTo(output: OutputStream, bufferSize: Int = DEFAULT_BUFFER_SIZE): Long =
    inputStream().use { input ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && output is FileOutputStream) {
            FileUtils.copy(input, output)
        } else {
            input.copyTo(output, bufferSize)
        }
    }
