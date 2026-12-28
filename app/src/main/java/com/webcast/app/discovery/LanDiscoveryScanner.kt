package com.webcast.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.webcast.app.core.AppConfig
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.core.NetworkUtils
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

/**
 * Phone-side Zero-Config LAN Discovery Scanner:
 * Combines active UDP Broadcast probing (instant, router-resilient) with Android NSD/mDNS.
 */
class LanDiscoveryScanner(
    context: Context,
    private val onTvFound: (DiscoveredTv) -> Unit
) {
    companion object {
        private const val TAG = "LanDiscoveryScanner"
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val executor = Executors.newSingleThreadExecutor()

    private var nsdListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        startUdpProbeLoop()
        startNsdDiscovery()
    }

    fun stop() {
        running = false
        val listener = nsdListener
        nsdListener = null
        if (listener != null) {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
    }

    fun triggerImmediateProbe() {
        if (!running) return
        executor.execute { sendSingleUdpProbeSweep() }
    }

    private fun startUdpProbeLoop() {
        executor.execute {
            while (running) {
                sendSingleUdpProbeSweep()
                try {
                    Thread.sleep(2500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun sendSingleUdpProbeSweep() {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 700
            }
            val probeBytes = AppConfig.UDP_PROBE_MAGIC.toByteArray(Charsets.UTF_8)
            for (bcast in NetworkUtils.getBroadcastAddresses()) {
                try {
                    val packet = DatagramPacket(probeBytes, probeBytes.size, bcast, AppConfig.UDP_DISCOVERY_PORT)
                    socket.send(packet)
                } catch (_: Exception) {
                }
            }

            // Collect replies for up to 700ms
            val buf = ByteArray(1024)
            val deadline = System.currentTimeMillis() + 700L
            while (running && System.currentTimeMillis() < deadline) {
                try {
                    val resp = DatagramPacket(buf, buf.size)
                    socket.receive(resp)
                    val text = String(resp.data, 0, resp.length, Charsets.UTF_8)
                    val json = JSONObject(text)
                    if (json.optString("type") == AppConfig.UDP_REPLY_TYPE) {
                        val ip = json.optString("ip").ifBlank { resp.address.hostAddress.orEmpty() }
                        val name = json.optString("name", "Android TV")
                        val wsPort = json.optInt("wsPort", AppConfig.WS_PORT)
                        val httpPort = json.optInt("httpPort", AppConfig.HTTP_PORT)
                        if (ip.isNotBlank()) {
                            onTvFound(DiscoveredTv(name, ip, wsPort, httpPort, "UDP"))
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    break
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "UDP probe sweep error", e)
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun startNsdDiscovery() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.contains("_webcasttv")) {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = info.host?.hostAddress ?: return
                            onTvFound(
                                DiscoveredTv(
                                    name = info.serviceName.removePrefix("WebCastTV-"),
                                    host = host,
                                    wsPort = info.port,
                                    source = "mDNS"
                                )
                            )
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        nsdListener = listener
        try {
            nsdManager.discoverServices(AppConfig.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "NSD discovery failed", e)
        }
    }
}
