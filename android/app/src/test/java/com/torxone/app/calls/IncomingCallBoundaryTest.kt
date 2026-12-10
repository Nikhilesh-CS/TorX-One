package com.torxone.app.calls

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Source contract checks for component and notification wiring, without an Android runtime. */
class IncomingCallBoundaryTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val sources = main.resolve("java/com/torxone/app")

    @Test
    fun `exported launcher only navigates and the answer entry is private`() {
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(main.resolve("AndroidManifest.xml"))
        val android = "http://schemas.android.com/apk/res/android"
        val activities = manifest.getElementsByTagName("activity")
        val byName = (0 until activities.length).map { activities.item(it) as Element }
            .associateBy { it.getAttributeNS(android, "name") }
        val answer = byName[".calls.IncomingCallAnswerActivity"]
        assertNotNull(answer)
        assertTrue(answer!!.getAttributeNS(android, "exported") == "false")
        assertTrue(answer.getElementsByTagName("intent-filter").length == 0)

        val handler = sources.resolve("MainActivity.kt").readText()
            .substringAfter("LaunchedEffect(currentIntent)").substringBefore("AppLockOverlay")
        assertTrue(handler.contains("navigate_to"))
        assertFalse(handler.contains("acceptCall("))
        assertFalse(handler.contains("ACTION_ANSWER_CALL"))
    }

    @Test
    fun `notification answer is explicit and dismissal uses the same call tag`() {
        val notifications = sources.resolve("calls/CallNotificationManager.kt").readText()
        assertTrue(notifications.contains("IncomingCallAnswerActivity.intent(context, callId)"))
        assertTrue(notifications.contains("nm.notify(callId, INCOMING_NOTIFICATION_ID, notification)"))
        assertTrue(notifications.contains("nm.cancel(callId, INCOMING_NOTIFICATION_ID)"))
        val receiver = sources.resolve("calls/CallActionReceiver.kt").readText()
        assertFalse(receiver.contains("cancelIncomingNotification"))
        assertFalse(receiver.contains("cancelAll"))
        val coordinator = sources.resolve("calls/CallCoordinator.kt").readText()
            .substringAfter("override fun onCreateAnswer").substringBefore("override fun onRemoteAnswer")
        assertTrue(coordinator.indexOf("if (!prepareMedia(session))") in 0 until
            coordinator.indexOf("cancelIncomingNotification(session.callId)"))
    }
}
