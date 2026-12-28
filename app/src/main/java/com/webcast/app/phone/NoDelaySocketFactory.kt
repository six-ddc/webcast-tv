package com.webcast.app.phone

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** Sends small touch messages immediately instead of letting TCP batch them. */
object NoDelaySocketFactory : SocketFactory() {
    private val delegate = SocketFactory.getDefault()

    override fun createSocket(): Socket = delegate.createSocket().noDelay()

    override fun createSocket(host: String, port: Int): Socket = delegate.createSocket(host, port).noDelay()

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).noDelay()

    override fun createSocket(host: InetAddress, port: Int): Socket = delegate.createSocket(host, port).noDelay()

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        delegate.createSocket(address, port, localAddress, localPort).noDelay()

    private fun Socket.noDelay() = apply { tcpNoDelay = true }
}
