package com.smartgauge.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.util.UUID

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var webView: WebView
    private var bluetoothGatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var locationManager: LocationManager? = null

    companion object {
        val SVC_UUID: UUID = UUID.fromString("7a1c0001-5b8e-4f6a-9a53-3c6f2b1d0e01")
        val RX_UUID: UUID = UUID.fromString("7a1c0002-5b8e-4f6a-9a53-3c6f2b1d0e01")
        val TX_UUID: UUID = UUID.fromString("7a1c0003-5b8e-4f6a-9a53-3c6f2b1d0e01")
        const val REQ_PERMS = 1001
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        requestAppPermissions()
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQ_PERMS)
    }

    inner class AndroidBridge {
        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun scanAndConnect() {
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            val scanner = adapter?.bluetoothLeScanner ?: return
            scanner.startScan(object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val name = result.device.name ?: return
                    if (name.contains("SmartGauge", ignoreCase = true)) {
                        scanner.stopScan(this)
                        connectToDevice(result.device)
                    }
                }
            })
        }

        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun disconnect() {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
            bluetoothGatt = null
            rxCharacteristic = null
            notifyJs("onBleState(false, 'Disconnected')")
        }

        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun sendPacketHex(hex: String) {
            val ch = rxCharacteristic ?: return
            val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            ch.value = bytes
            bluetoothGatt?.writeCharacteristic(ch)
        }

        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun startGps() {
            runOnUiThread {
                locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                if (ActivityCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 1f, this@MainActivity)
                }
            }
        }

        @JavascriptInterface
        fun stopGps() {
            runOnUiThread {
                locationManager?.removeUpdates(this@MainActivity)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        bluetoothGatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.discoverServices()
                    notifyJs("onBleState(true, '${device.name ?: "SmartGauge"}')")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    notifyJs("onBleState(false, 'Disconnected')")
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val svc = gatt.getService(SVC_UUID)
                rxCharacteristic = svc?.getCharacteristic(RX_UUID)
                val tx = svc?.getCharacteristic(TX_UUID)
                if (tx != null) {
                    gatt.setCharacteristicNotification(tx, true)
                    val cccd = tx.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                    if (cccd != null) {
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(cccd)
                    }
                }
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                val data = characteristic.value ?: return
                val hex = data.joinToString("") { "%02x".format(it) }
                notifyJs("onBleData('$hex')")
            }
        })
    }

    override fun onLocationChanged(location: Location) {
        val speedKmh = location.speed * 3.6f
        val heading = location.bearing
        val acc = location.accuracy
        notifyJs("onGpsUpdate(${location.latitude}, ${location.longitude}, $speedKmh, $heading, $acc)")
    }

    private fun notifyJs(js: String) {
        runOnUiThread {
            webView.evaluateJavascript(js, null)
        }
    }
}
