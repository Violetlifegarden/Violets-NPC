package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.logging.LogUtils
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList

/** Local text WebSockets, one JSON request per unfragmented frame, no extensions. */
internal class LocalNpcSocket(port: Int) : AutoCloseable {
    private val listener = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", port), 8) }
    private val peers = CopyOnWriteArrayList<Peer>()

    init {
        Thread.ofVirtual().name("glbrender-npc-accept").start {
            try {
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    val peer = Peer(socket)
                    if (peers.size >= 8) {
                        socket.close()
                        continue
                    }
                    peers.add(peer)
                    if (listener.isClosed) peer.close() else Thread.startVirtualThread { peer.read() }
                }
            } catch (e: IOException) {
                if (!listener.isClosed) LogUtils.getLogger().warn("NPC listener stopped", e)
            } finally {
                close()
            }
        }
    }

    /** The server thread retires disconnected peers after releasing their NPCs. */
    fun poll(consume: (Peer) -> Unit) {
        for (peer in peers) {
            val closed = peer.closed
            consume(peer)
            if (closed) peers.remove(peer)
        }
    }

    override fun close() {
        runCatching { listener.close() }
        peers.forEach { it.close() }
    }

    class Peer(private val socket: Socket) : AutoCloseable {
        private data class Frame(val opcode: Int, val payload: ByteArray)
        private val outbound = ArrayBlockingQueue<Frame>(128)
        val requests = ArrayBlockingQueue<JsonObject>(64)
        val closed get() = socket.isClosed
        @Volatile private var writer: Thread? = null

        fun send(message: JsonObject) = offer(Frame(1, message.toString().toByteArray()))

        private fun offer(frame: Frame) {
            if (!closed && !outbound.offer(frame)) close()
        }

        override fun close() {
            runCatching { socket.close() }
            writer?.interrupt()
        }

        fun read() {
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 5000
                val input = DataInputStream(socket.getInputStream().buffered())
                val output = DataOutputStream(socket.getOutputStream().buffered())
                handshake(input, output)
                socket.soTimeout = 0
                writer = Thread.startVirtualThread { write(output) }
                while (!closed) {
                    val first = input.readUnsignedByte()
                    val second = input.readUnsignedByte()
                    require(first and 0xf0 == 0x80 && second and 128 != 0)
                    val opcode = first and 15
                    var size = second and 127
                    require(size != 127 && (opcode == 1 || size <= 125))
                    if (size == 126) size = input.readUnsignedShort().also { require(it in 126..16384) }
                    val mask = ByteArray(4).also(input::readFully)
                    val payload = ByteArray(size).also(input::readFully)
                    for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    when (opcode) {
                        1 -> {
                            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString()
                            val request = try {
                                JsonParser.parseString(text).asJsonObject
                            } catch (_: RuntimeException) {
                                JsonObject() // Return INVALID_REQUEST through normal dispatch.
                            }
                            if (!requests.offer(request)) return
                        }
                        8 -> { offer(Frame(8, payload)); writer?.join(500); return }
                        9 -> offer(Frame(10, payload))
                        10 -> Unit
                        else -> return
                    }
                }
            } catch (_: IOException) {
                // EOF, handshake timeout or a peer leaving mid-frame.
            } catch (_: IllegalArgumentException) {
                // Invalid upgrades and unsupported framing close only this connection.
            } finally {
                close()
            }
        }

        private fun write(out: DataOutputStream) {
            try {
                while (!closed) {
                    val (opcode, bytes) = outbound.take()
                    out.writeByte(128 or opcode)
                    when {
                        bytes.size < 126 -> out.writeByte(bytes.size)
                        bytes.size <= 65535 -> { out.writeByte(126); out.writeShort(bytes.size) }
                        else -> { out.writeByte(127); out.writeLong(bytes.size.toLong()) }
                    }
                    out.write(bytes)
                    out.flush()
                    if (opcode == 8) return
                }
            } catch (_: InterruptedException) {
                // The reader or server closed the connection.
            } catch (_: IOException) {
                // The peer stopped reading.
            } finally {
                close()
            }
        }

        private fun handshake(input: DataInputStream, out: DataOutputStream) {
            val raw = StringBuilder()
            while (!raw.endsWith("\r\n\r\n")) {
                require(raw.length < 8192)
                raw.append(input.readUnsignedByte().toChar())
            }
            val lines = raw.toString().split("\r\n")
            require(lines.first() == "GET / HTTP/1.1")
            val headers = mutableMapOf<String, String>()
            for (line in lines.drop(1).filter { it.isNotEmpty() }) {
                require(':' in line)
                val name = line.substringBefore(':').trim().lowercase()
                require(headers.put(name, line.substringAfter(':').trim()) == null)
            }
            require("origin" !in headers && headers["upgrade"].equals("websocket", true))
            require(headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", true) } == true)
            require(headers["sec-websocket-version"] == "13")
            val key = requireNotNull(headers["sec-websocket-key"])
            require(Base64.getDecoder().decode(key).size == 16)
            val challenge = (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()
            val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(challenge))
            out.writeBytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n")
            out.flush()
        }
    }
}
