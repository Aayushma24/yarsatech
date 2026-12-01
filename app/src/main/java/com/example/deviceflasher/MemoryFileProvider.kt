package com.example.deviceflasher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.FileOutputStream
import java.io.IOException

class MemoryFileProvider : ContentProvider() {
    companion object {
        @Volatile
        var firmwareBytes: ByteArray? = null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val writeEnd = pipe[1]
        
        // Stream the RAM data to the WebView in a background thread
        Thread {
            try {
                writeEnd.use { parcel ->
                    val output = FileOutputStream(parcel.fileDescriptor)
                    output.use { stream ->
                        firmwareBytes?.let { stream.write(it) }
                    }
                }
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }.start()
        
        return pipe[0] // Return the read end to the WebView
    }

    override fun onCreate(): Boolean = true
    override fun query(uri: Uri, p1: Array<out String>?, p2: String?, p3: Array<out String>?, p4: String?): Cursor? = null
    override fun getType(uri: Uri): String? = "application/octet-stream"
    override fun insert(uri: Uri, p1: ContentValues?): Uri? = null
    override fun delete(uri: Uri, p1: String?, p2: Array<out String>?): Int = 0
    override fun update(uri: Uri, p1: ContentValues?, p2: String?, p3: Array<out String>?): Int = 0
}