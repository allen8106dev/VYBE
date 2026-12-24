package com.allen.vybe

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@Composable
internal fun BoxScope.AssistantOverlay(cancel: () -> Unit) {
    val frame by AssistantSession.state.collectAsStateWithLifecycle()
    val phase = frame.phase
    if (phase in setOf(AssistantPhase.READY, AssistantPhase.OFF, AssistantPhase.STARTING)) return
    val active = phase in setOf(AssistantPhase.LISTENING, AssistantPhase.TRANSCRIBING,
        AssistantPhase.RESOLVING, AssistantPhase.EXECUTING, AssistantPhase.UNDERSTANDING, AssistantPhase.ASKING)
    var visible by remember(frame.id, phase, frame.text) { mutableStateOf(true) }
    LaunchedEffect(frame.id, phase, frame.text) {
        if (phase != AssistantPhase.LISTENING) {
            delay(if (active) 15000L else 3100L)
            visible = false
        }
    }
    if (!visible) return
    val tint = MaterialTheme.colorScheme.primary
    Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(14.dp).widthIn(max=500.dp)
        .fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape=RoundedCornerShape(22.dp), tonalElevation=6.dp, shadowElevation=5.dp) {
        Row(Modifier.padding(horizontal=16.dp, vertical=10.dp), verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            if (phase == AssistantPhase.LISTENING) {
                val power = frame.level
                Canvas(Modifier.size(34.dp, 30.dp)) {
                    for (i in 0..6) {
                        val x = (i + .5f) * size.width / 7
                        val h = size.height * (.09f + power * (.14f + .08f * ((i * 3) % 4)))
                        drawLine(tint, Offset(x,center.y-h),Offset(x,center.y+h),3.dp.toPx(),StrokeCap.Round)
                    }
                }
            } else if (active) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth=2.dp)
            Column(Modifier.weight(1f)) {
                Text(when (phase) {
                    AssistantPhase.LISTENING -> "Listening"
                    AssistantPhase.RESOLVING -> "Finding music"
                    AssistantPhase.ASKING -> "Your choice"
                    AssistantPhase.ERROR -> "Try again"
                    else -> "Hey Music"
                }, style=MaterialTheme.typography.labelMedium, color=tint)
                if (frame.text.isNotEmpty() && frame.text != "Listening") Text(frame.text,
                    style=MaterialTheme.typography.bodyMedium, maxLines=3, overflow=TextOverflow.Ellipsis)
            }
            if (active) TextButton(onClick=cancel) { Text("Cancel") }
        }
    }
}
