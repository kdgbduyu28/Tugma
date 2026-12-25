package com.timborja.tugma.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.timborja.tugma.bt.soundcore.BtTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** RFCOMM socket as a [BtTransport]. */
internal class RfcommTransport(private val socket: BluetoothSocket) : BtTransport {
    private val input = socket.inputStream
    private val output = socket.outputStream
    private val buffer = ByteArray(1024)

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        output.write(bytes)
        output.flush()
    }

    override suspend fun read(): ByteArray = runInterruptible(Dispatchers.IO) {
        val n = input.read(buffer)
        if (n < 0) throw IOException("Connection closed")
        buffer.copyOf(n)
    }

    override fun close() {
        runCatching { socket.close() }
    }
}


/**
 * Opens an RFCOMM channel to [address] on [uuid]. Needs BLUETOOTH_CONNECT. The socket is closed
 * if connecting fails or the caller is cancelled, also while connect() is still blocking.
 */
@SuppressLint("MissingPermission")
internal suspend fun openRfcomm(context: Context, address: String, uuid: UUID, secure: Boolean = true): RfcommTransport {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("Bluetooth is unavailable")
    if (!adapter.isEnabled) throw IOException("Bluetooth is off")
    val socket = try {
        val device = adapter.getRemoteDevice(address)
        if (secure) device.createRfcommSocketToServiceRecord(uuid) else device.createInsecureRfcommSocketToServiceRecord(uuid)
    } catch (e: SecurityException) {
        throw IOException("Tugma isn't allowed to use Bluetooth. Turn on Nearby devices for it in Android Settings.", e)
    }
    try {
        suspendCancellableCoroutine<Unit> { cont ->
            // connect() ignores thread interrupts; closing the socket is what stops it.
            cont.invokeOnCancellation { runCatching { socket.close() } }
            Dispatchers.IO.asExecutor().execute {
                runCatching { socket.connect() }.fold({ cont.resume(Unit) }, { cont.resumeWithException(it) })
            }
        }
        return RfcommTransport(socket)
    } catch (t: Throwable) {
        runCatching { socket.close() }
        throw t
    }
}
