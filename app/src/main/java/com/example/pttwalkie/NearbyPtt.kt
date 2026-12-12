package com.example.pttwalkie

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnStatus { Disconnected, Connecting, Connected }
enum class Role { None, Host, Scanner }
data class DiscoveredEndpoint(val id: String, val name: String)

/** First byte of every payload. */
private object Msg {
    const val AUDIO: Byte = 0
    const val TALK_START: Byte = 1
    const val TALK_END: Byte = 2
}

/**
 * Wraps Nearby Connections (P2P_POINT_TO_POINT) and the audio pipeline.
 * One instance lives in the ViewModel so it survives rotation.
 */
class NearbyPtt(context: Context) {

    private val appContext = context.applicationContext
    private val client: ConnectionsClient = Nearby.getConnectionsClient(appContext)
    private val strategy = Strategy.P2P_POINT_TO_POINT
    private val serviceId = "com.example.pttwalkie.PTT"
    private val main = Handler(Looper.getMainLooper())

    private val mic = MicStreamer { pcm -> sendAudio(pcm) }
    private val player = AudioPlayer()

    private var nickname = "Device"
    private var remoteEndpointId: String? = null
    private var pendingEndpointName: String? = null

    private val _status = MutableStateFlow(ConnStatus.Disconnected)
    val status: StateFlow<ConnStatus> = _status.asStateFlow()

    private val _role = MutableStateFlow(Role.None)
    val role: StateFlow<Role> = _role.asStateFlow()

    private val _detail = MutableStateFlow("Choose Host or Scan to begin.")
    val detail: StateFlow<String> = _detail.asStateFlow()

    private val _remoteName = MutableStateFlow<String?>(null)
    val remoteName: StateFlow<String?> = _remoteName.asStateFlow()

    private val _endpoints = MutableStateFlow<List<DiscoveredEndpoint>>(emptyList())
    val endpoints: StateFlow<List<DiscoveredEndpoint>> = _endpoints.asStateFlow()

    private val _transmitting = MutableStateFlow(false)
    val transmitting: StateFlow<Boolean> = _transmitting.asStateFlow()

    private val _receiving = MutableStateFlow(false)
    val receiving: StateFlow<Boolean> = _receiving.asStateFlow()

    private val receivingTimeout = Runnable { _receiving.value = false }

    // ---------------------------------------------------------------- Host / Scan

    fun startHosting(name: String) {
        resetAll()
        nickname = name.ifBlank { "Device" }
        _role.value = Role.Host
        _detail.value = "Starting…"
        val options = AdvertisingOptions.Builder().setStrategy(strategy).build()
        client.startAdvertising(nickname, serviceId, lifecycleCallback, options)
            .addOnSuccessListener { _detail.value = "Hosting as \"$nickname\". Waiting for another phone…" }
            .addOnFailureListener { fail("Could not start hosting", it) }
    }

    fun startScanning(name: String) {
        resetAll()
        nickname = name.ifBlank { "Device" }
        _role.value = Role.Scanner
        _detail.value = "Starting…"
        val options = DiscoveryOptions.Builder().setStrategy(strategy).build()
        client.startDiscovery(serviceId, discoveryCallback, options)
            .addOnSuccessListener { _detail.value = "Scanning for hosts nearby…" }
            .addOnFailureListener { fail("Could not start scanning", it) }
    }

    fun connectTo(endpoint: DiscoveredEndpoint) {
        if (_status.value != ConnStatus.Disconnected) return
        _status.value = ConnStatus.Connecting
        _detail.value = "Connecting to ${endpoint.name}…"
        pendingEndpointName = endpoint.name
        client.requestConnection(nickname, endpoint.id, lifecycleCallback)
            .addOnFailureListener {
                _status.value = ConnStatus.Disconnected
                fail("Could not reach ${endpoint.name}", it)
            }
    }

    /** Stops everything and returns to the idle screen. */
    fun disconnect() {
        resetAll()
        _detail.value = "Disconnected. Choose Host or Scan to begin."
    }

