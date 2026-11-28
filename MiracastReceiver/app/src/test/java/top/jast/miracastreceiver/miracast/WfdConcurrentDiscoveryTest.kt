package top.jast.miracastreceiver.miracast

import android.content.ContextWrapper
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class WfdConcurrentDiscoveryTest {
    @Test fun newSourceIsDialedWhilePreviousSourceSessionIsStillRunning() {
        val firstRunning = CountDownLatch(1)
        val secondRunning = CountDownLatch(1)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.2")).use { first ->
            first.soTimeout = 10000
            val context = object : ContextWrapper(null) {
                override fun getPackageName() = "top.jast.miracastreceiver"
            }
            val receiver = WfdServer(context, port = first.localPort,
                subnetProvider = { "127.0.0." }, sessionRunner = { socket ->
                    if (socket.inetAddress.hostAddress == "127.0.0.2") firstRunning.countDown()
                    else secondRunning.countDown()
                    // Simulate an established RTSP session blocking until its sender closes.
                    runCatching { socket.getInputStream().read() }
                })
            receiver.start()
            try {
                first.accept().use { firstPeer ->
                    assertTrue(firstRunning.await(5, TimeUnit.SECONDS))
                    // The second sender appears only after the first session is active.
                    ServerSocket(first.localPort, 1, InetAddress.getByName("127.0.0.3")).use { second ->
                        second.soTimeout = 10000
                        second.accept().use { secondPeer ->
                            assertTrue(secondRunning.await(5, TimeUnit.SECONDS))
                            assertFalse(firstPeer.isClosed)
                            assertFalse(secondPeer.isClosed)
                        }
                    }
                }
            } finally { receiver.stop() }
        }
    }

    @Test fun pausingDuringDiscoveryClosesConnectedSocketsWithoutStartingSessions() {
        val directory = java.nio.file.Files.createTempDirectory("wfd-scan-pause").toFile()
        val marker = java.io.File(directory, "wfd-scan.pause")
        val checks = java.util.concurrent.atomic.AtomicInteger()
        val sessions = java.util.concurrent.atomic.AtomicInteger()
        val context = object : ContextWrapper(null) {
            override fun getPackageName() = "com.weekd.miracastreceiver.miracasttest"
            override fun getFilesDir(): java.io.File {
                // 循环和批次开始时放行，在已连接批次的下一次检查时暂停。
                if (checks.incrementAndGet() == 3) marker.createNewFile()
                return directory
            }
        }
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.2")).use { source ->
                source.soTimeout = 5000
                val receiver = WfdServer(context, port = source.localPort,
                    subnetProvider = { "127.0.0." }, sessionRunner = { sessions.incrementAndGet(); Unit })
                receiver.start()
                try {
                    source.accept().use { peer ->
                        peer.soTimeout = 4000
                        assertEquals("暂停后应关闭本批次连接", -1, peer.getInputStream().read())
                        assertTrue(marker.exists())
                        assertEquals("暂停后不得启动会话", 0, sessions.get())
                    }
                } finally { receiver.stop() }
            }
        } finally { directory.deleteRecursively() }
    }
}
