package com.droiddesk.android

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.SurfaceView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.graphics.PixelFormat
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.droiddesk.android.service.DeXService
import com.droiddesk.android.stream.AudioRoute
import com.droiddesk.android.stream.ScreenRoute
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {
    private lateinit var selectionLayout: LinearLayout
    private lateinit var idleLayout: LinearLayout
    private lateinit var activeLayout: LinearLayout
    private lateinit var errorLayout: View
    private lateinit var errorText: TextView
    private lateinit var instructionTitle: TextView
    private lateinit var instructionText: TextView
    private lateinit var ipTextPlaceholder: TextView
    private lateinit var ipText: TextView
    private lateinit var activePortsText: TextView
    private lateinit var resolutionSpinner: Spinner
    private lateinit var audioSpinner: Spinner
    private lateinit var privacyOverlay: View
    private lateinit var blankSurfaceView: SurfaceView
    private lateinit var screenHideButton: FloatingActionButton

    private var selectedMode: String? = null
    private var selectedWidth = 1280
    private var selectedHeight = 720
    private var selectedScreenRoute = ScreenRoute.DUPLICATE
    private var selectedAudioRoute = AudioRoute.BOTH
    private var localDisplayHidden = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateUI()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        selectionLayout = findViewById(R.id.selectionLayout)
        idleLayout = findViewById(R.id.idleLayout)
        activeLayout = findViewById(R.id.activeLayout)
        errorLayout = findViewById(R.id.errorLayout)
        errorText = findViewById(R.id.errorText)
        instructionTitle = findViewById(R.id.instructionTitle)
        instructionText = findViewById(R.id.instructionText)
        ipTextPlaceholder = findViewById(R.id.ipTextPlaceholder)
        ipText = findViewById(R.id.ipText)
        activePortsText = findViewById(R.id.activePortsText)
        privacyOverlay = findViewById(R.id.privacyOverlay)
        
        blankSurfaceView = findViewById(R.id.blankSurfaceView)
        blankSurfaceView.setZOrderOnTop(true)
        blankSurfaceView.holder.setFormat(PixelFormat.OPAQUE)
        
        screenHideButton = findViewById(R.id.screenHideButton)
        screenHideButton.setOnClickListener {
            localDisplayHidden = !localDisplayHidden
            updateLocalVisibility()
        }

        resolutionSpinner = findViewById(R.id.resolutionSpinner)
        setupSpinner(resolutionSpinner, R.array.resolution_options) { position ->
            when (position) {
                0 -> selectResolution(1280, 720)
                1 -> selectResolution(1920, 1080)
                2 -> selectResolution(2560, 1440)
                3 -> selectResolution(3840, 2160)
            }
        }

        audioSpinner = findViewById(R.id.audioSpinner)
        setupSpinner(audioSpinner, R.array.audio_route_options) { position ->
            selectedAudioRoute = when (position) {
                0 -> AudioRoute.MOBILE_ONLY
                1 -> AudioRoute.PC_ONLY
                else -> AudioRoute.BOTH
            }
        }
        audioSpinner.setSelection(2)

        findViewById<Button>(R.id.usbOptionButton).setOnClickListener {
            selectedMode = "USB"
            updateUI()
        }
        findViewById<Button>(R.id.wifiOptionButton).setOnClickListener {
            selectedMode = "WIFI"
            updateUI()
        }
        findViewById<Button>(R.id.startButton).setOnClickListener {
            checkPermissionsAndStart()
        }
        findViewById<Button>(R.id.stopButton).setOnClickListener {
            stopStreaming()
        }
        findViewById<Button>(R.id.forceStopButton).setOnClickListener {
            stopStreaming()
        }
        findViewById<Button>(R.id.backButton).setOnClickListener {
            selectedMode = null
            updateUI()
        }

        updateUI()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(DeXService.ACTION_STATE_CHANGED)
            addAction(DeXService.ACTION_ROUTING_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stateReceiver, filter)
        }
        updateUI()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(stateReceiver) } catch (_: Exception) {}
    }

    private fun updateUI() {
        val isActive = DeXService.active
        val error = DeXService.startError

        if (error != null) {
            errorLayout.visibility = View.VISIBLE
            errorText.text = error
            findViewById<View>(R.id.forceStopButton).visibility = View.VISIBLE
        } else {
            errorLayout.visibility = View.GONE
            findViewById<View>(R.id.forceStopButton).visibility = View.GONE
        }

        selectionLayout.visibility = View.GONE
        idleLayout.visibility = View.GONE
        activeLayout.visibility = View.GONE

        when {
            isActive -> {
                activeLayout.visibility = View.VISIBLE
                ipText.text = getWifiIp()
                activePortsText.text = "Ports: ${DeXService.activeVideoPort} / ${DeXService.activeInputPort}"
            }
            selectedMode != null -> {
                idleLayout.visibility = View.VISIBLE
                setupInstructions(selectedMode!!)
            }
            else -> {
                selectionLayout.visibility = View.VISIBLE
            }
        }
        
        if (!isActive) localDisplayHidden = false
        screenHideButton.visibility = if (isActive) View.VISIBLE else View.GONE
        updateLocalVisibility()
    }

    private fun updateLocalVisibility() {
        val hide = localDisplayHidden && DeXService.active
        privacyOverlay.visibility = if (hide) View.VISIBLE else View.GONE
        blankSurfaceView.visibility = if (hide) View.VISIBLE else View.GONE
        screenHideButton.setImageResource(
            if (hide) android.R.drawable.ic_menu_close_clear_cancel 
            else android.R.drawable.ic_menu_view
        )
    }

    private fun setupSpinner(spinner: Spinner, arrayRes: Int, onSelect: (Int) -> Unit) {
        val adapter = ArrayAdapter.createFromResource(this, arrayRes, android.R.layout.simple_spinner_item)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onSelect(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupInstructions(mode: String) {
        if (mode == "USB") {
            instructionTitle.text = "USB Connection"
            instructionText.text = "1. Connect phone to PC via USB\n2. Enable USB Tethering in phone settings\n3. Press Start Streaming below"
            ipTextPlaceholder.visibility = View.GONE
        } else {
            instructionTitle.text = "Wi-Fi Connection"
            instructionText.text = "Make sure phone and PC are on the same Wi-Fi network.\nYour IP address will appear after starting."
            ipTextPlaceholder.visibility = View.GONE
        }
    }

    private fun getWifiIp(): String {
        try {
            val allIfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return "No network"
            for (iface in allIfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (!ip.contains(':')) {
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip
                    }
                }
            }
        } catch (e: Exception) {}
        return "Check Connection"
    }

    private fun checkPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
                return
            }
        }
        requestProjection()
    }

    private fun requestProjection() {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), 1001)
    }

    private fun stopStreaming() {
        startService(Intent(this, DeXService::class.java).apply { action = DeXService.ACTION_STOP })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == Activity.RESULT_OK && data != null) {
            DeXService.start(this, resultCode, data, 7110, 7111, 7112, selectedWidth, selectedHeight, ScreenRoute.DUPLICATE, selectedAudioRoute)
        }
    }

    private fun selectResolution(width: Int, height: Int) {
        selectedWidth = width
        selectedHeight = height
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
