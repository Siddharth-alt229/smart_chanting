package com.smartchanting.tab.media.storage

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class HashingService {

    fun computeSha256(file: File): String {
        file.inputStream().use { input ->
            return computeSha256(input)
        }
    }

    fun computeSha256(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var read = inputStream.read(buffer)
        while (read >= 0) {
            if (read > 0) {
                digest.update(buffer, 0, read)
            }
            read = inputStream.read(buffer)
        }
        return digest.digest().joinToString("") { b -> "%02x".format(b) }
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 64 * 1024
    }
}