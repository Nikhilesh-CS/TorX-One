package com.torxone.app.transport.nearby

import android.util.Log
import com.google.android.gms.nearby.connection.*

/**
 * Adapter interface decoupling Google Play Services Nearby Connections Client.
 * Enables production GmsNearbyConnectionsAdapter and in-memory simulated test adapters.
 */
interface NearbyConnectionsAdapter {
    fun startAdvertising(endpointName: String, serviceId: String, callback: ConnectionLifecycleCallback): Boolean
    fun startDiscovery(serviceId: String, callback: EndpointDiscoveryCallback): Boolean
    fun startAdvertising(endpointName: String, serviceId: String, callback: ConnectionLifecycleCallback, onResult: (Boolean) -> Unit) {
        onResult(startAdvertising(endpointName, serviceId, callback))
    }
    fun startDiscovery(serviceId: String, callback: EndpointDiscoveryCallback, onResult: (Boolean) -> Unit) {
        onResult(startDiscovery(serviceId, callback))
    }
    fun stopAdvertising()
    fun stopDiscovery()
    fun stopAllEndpoints()
    fun requestConnection(endpointName: String, endpointId: String, callback: ConnectionLifecycleCallback): Boolean
    fun acceptConnection(endpointId: String, callback: PayloadCallback): Boolean
    fun rejectConnection(endpointId: String): Boolean
    fun disconnectFromEndpoint(endpointId: String)
    fun sendPayload(endpointId: String, payload: Payload, onFailure: (Exception) -> Unit)
}

class GmsNearbyConnectionsAdapter(
    private val client: ConnectionsClient
) : NearbyConnectionsAdapter {

    companion object {
        private const val TAG = "GmsNearbyAdapter"
        private val STRATEGY = Strategy.P2P_CLUSTER
    }

    override fun startAdvertising(endpointName: String, serviceId: String, callback: ConnectionLifecycleCallback): Boolean {
        startAdvertising(endpointName, serviceId, callback) {}
        return true
    }

    override fun startDiscovery(serviceId: String, callback: EndpointDiscoveryCallback): Boolean {
        startDiscovery(serviceId, callback) {}
        return true
    }

    override fun startAdvertising(
        endpointName: String,
        serviceId: String,
        callback: ConnectionLifecycleCallback,
        onResult: (Boolean) -> Unit
    ) {
        val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        client.startAdvertising(endpointName, serviceId, callback, options)
            .addOnSuccessListener { onResult(true) }
            .addOnFailureListener {
                Log.e(TAG, "startAdvertising failed")
                onResult(false)
            }
    }

    override fun startDiscovery(
        serviceId: String,
        callback: EndpointDiscoveryCallback,
        onResult: (Boolean) -> Unit
    ) {
        val options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        client.startDiscovery(serviceId, callback, options)
            .addOnSuccessListener { onResult(true) }
            .addOnFailureListener {
                Log.e(TAG, "startDiscovery failed")
                onResult(false)
            }
    }

    override fun stopAdvertising() {
        client.stopAdvertising()
    }

    override fun stopDiscovery() {
        client.stopDiscovery()
    }

    override fun stopAllEndpoints() {
        client.stopAllEndpoints()
    }

    override fun requestConnection(endpointName: String, endpointId: String, callback: ConnectionLifecycleCallback): Boolean {
        client.requestConnection(endpointName, endpointId, callback)
            .addOnFailureListener { e -> Log.e(TAG, "requestConnection failed") }
        return true
    }

    override fun acceptConnection(endpointId: String, callback: PayloadCallback): Boolean {
        client.acceptConnection(endpointId, callback)
            .addOnFailureListener { e -> Log.e(TAG, "acceptConnection failed") }
        return true
    }

    override fun rejectConnection(endpointId: String): Boolean {
        client.rejectConnection(endpointId)
            .addOnFailureListener { e -> Log.e(TAG, "rejectConnection failed") }
        return true
    }

    override fun disconnectFromEndpoint(endpointId: String) {
        client.disconnectFromEndpoint(endpointId)
    }

    override fun sendPayload(endpointId: String, payload: Payload, onFailure: (Exception) -> Unit) {
        client.sendPayload(endpointId, payload)
            .addOnFailureListener(onFailure)
    }
}
