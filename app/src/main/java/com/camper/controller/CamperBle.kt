package com.camper.controller

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

enum class Link { Stopped, NoDevice, BluetoothOff, Searching, Connected }

data class CamperState(
    val link: Link = Link.Stopped,
    val security: Protocol.Security? = null,
    val env: Protocol.Env? = null,
    val power: Protocol.Power? = null,
    val outputs: Protocol.Outputs? = null,
    val config: Protocol.Config? = null,
    val info: Protocol.Info? = null,
    val solar: Protocol.Solar? = null,
    val solarOffered: Boolean = true,   // false when the phone's service list has no solar characteristic
    val lastUpdateMs: Long = 0L,
)

data class ScanHit(val address: String, val name: String?, val rssi: Int)

data class CmdResult(val ok: Boolean, val message: String)

/**
 * GATT client for the camper. One shared instance (see [get]) is used by both the
 * foreground service, which keeps the link alive, and the UI, which observes [state].
 */
@SuppressLint("MissingPermission")
class CamperBle private constructor(private val ctx: Context) {

    companion object {
        private const val TAG = "CamperBle"

        @Volatile
        private var instance: CamperBle? = null

        fun get(context: Context): CamperBle =
            instance ?: synchronized(this) {
                instance ?: CamperBle(context.applicationContext).also { instance = it }
            }
    }

    private class Chars(
        val sec: BluetoothGattCharacteristic,
        val env: BluetoothGattCharacteristic,
        val pow: BluetoothGattCharacteristic,
        val out: BluetoothGattCharacteristic,
        val cfg: BluetoothGattCharacteristic,
        val info: BluetoothGattCharacteristic,
        val solar: BluetoothGattCharacteristic?,   // absent on older firmware
        val nonce: BluetoothGattCharacteristic,
        val cmd: BluetoothGattCharacteristic,
        val res: BluetoothGattCharacteristic,
    )

    private class OpResult(val status: Int, val value: ByteArray?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(CamperState())
    val state: StateFlow<CamperState> = _state

    private val _hits = MutableStateFlow<List<ScanHit>>(emptyList())
    val scanHits: StateFlow<List<ScanHit>> = _hits

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val adapter: BluetoothAdapter?
        get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    @Volatile private var running = false
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var chars: Chars? = null
    private var sessionJob: Job? = null
    private var reconnectJob: Job? = null
    private var scanJob: Job? = null

    // One GATT operation at a time: the Android stack drops overlapping requests.
    private val opMutex = Mutex()
    private val cmdMutex = Mutex()
    @Volatile private var pendingOp: CancellableContinuation<OpResult>? = null
    @Volatile private var resultWaiter: CompletableDeferred<Int>? = null

    // ------------------------------------------------------------------
    // Public control
    // ------------------------------------------------------------------
    fun start() {
        if (running) return
        running = true
        connectNow()
    }

    fun stop() {
        running = false
        reconnectJob?.cancel()
        teardown()
        _state.update { it.copy(link = Link.Stopped) }
    }

    /** Remember a new camper address and (re)connect to it. */
    fun selectDevice(address: String) {
        Prefs.setAddress(ctx, address)
        stopScan()
        if (running) {
            reconnectJob?.cancel()
            teardown()
            connectNow()
        } else {
            _state.update { it.copy(link = Link.Stopped) }
        }
    }

    // ------------------------------------------------------------------
    // Connection management
    // ------------------------------------------------------------------
    private fun setLink(link: Link) {
        _state.update { it.copy(link = link) }
    }

    private fun connectNow() {
        if (!running) return
        val address = Prefs.address(ctx)
        if (address == null) {
            setLink(Link.NoDevice)
            return
        }
        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            setLink(Link.BluetoothOff)
            scheduleReconnect(5000)
            return
        }
        try {
            val device = ad.getRemoteDevice(address)
            setLink(Link.Searching)
            // autoConnect = true: the phone keeps trying in the background and connects
            // whenever the camper comes into range.
            gatt = device.connectGatt(ctx, true, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            Log.w(TAG, "connect failed", e)
            scheduleReconnect(5000)
        }
    }

    private fun scheduleReconnect(delayMs: Long) {
        if (!running) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            connectNow()
        }
    }

    private fun teardown() {
        sessionJob?.cancel()
        sessionJob = null
        val g = gatt
        gatt = null
        chars = null
        failPending()
        try {
            g?.disconnect()
            g?.close()
        } catch (e: Exception) {
            Log.w(TAG, "teardown", e)
        }
    }

