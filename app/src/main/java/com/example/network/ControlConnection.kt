package com.example.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket

class ControlServer(
    private val port: Int = 8888,
    private val onCommandReceived: (command: String, argument: String) -> Unit,
    private val onConnectionChanged: (connected: Boolean, clientIp: String?) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var isRunning = false

    suspend fun start() = withContext(Dispatchers.IO) {
        if (isRunning) return@withContext
        isRunning = true
        try {
            serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(port))
            }
            Log.d("ControlServer", "ControlServer listening on port $port")
            while (isRunning) {
                val socket = serverSocket?.accept() ?: break
                handleClient(socket)
            }
        } catch (e: Throwable) {
            Log.e("ControlServer", "Error in socket accept: ${e.message}")
        } finally {
            stop()
        }
    }

    private fun handleClient(socket: Socket) {
        clientSocket?.close() // Limit connection to one sender client for seamless UX
        clientSocket = socket
        val clientIp = socket.inetAddress?.hostAddress ?: "Unknown"
        onConnectionChanged(true, clientIp)

        Thread {
            try {
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                while (isRunning && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    Log.d("ControlServer", "Received line: $line")
                    
                    // Split into command and argument
                    val idx = line.indexOf(':')
                    val cmd: String
                    val arg: String
                    if (idx != -1) {
                        cmd = line.substring(0, idx)
                        arg = line.substring(idx + 1)
                    } else {
                        cmd = line
                        arg = ""
                    }
                    onCommandReceived(cmd, arg)
                }
            } catch (e: Throwable) {
                Log.e("ControlServer", "Client socket handler error: ${e.message}")
            } finally {
                onConnectionChanged(false, null)
                try { socket.close() } catch (ignored: Throwable) {}
                if (clientSocket == socket) {
                    clientSocket = null
                }
            }
        }.start()
    }

    fun stop() {
        isRunning = false
        val sSocket = serverSocket
        val cSocket = clientSocket
        serverSocket = null
        clientSocket = null
        Thread {
            try { sSocket?.close() } catch (ignored: Throwable) {}
            try { cSocket?.close() } catch (ignored: Throwable) {}
        }.start()
    }
}

class ControlClient {
    private var socket: Socket? = null
    private var writer: PrintWriter? = null

    suspend fun connect(ip: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        disconnect()
        try {
            val sock = Socket(ip, port)
            socket = sock
            writer = PrintWriter(sock.getOutputStream(), true)
            Log.d("ControlClient", "Connected to TV at $ip:$port")
            true
        } catch (e: Exception) {
            Log.e("ControlClient", "Failed to connect to TV: ${e.message}")
            false
        }
    }

    suspend fun sendCommand(command: String, argument: String = "") = withContext(Dispatchers.IO) {
        try {
            val wr = writer
            if (wr != null && socket?.isConnected == true && socket?.isClosed == false) {
                val packet = if (argument.isNotEmpty()) "$command:$argument" else command
                wr.println(packet)
                Log.d("ControlClient", "Sent: $packet")
                true
            } else {
                Log.w("ControlClient", "Cannot send, not connected")
                false
            }
        } catch (e: Throwable) {
            Log.e("ControlClient", "Error sending command: ${e.message}")
            false
        }
    }

    fun isConnected(): Boolean {
        return socket?.isConnected == true && socket?.isClosed == false
    }

    fun disconnect() {
        val currWriter = writer
        val currSocket = socket
        writer = null
        socket = null
        Thread {
            try { currWriter?.close() } catch (ignored: Throwable) {}
            try { currSocket?.close() } catch (ignored: Throwable) {}
        }.start()
    }
}
