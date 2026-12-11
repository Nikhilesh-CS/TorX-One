package com.torxone.app.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.torxone.app.agent.DeliveryStatus

@Composable
internal fun ChatDeliveryStatusIcon(status: DeliveryStatus, metadata: Color, accent: Color, error: Color) {
    val presentation = DeliveryPresentation.from(status)
    val icon = if (presentation.read) Icons.Default.Visibility else when (presentation.glyph) {
        DeliveryGlyph.WAITING -> Icons.Default.Schedule
        DeliveryGlyph.SENT -> Icons.Default.Done
        DeliveryGlyph.RECEIVED -> Icons.Default.DoneAll
        DeliveryGlyph.ERROR -> Icons.Default.ErrorOutline
        DeliveryGlyph.EXPIRED -> Icons.Default.TimerOff
    }
    Icon(icon, contentDescription = presentation.label, modifier = Modifier.size(14.dp),
        tint = when {
            presentation.read -> accent
            presentation.glyph == DeliveryGlyph.ERROR -> error
            else -> metadata
        })
}
