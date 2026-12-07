package eud.app.detect

import eud.core.detect.Gdl90
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Listens for GDL 90 datagrams on UDP port 4000. Join the receiver box's Wi-Fi network
 * (e.g. "stratux") and it starts sending aircraft traffic to the phone automatically.
 */
class AdsbReceiver {
    fun datagrams(): Flow<ByteArray> = callbackFlow {
        val socket = DatagramSocket(null).apply {
            reuseAddress = true
            soTimeout = 1_000
            bind(InetSocketAddress(Gdl90.UDP_PORT))
        }
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val t = thread(name = "adsb-udp", isDaemon = true) {
            val buf = ByteArray(8192)
            while (running.get()) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    trySend(buf.copyOfRange(0, p.length))
                } catch (_: SocketTimeoutException) {
                } catch (e: Exception) {
                    if (running.get()) close(e)
                    break
                }
            }
        }
        awaitClose { running.set(false); socket.close(); t.interrupt() }
    }.flowOn(Dispatchers.IO)
}