    private fun failPending() {
        val c = pendingOp
        pendingOp = null
        if (c != null && c.isActive) c.resume(OpResult(-1, null))
        resultWaiter?.complete(-1)     // wakes a command that was waiting for an answer
        resultWaiter = null
    }

    private fun onLinkLost(g: BluetoothGatt) {
        if (g !== gatt) {
            g.close()
            return
        }
        teardown()
        if (running) {
            setLink(Link.Searching)
            scheduleReconnect(2000)
        }
    }

    // ------------------------------------------------------------------
    // GATT callbacks (run on Binder threads)
    // ------------------------------------------------------------------
    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) g.close()
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                // Android caches the service list per device and the firmware cannot send a
                // "services changed" message, so drop the cache to see characteristics added by a firmware update.
                try { g.javaClass.getMethod("refresh").invoke(g) } catch (_: Exception) { }
                g.discoverServices()
            } else {
                Log.i(TAG, "disconnected: status=$status state=$newState")
                onLinkLost(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val service = if (status == BluetoothGatt.GATT_SUCCESS) g.getService(Protocol.SERVICE) else null
            val found = service?.let { buildChars(it) }
            if (found == null) {
                Log.w(TAG, "camper service not found (status $status)")
                onLinkLost(g)
                return
            }
            chars = found
            _state.update { it.copy(solarOffered = found.solar != null) }
            sessionJob?.cancel()
            sessionJob = scope.launch { setupSession(g, found) }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) {
            completeOp(OpResult(status, value))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            completeOp(OpResult(status, null))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            completeOp(OpResult(status, null))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleValue(c.uuid, value)
        }
    }

    private fun buildChars(s: android.bluetooth.BluetoothGattService): Chars? {
        fun ch(id: UUID) = s.getCharacteristic(id)
        return Chars(
            ch(Protocol.SECURITY) ?: return null,
            ch(Protocol.ENVIRONMENT) ?: return null,
            ch(Protocol.POWER) ?: return null,
            ch(Protocol.OUTPUTS) ?: return null,
            ch(Protocol.CONFIG) ?: return null,
            ch(Protocol.INFO) ?: return null,
            ch(Protocol.SOLAR),
            ch(Protocol.NONCE) ?: return null,
            ch(Protocol.COMMAND) ?: return null,
            ch(Protocol.RESULT) ?: return null,
        )
    }

    private fun completeOp(r: OpResult) {
        val c = pendingOp
        pendingOp = null
        if (c != null && c.isActive) c.resume(r)
    }

    private fun handleValue(uuid: UUID, v: ByteArray) {
        val now = System.currentTimeMillis()
        when (uuid) {
            Protocol.SECURITY -> Protocol.parseSecurity(v)?.let { p ->
                _state.update { it.copy(security = p, lastUpdateMs = now) }
            }
            Protocol.ENVIRONMENT -> Protocol.parseEnv(v)?.let { p ->
                _state.update { it.copy(env = p, lastUpdateMs = now) }
            }
            Protocol.POWER -> Protocol.parsePower(v)?.let { p ->
                _state.update { it.copy(power = p, lastUpdateMs = now) }
            }
            Protocol.OUTPUTS -> Protocol.parseOutputs(v)?.let { p ->
                _state.update { it.copy(outputs = p, lastUpdateMs = now) }
            }
            Protocol.CONFIG -> Protocol.parseConfig(v)?.let { p ->
                _state.update { it.copy(config = p, lastUpdateMs = now) }
            }
            Protocol.INFO -> Protocol.parseInfo(v)?.let { p ->
                _state.update { it.copy(info = p, lastUpdateMs = now) }
            }
            Protocol.SOLAR -> Protocol.parseSolar(v)?.let { p ->
                _state.update { it.copy(solar = p, lastUpdateMs = now) }
            }
            Protocol.RESULT -> if (v.size >= 2) resultWaiter?.complete(v[1].toInt() and 0xFF)
        }
    }

    // ------------------------------------------------------------------
    // Serialized GATT operations
    // ------------------------------------------------------------------
    private suspend fun doOp(timeoutMs: Long = 5000, begin: () -> Boolean): OpResult? =
        opMutex.withLock {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<OpResult> { cont ->
                    pendingOp = cont
                    cont.invokeOnCancellation { pendingOp = null }
                    val started = try {
                        begin()
                    } catch (e: Exception) {
                        Log.w(TAG, "operation failed to start", e)
                        false
                    }
                    if (!started) {
                        pendingOp = null
                        if (cont.isActive) cont.resume(OpResult(-1, null))
                    }
                }
            }
        }

    private suspend fun readChar(g: BluetoothGatt, c: BluetoothGattCharacteristic): ByteArray? {
        val r = doOp { g.readCharacteristic(c) }
        return if (r != null && r.status == BluetoothGatt.GATT_SUCCESS) r.value else null
    }

    private suspend fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val d = c.getDescriptor(Protocol.CCCD) ?: return false
        val r = doOp {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        }
        return r != null && r.status == BluetoothGatt.GATT_SUCCESS
    }

    private suspend fun setupSession(g: BluetoothGatt, ch: Chars) {
        for (c in listOfNotNull(ch.sec, ch.env, ch.pow, ch.out, ch.solar, ch.res)) {
            if (!enableNotify(g, c)) {
                Log.w(TAG, "could not enable notifications on ${c.uuid}")
                onLinkLost(g)
                return
            }
        }
        for (c in listOfNotNull(ch.sec, ch.env, ch.pow, ch.out, ch.cfg, ch.info, ch.solar)) {
            val v = readChar(g, c)
            if (v != null) handleValue(c.uuid, v)
        }
        if (g === gatt) setLink(Link.Connected)
    }

    // ------------------------------------------------------------------
    // Commands
    // ------------------------------------------------------------------
    suspend fun setMode(mode: Int) = send(Protocol.cmdMode(mode))
    suspend fun setFan(step: Int) = send(Protocol.cmdFan(step))
    suspend fun setLight(on: Boolean, percent: Int) = send(Protocol.cmdLight(on, percent))
    suspend fun setSetpoint(degF: Int) = send(Protocol.cmdSetpoint(degF))
    suspend fun setCamera(on: Boolean) = send(Protocol.cmdCamera(on))
    suspend fun acknowledge() = send(Protocol.cmdAck())
    suspend fun setVoltageLimits(critical: Boolean, setMv: Int, clearMv: Int) =
        send(Protocol.cmdVolts(if (critical) 1 else 0, setMv, clearMv))

    private suspend fun send(body: ByteArray): CmdResult {
        val key = Prefs.key(ctx) ?: return CmdResult(false, "No key saved: enter the camper key in Settings")
        val g = gatt
        val ch = chars
        if (g == null || ch == null || _state.value.link != Link.Connected) {
            return CmdResult(false, "Not connected to the camper")
        }
        return cmdMutex.withLock {
            val nonce = readChar(g, ch.nonce)
            if (nonce == null || nonce.size != 8) {
                return@withLock CmdResult(false, "Could not read the camper's nonce")
            }
            val payload = body + Protocol.mac(key, nonce, body)
            val waiter = CompletableDeferred<Int>()
            resultWaiter = waiter
            val w = doOp { g.writeCharacteristic(ch.cmd, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS }
            if (w == null || w.status != BluetoothGatt.GATT_SUCCESS) {
                resultWaiter = null
                return@withLock CmdResult(false, "Write to the camper failed")
            }
            var code = withTimeoutOrNull(3000) { waiter.await() }
            resultWaiter = null
            if (code == null) {
                // Notification missed: read the result characteristic directly.
                val v = readChar(g, ch.res)
                // Firmware 0.5+ returns {0, 0xFF} when this connection has no result yet: treat as no answer.
                code = if (v != null && v.size >= 2 && (v[1].toInt() and 0xFF) != 0xFF) v[1].toInt() and 0xFF else null
            }
            if (code == 0) {
                // The Config characteristic does not notify, so re-read it once the firmware has applied the change
                // (it runs the command on its next loop and refreshes the value on its next 250 ms tick).
                delay(600)
                readChar(g, ch.cfg)?.let { handleValue(Protocol.CONFIG, it) }
            }
            if (code == null) CmdResult(false, "No answer from the camper")
            else if (code < 0) CmdResult(false, "Connection to the camper was lost")
            else CmdResult(code == 0, Protocol.resultText(code))
        }
    }

    // ------------------------------------------------------------------
    // Scanning for the camper (used once, from Settings)
    // ------------------------------------------------------------------
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rec = result.scanRecord
            val hasService = rec?.serviceUuids?.any { it.uuid == Protocol.SERVICE } == true
            val name = rec?.deviceName
            if (!hasService && name != "Camper") return
            val hit = ScanHit(result.device.address, name, result.rssi)
            _hits.update { list -> list.filter { it.address != hit.address } + hit }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
            _scanning.value = false
        }
    }

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        if (_scanning.value) return
        _hits.value = emptyList()
        _scanning.value = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(emptyList<ScanFilter>(), settings, scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "startScan", e)
            _scanning.value = false
            return
        }
        scanJob?.cancel()
        scanJob = scope.launch {
            delay(12000)
            stopScan()
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        if (!_scanning.value) return
        _scanning.value = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
    }
}
