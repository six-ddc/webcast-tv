package com.webcast.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.webcast.app.core.AppConfig
import com.webcast.app.core.NetworkUtils
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * TV-side Zero-Config LAN Discovery Responder:
 * 1) UDP Broadcast Listener on port 8767 (responds immediately to phone probes, <50ms, works even if router blocks mDNS).
 * 2) Android NSD (mDNS) advertiser for _webcasttv._tcp. as a complementary standard channel.
 */
class LanDiscoveryResponder(private val context: Context) {

    companion object {
        private const val TAG = "LanDiscoveryResponder"
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val executor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    @Volatile
    private var running = false
    private var nsdRegistered = false

    private val deviceDisplayName: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android TV" }

    fun start() {
        if (running) return
        running = true
        acquireMulticastLock()
        startUdpResponder()
        startNsdAdvertiser()
    }

    fun stop() {
        running = false
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null

        val listener = nsdListener
        nsdListener = null
        if (listener != null && nsdRegistered) {
            try {
                nsdManager.unregisterService(listener)
            } catch (_: Exception) {
            }
        }
        nsdRegistered = false
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        try {
            val lock = wifiManager?.createMulticastLock("WebCastTV_DiscoveryLock")
            lock?.setReferenceCounted(false)
            lock?.acquire()
            multicastLock = lock
        } catch (e: Exception) {
            Log.w(TAG, "MulticastLock unavailable", e)
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun startUdpResponder() {
        executor.execute {
            try {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(AppConfig.UDP_DISCOVERY_PORT))
                }
                udpSocket = socket
                Log.i(TAG, "UDP Discovery Responder listening on port ${AppConfig.UDP_DISCOVERY_PORT}")

                val buffer = ByteArray(1024)
                while (running) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg == AppConfig.UDP_PROBE_MAGIC) {
                        val replyJson = JSONObject().apply {
                            put("type", AppConfig.UDP_REPLY_TYPE)
                            put("name", deviceDisplayName)
                            put("ip", NetworkUtils.getLocalIpv4Address())
                            put("wsPort", AppConfig.WS_PORT)
                            put("httpPort", AppConfig.HTTP_PORT)
                        }.toString().toByteArray(Charsets.UTF_8)

                        val reply = DatagramPacket(replyJson, replyJson.size, packet.address, packet.port)
                        socket.send(reply)
                    }
                }
            } catch (e: Exception) {
                if (running) Log.e(TAG, "UDP responder error", e)
            }
        }
    }

    private fun startNsdAdvertiser() {
        val info = NsdServiceInfo().apply {
            serviceName = "WebCastTV-$deviceDisplayName"
            serviceType = AppConfig.NSD_SERVICE_TYPE
            port = AppConfig.WS_PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                nsdRegistered = true
                Log.i(TAG, "NSD registered: ${serviceInfo.serviceName}")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                nsdRegistered = false
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                nsdRegistered = false
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        nsdListener = listener
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "NSD registration failed", e)
        }
    }
}
