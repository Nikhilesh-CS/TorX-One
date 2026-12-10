package com.torxone.app.calls

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.torxone.app.MainActivity
import com.torxone.app.TorXOneApplication
import com.torxone.app.ui.permissions.PermissionHelper

/** Receives the Answer capability held by the immutable call notification PendingIntent. */
class IncomingCallAnswerActivity : ComponentActivity() {
    private var permissionRequested = false
    private var permissionResultReceived = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionResultReceived = true
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                handleAnswer()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean("permissionRequested") ?: false
        permissionResultReceived = savedInstanceState?.getBoolean("permissionResultReceived") ?: false
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!isFinishing) handleAnswer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionRequested", permissionRequested)
        outState.putBoolean("permissionResultReceived", permissionResultReceived)
        super.onSaveInstanceState(outState)
    }

    private fun handleAnswer() {
        if (isFinishing) return
        val manager = (application as TorXOneApplication).callManager
        val callId = intent.data?.lastPathSegment
        val session = manager.activeCall.value
        if (callId == null || session == null || session.callId != callId || session.state != CallState.INCOMING_RINGING) {
            finish()
            return
        }
        val missing = buildList {
            if (!PermissionHelper.isRecordAudioGranted(this@IncomingCallAnswerActivity)) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (session.type == CallType.VIDEO &&
                !PermissionHelper.isCameraGranted(this@IncomingCallAnswerActivity)
            ) {
                add(Manifest.permission.CAMERA)
            }
        }
        if (missing.isNotEmpty()) {
            if (permissionResultReceived) {
                Toast.makeText(this, "Required call permissions were not granted.", Toast.LENGTH_LONG).show()
                finish()
            } else if (!permissionRequested) {
                permissionRequested = true
                permissionLauncher.launch(missing.toTypedArray())
            }
            return
        }
        if (manager.acceptCall(callId)) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("navigate_to", "active_call"))
        }
        finish()
    }

    companion object {
        fun intent(context: Context, callId: String): Intent =
            Intent(context, IncomingCallAnswerActivity::class.java).setData(
                Uri.Builder().scheme("torxone-call").authority("answer").appendPath(callId).build()
            )
    }
}
