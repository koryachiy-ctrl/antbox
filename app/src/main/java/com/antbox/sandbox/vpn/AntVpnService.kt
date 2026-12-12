package com.antbox.sandbox.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.antbox.sandbox.MainActivity
import com.antbox.sandbox.logs.AntLogStore
import com.antbox.sandbox.logs.LogCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class AntVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile
    private var isRunning = false
    private var workerThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitor()
            return START_NOT_STICKY
        }
        startForegroundNotification()
        startMonitor()
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "antbox_monitor"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Муравей: Мониторинг среды",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setContentTitle("Муравей активен")
            .setContentText("Лёгкий мониторинг DNS-запросов и защита от телеметрии")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(openIntent)
            .build()

        startForeground(101, notification)
    }

    private fun startMonitor() {
        if (isRunning) return
        try {
            val builder = Builder()
                .setSession("AntBox Муравей")
                .setMtu(1500)
                .addAddress("10.8.0.2", 32)
                .addDnsServer("10.8.0.1")
                .addRoute("10.8.0.1", 32)

            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {
            }

            vpnInterface = builder.establish()
            if (vpnInterface == null) {
                AntLogStore.add(LogCategory.SYSTEM, "Муравей", "Не удалось запустить локальный туннель", true)
                stopSelf()
                return
            }

            isRunning = true
            _isActive.value = true
            AntLogStore.add(LogCategory.SYSTEM, "Муравей", "Мониторинг сети запущен (только DNS, ~0% нагрузки)")

            val fd = vpnInterface!!.fileDescriptor
            workerThread = thread(name = "AntDnsLoop", isDaemon = true) {
                runDnsProxyLoop(fd)
            }
        } catch (e: Exception) {
            AntLogStore.add(LogCategory.SYSTEM, "Муравей", "Ошибка запуска: ${e.message}", true)
            stopMonitor()
        }
    }

    private fun runDnsProxyLoop(fd: java.io.FileDescriptor) {
        val input = FileInputStream(fd)
        val output = FileOutputStream(fd)
        val packet = ByteArray(2048)
        val upstreamDns = InetAddress.getByName("1.1.1.1")

        while (isRunning) {
            val length = try {
                input.read(packet)
            } catch (_: Exception) {
                break
            }
            if (length <= 0) continue
            if (length < 28) continue

            val version = (packet[0].toInt() ushr 4) and 0x0F
            if (version != 4) continue
            val ihl = (packet[0].toInt() and 0x0F) * 4
            val protocol = packet[9].toInt() and 0xFF
            if (protocol != 17 || length < ihl + 8) continue

            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            if (dstPort != 53) continue

            val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
            val dnsOffset = ihl + 8
            val dnsLen = minOf(udpLen - 8, length - dnsOffset)
            if (dnsLen < 12) continue

            val dnsQuery = packet.copyOfRange(dnsOffset, dnsOffset + dnsLen)
            val domain = parseDnsDomain(dnsQuery) ?: continue

            val blocked = _blockTrackers.value && isTrackerDomain(domain)
            val suspicious = blocked || isTelemetryKeyword(domain)

            if (blocked) {
                AntLogStore.add(
                    LogCategory.BLOCKED,
                    "Щит",
                    "Заблокирован трекер: $domain",
                    isSuspicious = true
                )
                val nxDomain = buildNxDomainResponse(dnsQuery)
                val replyPacket = buildIpv4UdpReply(packet, ihl, nxDomain)
                synchronized(output) {
                    output.write(replyPacket)
                }
                continue
            }

            AntLogStore.add(
                LogCategory.NETWORK,
                "DNS",
                "Обращение к $domain",
                isSuspicious = suspicious
            )

            try {
                DatagramSocket().use { socket ->
                    protect(socket)
                    socket.soTimeout = 2500
                    socket.send(DatagramPacket(dnsQuery, dnsQuery.size, upstreamDns, 53))
                    val respBuf = ByteArray(1500)
                    val respPacket = DatagramPacket(respBuf, respBuf.size)
                    socket.receive(respPacket)
                    val dnsReply = respBuf.copyOfRange(0, respPacket.length)
                    val replyPacket = buildIpv4UdpReply(packet, ihl, dnsReply)
                    synchronized(output) {
                        output.write(replyPacket)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun parseDnsDomain(dns: ByteArray): String? {
        var idx = 12
        val sb = StringBuilder()
        while (idx < dns.size) {
            val len = dns[idx].toInt() and 0xFF
            if (len == 0) break
            if ((len and 0xC0) == 0xC0) break
            idx++
            if (idx + len > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(dns, idx, len, Charsets.UTF_8))
            idx += len
        }
        return if (sb.isEmpty()) null else sb.toString().lowercase()
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray {
        val resp = query.copyOf()
        if (resp.size >= 4) {
            resp[2] = ((resp[2].toInt() and 0x01) or 0x81).toByte()
            resp[3] = 0x83.toByte()
        }
        return resp
    }

    private fun buildIpv4UdpReply(request: ByteArray, reqIhl: Int, udpPayload: ByteArray): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalLen = ipHeaderLen + udpHeaderLen + udpPayload.size
        val out = ByteArray(totalLen)

        out[0] = 0x45.toByte()
        out[1] = 0x00
        out[2] = (totalLen ushr 8).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = 0x00
        out[5] = 0x01
        out[6] = 0x40
        out[7] = 0x00
        out[8] = 64
        out[9] = 17

        System.arraycopy(request, 16, out, 12, 4)
        System.arraycopy(request, 12, out, 16, 4)

        val checksum = computeIpChecksum(out, ipHeaderLen)
        out[10] = (checksum ushr 8).toByte()
        out[11] = (checksum and 0xFF).toByte()

        out[20] = request[reqIhl + 2]
        out[21] = request[reqIhl + 3]
        out[22] = request[reqIhl]
        out[23] = request[reqIhl + 1]

        val udpLen = udpHeaderLen + udpPayload.size
        out[24] = (udpLen ushr 8).toByte()
        out[25] = (udpLen and 0xFF).toByte()
        out[26] = 0x00
        out[27] = 0x00

        System.arraycopy(udpPayload, 0, out, 28, udpPayload.size)
        return out
    }

    private fun computeIpChecksum(buf: ByteArray, len: Int): Int {
        var sum = 0
        var i = 0
        val bb = ByteBuffer.wrap(buf)
        while (i < len) {
            if (i != 10) {
                sum += bb.getShort(i).toInt() and 0xFFFF
            }
            i += 2
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun isTrackerDomain(domain: String): Boolean {
        return TRACKER_DOMAINS.any { domain == it || domain.endsWith(".$it") }
    }

    private fun isTelemetryKeyword(domain: String): Boolean {
        return domain.contains("telemetry") ||
            domain.contains("metrics") ||
            domain.contains("analytics") ||
            domain.contains("tracker") ||
            domain.contains("stats.")
    }

    private fun stopMonitor() {
        isRunning = false
        _isActive.value = false
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        workerThread?.interrupt()
        workerThread = null
        AntLogStore.add(LogCategory.SYSTEM, "Муравей", "Мониторинг сети остановлен")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopMonitor()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.antbox.sandbox.STOP_VPN"

        private val _isActive = MutableStateFlow(false)
        val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

        private val _blockTrackers = MutableStateFlow(true)
        val blockTrackers: StateFlow<Boolean> = _blockTrackers.asStateFlow()

        fun setBlockTrackers(enabled: Boolean) {
            _blockTrackers.value = enabled
        }

        private val TRACKER_DOMAINS = setOf(
            "appmetrica.yandex.net",
            "appmetrica.yandex.ru",
            "mc.yandex.ru",
            "an.yandex.ru",
            "top-fwz1.mail.ru",
            "ad.mail.ru",
            "r.vk.com",
            "stats.vk-portal.net",
            "analytics.vk.com",
            "app-measurement.com",
            "firebase-settings.crashlytics.com",
            "crashlytics.com",
            "appsflyer.com",
            "adjust.com",
            "mytracker.ru",
            "tracker.my.com"
        )
    }
}
