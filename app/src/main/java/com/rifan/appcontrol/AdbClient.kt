package com.rifan.appcontrol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

class AdbClient(private val crypto: AdbCrypto) {

    companion object {
        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257
        private const val A_STLS = 0x534c5453

        private const val ADB_VERSION = 0x01000001
        private const val MAX_PAYLOAD = 256 * 1024
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private const val STLS_VERSION = 0x01000000
    }

    private data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray
    )

    private val mutex = Mutex()
    private val localIdCounter = AtomicInteger(1)
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var connectedEndpoint: String = ""
        private set

    suspend fun connect(host: String = "127.0.0.1", port: Int): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            disconnectLocked()
            try {
                val rawSocket = Socket()
                rawSocket.connect(InetSocketAddress(host, port), 5000)
                rawSocket.soTimeout = 15000
                socket = rawSocket
                input = DataInputStream(rawSocket.getInputStream())
                output = rawSocket.getOutputStream()

                sendMessage(A_CNXN, ADB_VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray(Charsets.UTF_8))

                var sentSignature = false
                var sentPubKey = false
                var banner: String? = null

                while (banner == null) {
                    val msg = readMessage()
                    when (msg.command) {
                        A_CNXN -> {
                            banner = String(msg.data, Charsets.UTF_8).trimEnd('\u0000')
                            isConnected = true
                            connectedEndpoint = "$host:$port"
                        }
                        A_STLS -> {
                            sendMessage(A_STLS, STLS_VERSION, 0, ByteArray(0))
                            val sslCtx = crypto.createAdbSslContext()
                            val tlsSocket = sslCtx.socketFactory.createSocket(
                                rawSocket,
                                host,
                                port,
                                true
                            ) as SSLSocket
                            tlsSocket.enabledProtocols = tlsSocket.supportedProtocols.filter {
                                it == "TLSv1.3" || it == "TLSv1.2"
                            }.toTypedArray()
                            tlsSocket.soTimeout = 15000
                            tlsSocket.startHandshake()
                            socket = tlsSocket
                            input = DataInputStream(tlsSocket.getInputStream())
                            output = tlsSocket.getOutputStream()
                        }
                        A_AUTH -> {
                            if (msg.arg0 != AUTH_TOKEN) {
                                throw IllegalStateException("Unexpected AUTH arg0=${msg.arg0}")
                            }
                            if (!sentSignature) {
                                sentSignature = true
                                val sig = crypto.signAdbToken(msg.data)
                                sendMessage(A_AUTH, AUTH_SIGNATURE, 0, sig)
                            } else if (!sentPubKey) {
                                sentPubKey = true
                                socket?.soTimeout = 60000
                                val pubPayload = crypto.getAdbPublicKeyPayload()
                                sendMessage(A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                            } else {
                                throw IllegalStateException("Autentikasi ADB ditolak perangkat.")
                            }
                        }
                        else -> {
                            throw IllegalStateException("Respon ADB tidak dikenali: 0x${msg.command.toString(16)}")
                        }
                    }
                }
                Result.success(banner.orEmpty())
            } catch (e: Exception) {
                disconnectLocked()
                val hint = when {
                    e.message?.contains("ECONNREFUSED", ignoreCase = true) == true ->
                        "Port $port menolak koneksi. Pastikan Wireless Debugging aktif atau jalankan 'adb tcpip 5555'."
                    e.message?.contains("handshake", ignoreCase = true) == true ||
                        e.message?.contains("certificate", ignoreCase = true) == true ||
                        e.message?.contains("EOF", ignoreCase = true) == true ->
                        "TLS ditolak: key aplikasi belum terdaftar. Import adbkey Termux atau hubungkan sekali via port 5555."
                    else -> e.message ?: "Gagal terhubung ke $host:$port"
                }
                Result.failure<String>(RuntimeException(hint, e))
            }
        }
    }

    suspend fun shell(command: String): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isConnected || socket == null || socket?.isClosed == true) {
                Result.failure<String>(IllegalStateException("ADB belum terhubung."))
            } else {
                try {
                    socket?.soTimeout = 20000
                    val localId = localIdCounter.getAndIncrement()
                    val dest = "shell:$command\u0000".toByteArray(Charsets.UTF_8)
                    sendMessage(A_OPEN, localId, 0, dest)

                    val outBuf = ByteArrayOutputStream()
                    var remoteId = 0

                    while (true) {
                        val msg = readMessage()
                        when (msg.command) {
                            A_OKAY -> {
                                if (msg.arg1 == localId) {
                                    remoteId = msg.arg0
                                }
                            }
                            A_WRTE -> {
                                if (msg.arg1 == localId) {
                                    remoteId = msg.arg0
                                    outBuf.write(msg.data)
                                    sendMessage(A_OKAY, localId, remoteId, ByteArray(0))
                                }
                            }
                            A_CLSE -> {
                                if (msg.arg1 == localId) {
                                    sendMessage(A_CLSE, localId, msg.arg0, ByteArray(0))
                                    break
                                }
                            }
                        }
                    }
                    Result.success(String(outBuf.toByteArray(), Charsets.UTF_8).trim())
                } catch (e: Exception) {
                    disconnectLocked()
                    Result.failure<String
cd ~/appcontrol-free
cat << 'EOF' > app/src/main/java/com/rifan/appcontrol/AdbClient.kt
package com.rifan.appcontrol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

class AdbClient(private val crypto: AdbCrypto) {

    companion object {
        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257
        private const val A_STLS = 0x534c5453

        private const val ADB_VERSION = 0x01000001
        private const val MAX_PAYLOAD = 256 * 1024
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private const val STLS_VERSION = 0x01000000
    }

    private data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray
    )

    private val mutex = Mutex()
    private val localIdCounter = AtomicInteger(1)
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var connectedEndpoint: String = ""
        private set

    suspend fun connect(host: String = "127.0.0.1", port: Int): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            disconnectLocked()
            try {
                val rawSocket = Socket()
                rawSocket.connect(InetSocketAddress(host, port), 5000)
                rawSocket.soTimeout = 15000
                socket = rawSocket
                input = DataInputStream(rawSocket.getInputStream())
                output = rawSocket.getOutputStream()

                sendMessage(A_CNXN, ADB_VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray(Charsets.UTF_8))

                var sentSignature = false
                var sentPubKey = false
                var banner: String? = null

                while (banner == null) {
                    val msg = readMessage()
                    when (msg.command) {
                        A_CNXN -> {
                            banner = String(msg.data, Charsets.UTF_8).trimEnd('\u0000')
                            isConnected = true
                            connectedEndpoint = "$host:$port"
                        }
                        A_STLS -> {
                            sendMessage(A_STLS, STLS_VERSION, 0, ByteArray(0))
                            val sslCtx = crypto.createAdbSslContext()
                            val tlsSocket = sslCtx.socketFactory.createSocket(
                                rawSocket,
                                host,
                                port,
                                true
                            ) as SSLSocket
                            tlsSocket.enabledProtocols = tlsSocket.supportedProtocols.filter {
                                it == "TLSv1.3" || it == "TLSv1.2"
                            }.toTypedArray()
                            tlsSocket.soTimeout = 15000
                            tlsSocket.startHandshake()
                            socket = tlsSocket
                            input = DataInputStream(tlsSocket.getInputStream())
                            output = tlsSocket.getOutputStream()
                        }
                        A_AUTH -> {
                            if (msg.arg0 != AUTH_TOKEN) {
                                throw IllegalStateException("Unexpected AUTH arg0=${msg.arg0}")
                            }
                            if (!sentSignature) {
                                sentSignature = true
                                val sig = crypto.signAdbToken(msg.data)
                                sendMessage(A_AUTH, AUTH_SIGNATURE, 0, sig)
                            } else if (!sentPubKey) {
                                sentPubKey = true
                                socket?.soTimeout = 60000
                                val pubPayload = crypto.getAdbPublicKeyPayload()
                                sendMessage(A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                            } else {
                                throw IllegalStateException("Autentikasi ADB ditolak perangkat.")
                            }
                        }
                        else -> {
                            throw IllegalStateException("Respon ADB tidak dikenali: 0x${msg.command.toString(16)}")
                        }
                    }
                }
                Result.success(banner.orEmpty())
            } catch (e: Exception) {
                disconnectLocked()
                val hint = when {
                    e.message?.contains("ECONNREFUSED", ignoreCase = true) == true ->
                        "Port $port menolak koneksi. Pastikan Wireless Debugging aktif atau jalankan 'adb tcpip 5555'."
                    e.message?.contains("handshake", ignoreCase = true) == true ||
                        e.message?.contains("certificate", ignoreCase = true) == true ||
                        e.message?.contains("EOF", ignoreCase = true) == true ->
                        "TLS ditolak: key aplikasi belum terdaftar. Import adbkey Termux atau hubungkan sekali via port 5555."
                    else -> e.message ?: "Gagal terhubung ke $host:$port"
                }
                Result.failure<String>(RuntimeException(hint, e))
            }
        }
    }

    suspend fun shell(command: String): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isConnected || socket == null || socket?.isClosed == true) {
                Result.failure<String>(IllegalStateException("ADB belum terhubung."))
            } else {
                try {
                    socket?.soTimeout = 20000
                    val localId = localIdCounter.getAndIncrement()
                    val dest = "shell:$command\u0000".toByteArray(Charsets.UTF_8)
                    sendMessage(A_OPEN, localId, 0, dest)

                    val outBuf = ByteArrayOutputStream()
                    var remoteId = 0

                    while (true) {
                        val msg = readMessage()
                        when (msg.command) {
                            A_OKAY -> {
                                if (msg.arg1 == localId) {
                                    remoteId = msg.arg0
                                }
                            }
                            A_WRTE -> {
                                if (msg.arg1 == localId) {
                                    remoteId = msg.arg0
                                    outBuf.write(msg.data)
                                    sendMessage(A_OKAY, localId, remoteId, ByteArray(0))
                                }
                            }
                            A_CLSE -> {
                                if (msg.arg1 == localId) {
                                    sendMessage(A_CLSE, localId, msg.arg0, ByteArray(0))
                                    break
                                }
                            }
                        }
                    }
                    Result.success(String(outBuf.toByteArray(), Charsets.UTF_8).trim())
                } catch (e: Exception) {
                    disconnectLocked()
                    Result.failure<String>(RuntimeException("Koneksi ADB terputus: ${e.message}", e))
                }
            }
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            disconnectLocked()
        }
    }

    private fun disconnectLocked() {
        isConnected = false
        connectedEndpoint = ""
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        input = null
        output = null
    }

    private fun sendMessage(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        var checksum = 0
        for (b in data) {
            checksum += (b.toInt() and 0xFF)
        }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(data.size)
            .putInt(checksum)
            .putInt(command xor -1)
            .array()

        val out = output ?: throw IllegalStateException("Output stream null")
        out.write(header)
        if (data.isNotEmpty()) {
            out.write(data)
        }
        out.flush()
    }

    private fun readMessage(): AdbMessage {
        val inp = input ?: throw IllegalStateException("Input stream null")
        val header = ByteArray(24)
        inp.readFully(header)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buf.int
        val arg0 = buf.int
        val arg1 = buf.int
        val dataLen = buf.int
        buf.int
        buf.int

        val data = if (dataLen > 0) {
            ByteArray(dataLen).also { inp.readFully(it) }
        } else {
            ByteArray(0)
        }
        return AdbMessage(command, arg0, arg1, data)
    }
}
