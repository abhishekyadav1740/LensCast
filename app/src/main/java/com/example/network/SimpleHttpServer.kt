package com.example.network

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class SimpleHttpServer(
    private val contentResolver: ContentResolver,
    private val getUriForIndex: (Int) -> Uri?,
    private val port: Int = 9000
) {
    private var serverSocket: ServerSocket? = null
    private val isRunning = AtomicBoolean(false)

    suspend fun start() = withContext(Dispatchers.IO) {
        if (!isRunning.compareAndSet(false, true)) return@withContext
        try {
            serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(port))
            }
            Log.d("SimpleHttpServer", "Started on port $port")
            while (isRunning.get()) {
                val socket = serverSocket?.accept() ?: break
                handleClient(socket)
            }
        } catch (e: Throwable) {
            Log.e("SimpleHttpServer", "Error in server: ${e.message}")
        } finally {
            stop()
        }
    }

    private fun handleClient(socket: Socket) {
        Thread {
            try {
                val reader = socket.getInputStream().bufferedReader()
                val line = reader.readLine() ?: return@Thread
                Log.d("SimpleHttpServer", "Request: $line")
                val parts = line.split(" ")
                if (parts.size >= 2 && parts[0] == "GET") {
                    val path = parts[1]
                    if (path.startsWith("/image/")) {
                        val indexStr = path.substringAfter("/image/")
                        val index = indexStr.toIntOrNull()
                        if (index != null) {
                            val uri = getUriForIndex(index)
                            if (uri != null) {
                                serveUri(socket.getOutputStream(), uri)
                                return@Thread
                            }
                        }
                    }
                }
                serve404(socket.getOutputStream())
            } catch (e: Throwable) {
                Log.e("SimpleHttpServer", "Error serving client: ${e.message}")
            } finally {
                try { socket.close() } catch (ignored: Throwable) {}
            }
        }.start()
    }

    private fun serveUri(out: java.io.OutputStream, uri: Uri) {
        var inputStream: java.io.InputStream? = null
        var afd: android.content.res.AssetFileDescriptor? = null
        try {
            afd = try {
                contentResolver.openAssetFileDescriptor(uri, "r")
            } catch (e: Exception) {
                null
            }
            val size = afd?.length ?: -1L
            inputStream = contentResolver.openInputStream(uri)
            if (inputStream == null) {
                serve404(out)
                return
            }
            val mimeType = contentResolver.getType(uri) ?: "image/jpeg"

            val header = if (size >= 0) {
                "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $mimeType\r\n" +
                        "Content-Length: $size\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Connection: close\r\n\r\n"
            } else {
                "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $mimeType\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Connection: close\r\n\r\n"
            }
            out.write(header.toByteArray())

            val buffer = ByteArray(64 * 1024)
            var bytesRead: Int
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                out.write(buffer, 0, bytesRead)
            }
            out.flush()
        } catch (e: Exception) {
            Log.e("SimpleHttpServer", "Error reading Uri: ${e.message}")
            try { serve404(out) } catch (ignored: Exception) {}
        } finally {
            try { inputStream?.close() } catch (ignored: Exception) {}
            try { afd?.close() } catch (ignored: Exception) {}
        }
    }

    private fun serve404(out: OutputStream) {
        val body = "404 Not Found"
        val header = "HTTP/1.1 404 Not Found\r\n" +
                "Content-Type: text/plain\r\n" +
                "Content-Length: ${body.length}\r\n" +
                "Connection: close\r\n\r\n"
        out.write(header.toByteArray())
        out.write(body.toByteArray())
        out.flush()
    }

    fun stop() {
        if (isRunning.compareAndSet(true, false)) {
            val sSocket = serverSocket
            serverSocket = null
            Thread {
                try { sSocket?.close() } catch (ignored: Throwable) {}
            }.start()
            Log.d("SimpleHttpServer", "Stopped server")
        }
    }
}
