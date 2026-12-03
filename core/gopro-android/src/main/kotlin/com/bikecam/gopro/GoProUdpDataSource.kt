package com.bikecam.gopro

import android.net.Network
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Recebe o stream UDP da GoPro pelo Wi-Fi dela. O UdpDataSource do Media3 não permite prender o
 * socket a uma rede, e a rede padrão do celular continua sendo outra (dados móveis).
 */
@OptIn(UnstableApi::class)
internal class GoProUdpDataSource(private val network: Network, private val timeoutMs: Int) : BaseDataSource(true) {

    private val buffer = ByteArray(MAX_PACKET)
    private val packet = DatagramPacket(buffer, buffer.size)
    private var socket: DatagramSocket? = null
    private var uri: Uri? = null
    private var position = 0
    private var remaining = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val s = DatagramSocket(null)
        socket = s
        try {
            s.reuseAddress = true
            s.receiveBufferSize = RECEIVE_BUFFER // aguenta a rajada de um quadro-chave
            s.soTimeout = timeoutMs
            network.bindSocket(s)
            s.bind(InetSocketAddress(dataSpec.uri.port))
        } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (remaining == 0) {
            val s = socket ?: throw DataSourceException(IOException("fechado"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            try {
                packet.setData(buffer, 0, buffer.size)
                s.receive(packet)
            } catch (e: SocketTimeoutException) {
                throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
            } catch (e: IOException) {
                throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            }
            position = 0
            remaining = packet.length
            bytesTransferred(remaining)
        }
        val n = minOf(remaining, length)
        System.arraycopy(buffer, position, target, offset, n)
        position += n
        remaining -= n
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        remaining = 0
        socket?.let {
            it.close()
            socket = null
            transferEnded()
        }
    }

    private companion object {
        const val MAX_PACKET = 65_507
        const val RECEIVE_BUFFER = 1_048_576
    }
}
