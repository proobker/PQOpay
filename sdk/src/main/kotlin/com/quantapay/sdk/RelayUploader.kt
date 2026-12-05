package com.quantapay.sdk

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.quantapay.core.Chunks
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Hands a packet to the nearest QuantaPay relay over BLE. The relay forwards it to the
 * server when it can; see docs/relay-protocol.md for what the relay side implements.
 */
class RelayUploader(context: Context) {
    private val appContext = context.applicationContext
    private val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    /** Needs BLUETOOTH_SCAN and BLUETOOTH_CONNECT (location below Android 12) granted first. */
    @SuppressLint("MissingPermission")
    suspend fun upload(packet: ByteArray, scanTimeoutMs: Long = 10_000) {
        if (adapter == null || !adapter.isEnabled) throw IOException("Bluetooth is off")
        val device = withTimeout(scanTimeoutMs) { findRelay() }
        Session(device).use { it.send(packet) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun findRelay(): BluetoothDevice = suspendCancellableCoroutine { cont ->
        val scanner = adapter.bluetoothLeScanner ?: run {
            cont.resumeWith(Result.failure(IOException("BLE scanner unavailable")))
            return@suspendCancellableCoroutine
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                scanner.stopScan(this)
                if (cont.isActive) cont.resume(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                if (cont.isActive) cont.resumeWith(Result.failure(IOException("BLE scan failed: $errorCode")))
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, callback)
        cont.invokeOnCancellation { scanner.stopScan(callback) }
    }

    @SuppressLint("MissingPermission")
    private inner class Session(device: BluetoothDevice) : AutoCloseable {
        private val events = Channel<Event>(Channel.UNLIMITED)
        private val gatt: BluetoothGatt = device.connectGatt(appContext, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                events.trySend(if (newState == BluetoothProfile.STATE_CONNECTED) Event.Connected else Event.Disconnected(status))
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                events.trySend(Event.Mtu(mtu))
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                events.trySend(Event.Services(status))
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                events.trySend(Event.Written(status))
            }
        }, BluetoothDevice.TRANSPORT_LE)

        suspend fun send(packet: ByteArray) = withTimeout(30_000) {
            expect<Event.Connected>()
            gatt.requestMtu(REQUESTED_MTU)
            val mtu = expect<Event.Mtu>().mtu
            gatt.discoverServices()
            if (expect<Event.Services>().status != BluetoothGatt.GATT_SUCCESS) throw IOException("service discovery failed")

            val ch = gatt.getService(SERVICE_UUID)?.getCharacteristic(PACKET_UUID)
                ?: throw IOException("device is not a QuantaPay relay")

            // ATT header takes 3 bytes of the MTU.
            val frames = Chunks.split(packet, mtu - 3, random.nextInt().toLong() and 0xffffffffL)
            for (frame in frames) {
                write(ch, frame)
                if (expect<Event.Written>().status != BluetoothGatt.GATT_SUCCESS) throw IOException("relay refused a frame")
            }
        }

        private fun write(ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                @Suppress("DEPRECATION")
                ch.value = value
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(ch)
            }
        }

        private suspend inline fun <reified T : Event> expect(): T {
            while (true) {
                when (val e = events.receive()) {
                    is T -> return e
                    is Event.Disconnected -> throw IOException("relay disconnected (status ${e.status})")
                    else -> Unit
                }
            }
        }

        override fun close() {
            gatt.disconnect()
            gatt.close()
        }
    }

    private sealed interface Event {
        data object Connected : Event
        data class Disconnected(val status: Int) : Event
        data class Mtu(val mtu: Int) : Event
        data class Services(val status: Int) : Event
        data class Written(val status: Int) : Event
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6b1f0001-5a3c-4c8e-9a0e-51d0a7c1f2b4")
        val PACKET_UUID: UUID = UUID.fromString("6b1f0002-5a3c-4c8e-9a0e-51d0a7c1f2b4")
        private const val REQUESTED_MTU = 247
        private val random = SecureRandom()
    }
}
