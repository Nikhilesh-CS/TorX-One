package com.torxone.app.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal sealed interface UpdateInstallStatus {
    data object Idle : UpdateInstallStatus
    data object Staging : UpdateInstallStatus
    data object Waiting : UpdateInstallStatus
    data class ConfirmationShown(val sessionId: Int) : UpdateInstallStatus
    data class Confirm(val sessionId: Int, val intent: Intent) : UpdateInstallStatus
    data class Finished(val message: String) : UpdateInstallStatus
}

internal object UpdateInstallSession {
    private const val CALLBACK_ACTION = "com.torxone.app.updates.INSTALL_STATUS"
    private const val SESSION_ID = "id"
    private const val SESSION_TOKEN = "token"
    private val current = MutableStateFlow<UpdateInstallStatus>(UpdateInstallStatus.Idle)
    val status = current.asStateFlow()

    private fun preferences(context: Context) =
        context.getSharedPreferences("update_install_session", Context.MODE_PRIVATE)

    suspend fun commit(context: Context, file: File, release: UpdateRelease) {
        val previous = current.value
        if (previous != UpdateInstallStatus.Idle && previous !is UpdateInstallStatus.Finished) return
        if (!current.compareAndSet(previous, UpdateInstallStatus.Staging)) return
        try {
            withContext(Dispatchers.IO) {
                val installer = context.packageManager.packageInstaller
                val prefs = preferences(context)
                val oldSession = prefs.getInt(SESSION_ID, -1)
                if (oldSession >= 0) {
                    if (installer.getSessionInfo(oldSession)?.isActive == true) {
                        error("Previous update session is still active")
                    }
                    runCatching { installer.abandonSession(oldSession) }
                }

                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(context.packageName)
                params.setSize(release.size)
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
                val id = installer.createSession(params)
                val token = UUID.randomUUID().toString()
                var submitted = false
                try {
                    installer.openSession(id).use { session ->
                        session.openWrite("base.apk", 0, release.size).use { output ->
                            val operation = coroutineContext
                            file.inputStream().use { input ->
                                val verified = stageVerifiedBytes(input, output, release.size, release.sha256) {
                                    operation.ensureActive()
                                }
                                if (!verified) throw UpdateFailure("Update verification failed while staging the APK.")
                            }
                            session.fsync(output)
                        }
                        coroutineContext.ensureActive()
                        check(prefs.edit().putInt(SESSION_ID, id).putString(SESSION_TOKEN, token).commit())
                        val callback = Intent(context, UpdateInstallResultReceiver::class.java)
                            .setAction(CALLBACK_ACTION)
                            .setData(Uri.Builder().scheme("torxone-update").authority("result")
                                .appendPath(token).build())
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val reporter = PendingIntent.getBroadcast(context, id, callback, flags)
                        current.value = UpdateInstallStatus.Waiting
                        session.commit(reporter.intentSender)
                        submitted = true
                    }
                } finally {
                    if (!submitted) {
                        if (prefs.getInt(SESSION_ID, -1) == id) prefs.edit().clear().apply()
                        runCatching { installer.abandonSession(id) }
                        current.compareAndSet(UpdateInstallStatus.Waiting, UpdateInstallStatus.Idle)
                    }
                }
            }
        } finally {
            current.compareAndSet(UpdateInstallStatus.Staging, UpdateInstallStatus.Idle)
        }
    }

    @Synchronized
    fun handleResult(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val prefs = preferences(context)
        val token = prefs.getString(SESSION_TOKEN, null)
        if (intent.action != CALLBACK_ACTION || id < 0 || id != prefs.getInt(SESSION_ID, -1) ||
            token == null || token != intent.data?.lastPathSegment
        ) return
        val result = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (result == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (current.value == UpdateInstallStatus.ConfirmationShown(id)) return
            // The platform supplies this Intent through the explicit session callback only.
            @Suppress("DEPRECATION")
            val confirmation = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            }
            if (confirmation != null) {
                current.value = UpdateInstallStatus.Confirm(id, confirmation)
            } else {
                cancel(context, id)
            }
            return
        }
        prefs.edit().clear().apply()
        current.value = UpdateInstallStatus.Finished(when (result) {
            PackageInstaller.STATUS_SUCCESS -> "Android installed the update."
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled. The verified update is still available."
            else -> "Android could not install the update. The verified update is still available."
        })
    }

    fun takeConfirmation(confirmation: UpdateInstallStatus.Confirm): Boolean =
        current.compareAndSet(confirmation, UpdateInstallStatus.ConfirmationShown(confirmation.sessionId))

    fun clearResult(result: UpdateInstallStatus.Finished) {
        current.compareAndSet(result, UpdateInstallStatus.Idle)
    }

    @Synchronized
    fun cancel(context: Context, id: Int) {
        val prefs = preferences(context)
        if (id != prefs.getInt(SESSION_ID, -1)) return
        prefs.edit().clear().apply()
        runCatching { context.packageManager.packageInstaller.abandonSession(id) }
        current.value = UpdateInstallStatus.Finished("Android couldn't open the installer. Please try again.")
    }
}

class UpdateInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UpdateInstallSession.handleResult(context, intent)
    }
}

/** Hash the bytes actually written to the private installer session. */
internal fun stageVerifiedBytes(
    input: InputStream,
    output: OutputStream,
    expectedSize: Long,
    sha256: String,
    checkActive: () -> Unit
): Boolean {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var remaining = expectedSize
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count > remaining) return false
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        remaining -= count
    }
    return remaining == 0L &&
        UpdatePolicy.hashMatches(sha256, digest.digest().joinToString("") { "%02x".format(it) })
}