    fun shutdown() {
        resetAll()
    }

    // ---------------------------------------------------------------- Push to talk

    fun startTransmit() {
        val id = remoteEndpointId ?: return
        if (_status.value != ConnStatus.Connected || _transmitting.value) return
        val micOk = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!micOk) {
            _detail.value = "Microphone permission is required to talk."
            return
        }
        send(id, byteArrayOf(Msg.TALK_START))
        if (mic.start()) {
            _transmitting.value = true
        } else {
            send(id, byteArrayOf(Msg.TALK_END))
            _detail.value = "Could not open the microphone. Is another app using it?"
        }
    }

    fun stopTransmit() {
        if (!_transmitting.value) return
        _transmitting.value = false
        mic.stop() // blocks until the capture thread exits, so END is always the last message
        remoteEndpointId?.let { send(it, byteArrayOf(Msg.TALK_END)) }
    }

    // ---------------------------------------------------------------- Internals

    private fun sendAudio(pcm: ByteArray) {
        val id = remoteEndpointId ?: return
        val out = ByteArray(pcm.size + 1)
        out[0] = Msg.AUDIO
        System.arraycopy(pcm, 0, out, 1, pcm.size)
        send(id, out)
    }

    private fun send(endpointId: String, bytes: ByteArray) {
        client.sendPayload(endpointId, Payload.fromBytes(bytes))
    }

    private fun resetAll() {
        stopTransmit()
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        player.stop()
        main.removeCallbacks(receivingTimeout)
        remoteEndpointId = null
        pendingEndpointName = null
        _remoteName.value = null
        _endpoints.value = emptyList()
        _receiving.value = false
        _transmitting.value = false
        _status.value = ConnStatus.Disconnected
        _role.value = Role.None
    }

    private fun fail(message: String, e: Exception) {
        _detail.value = "$message (${e.message ?: "unknown error"})"
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (remoteEndpointId != null) {
                client.rejectConnection(endpointId)
                return
            }
            pendingEndpointName = info.endpointName
            _status.value = ConnStatus.Connecting
            _detail.value = "Connecting to ${info.endpointName}…"
            // Auto-accept. For a hardened build, show info.authenticationDigits on both
            // phones and let users confirm they match before calling acceptConnection.
            client.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            when (result.status.statusCode) {
                ConnectionsStatusCodes.STATUS_OK -> {
                    remoteEndpointId = endpointId
                    client.stopAdvertising()
                    client.stopDiscovery()
                    _endpoints.value = emptyList()
                    _remoteName.value = pendingEndpointName
                    _status.value = ConnStatus.Connected
                    _detail.value = "Connected to ${pendingEndpointName ?: "peer"}. Hold the button to talk."
                    player.start()
                }
                ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED -> {
                    _status.value = ConnStatus.Disconnected
                    _detail.value = "Connection rejected."
                }
                else -> {
                    _status.value = ConnStatus.Disconnected
                    _detail.value = "Connection failed (code ${result.status.statusCode}). Try again."
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (endpointId != remoteEndpointId) return
            resetAll()
            _detail.value = "The other phone disconnected."
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val found = DiscoveredEndpoint(endpointId, info.endpointName)
            _endpoints.value = _endpoints.value.filter { it.id != endpointId } + found
        }

        override fun onEndpointLost(endpointId: String) {
            _endpoints.value = _endpoints.value.filter { it.id != endpointId }
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            if (bytes.isEmpty()) return
            when (bytes[0]) {
                Msg.AUDIO -> {
                    _receiving.value = true
                    main.removeCallbacks(receivingTimeout)
                    main.postDelayed(receivingTimeout, 600)
                    player.enqueue(bytes.copyOfRange(1, bytes.size))
                }
                Msg.TALK_START -> _receiving.value = true
                Msg.TALK_END -> {
                    main.removeCallbacks(receivingTimeout)
                    _receiving.value = false
                    player.endOfTransmission()
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }
}
