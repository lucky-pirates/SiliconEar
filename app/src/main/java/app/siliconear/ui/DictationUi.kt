package app.siliconear.ui

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.siliconear.R

/** The silence countdown appears only after this much silence, so it doesn't flicker between words. */
private const val SHOW_AFTER_MS = 400L

/**
 * How much silence is left until listening ends (1 → 0), or null while speaking or not listening.
 * [lastSpeechAt] is the elapsedRealtime of the last speech frame (onRms above [app.siliconear.speech.Recognition.SPEECH_RMS_DB]).
 */
@Composable
fun rememberSilenceCountdown(listening: Boolean, heard: Boolean, lastSpeechAt: Long, silenceMs: Long): Float? {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(listening, heard) {
        while (listening && heard) withFrameMillis { now = SystemClock.elapsedRealtime() }
    }
    if (!listening || !heard) return null
    val quiet = now - lastSpeechAt
    if (quiet < SHOW_AFTER_MS || silenceMs <= SHOW_AFTER_MS) return null
    return (1f - (quiet - SHOW_AFTER_MS).toFloat() / (silenceMs - SHOW_AFTER_MS)).coerceIn(0f, 1f)
}

/**
 * Microphone button: pulses with the level [level] (0..1); during silence a countdown [countdown] runs
 * around it (the arc shrinks until listening ends; null = hidden). [stop] shows a stop sign instead of the
 * microphone (silence doesn't end recording, the button does).
 */
@Composable
fun MicButton(active: Boolean, level: Float, countdown: Float?, onClick: () -> Unit, size: Dp = 112.dp, stop: Boolean = false) {
    val pulse by animateFloatAsState(if (active) 1f + level * 0.45f else 1f, spring(stiffness = 400f), label = "pulz")
    val ring by animateFloatAsState(if (countdown != null) 1f else 0f, tween(180), label = "countdown")
    val arcColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val unit = size / 112f
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(unit * 100f)) {
            if (ring <= 0f) return@Canvas
            val stroke = 4.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(trackColor.copy(alpha = trackColor.alpha * ring), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(arcColor.copy(alpha = ring), -90f, 360f * (countdown ?: 0f), false, Offset(inset, inset), arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Box(
            Modifier.size(unit * 76f).scale(pulse).background(
                MaterialTheme.colorScheme.primary.copy(alpha = if (active) 0.25f else 0.12f), CircleShape,
            ),
        )
        Box(
            Modifier.size(unit * 64f)
                .clip(CircleShape)
                .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            // Without the silence ending only the button ends recording: it shows a stop sign.
            Icon(
                painterResource(if (stop) R.drawable.ic_stop else R.drawable.ic_mic),
                contentDescription = androidx.compose.ui.res.stringResource(if (stop) R.string.dict_stop_recording else R.string.sec_microphone),
                tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(unit * 30f),
            )
        }
    }
}

/**
 * Choice of the spoken and output language (translation) as two rows of chips. Offers only what the model
 * can do (Canary: translation from English into all languages and from all into English).
 */
@Composable
fun LanguageChips(
    model: app.siliconear.model.ModelManifest,
    source: String,
    target: String,
    onPick: (source: String, target: String) -> Unit,
) {
    val sources = model.sourceChoices().let { all -> if (source in all) listOf(source) + (all - source) else all }
    androidx.compose.foundation.layout.Row(
        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        for (code in sources) androidx.compose.material3.FilterChip(
            selected = code == source,
            onClick = { onPick(code, if (model.supports(code, target)) target else code) },
            label = { androidx.compose.material3.Text(app.siliconear.model.Languages.name(code)) },
        )
    }
    val targets = model.targets(source)
    if (targets.size > 1) androidx.compose.foundation.layout.Row(
        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(top = 4.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        for (code in targets) androidx.compose.material3.FilterChip(
            selected = code == target,
            onClick = { onPick(source, code) },
            label = {
                androidx.compose.material3.Text(
                    if (code == source) androidx.compose.ui.res.stringResource(R.string.lang_no_translation)
                    else androidx.compose.ui.res.stringResource(R.string.lang_translate_to, app.siliconear.model.Languages.name(code)),
                )
            },
        )
    }
}

/**
 * Keeps the screen on while [on] (recording or transcribing). If the screen went off by its timeout, the
 * dictation window would disappear and Android would take the microphone away, ending a long dictation.
 * Works for any window the composition is in, the keyboard's included.
 */
@Composable
fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Recording time ("0:42"), from [startedAt] (elapsedRealtime, null = not recording yet) until [endedAt]
 * (null = still recording; the time runs in the accent colour).
 */
@Composable
fun ElapsedTime(startedAt: Long?, endedAt: Long?) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAt, endedAt) {
        while (startedAt != null && endedAt == null) {
            now = SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(250)
        }
    }
    val ms = if (startedAt == null) 0L else ((endedAt ?: now) - startedAt).coerceAtLeast(0L)
    val time = formatElapsed(ms)
    val label = androidx.compose.ui.res.stringResource(R.string.dict_elapsed)
    androidx.compose.material3.Text(
        time,
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
        color = if (startedAt != null && endedAt == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { contentDescription = "$label $time" },
    )
}

/**
 * Whether silence ends the dictation, as an icon: a stopwatch with a marked span (like the countdown ring) on a tonal background when on, crossed out
 * when off (then only the stop button ends recording).
 */
@Composable
fun AutoStopToggle(on: Boolean, onToggle: (Boolean) -> Unit, size: Dp = 48.dp) {
    androidx.compose.material3.FilledTonalIconToggleButton(
        checked = on, onCheckedChange = onToggle, modifier = Modifier.size(size),
    ) {
        Icon(
            painterResource(if (on) R.drawable.ic_stopwatch else R.drawable.ic_stopwatch_off),
            contentDescription = androidx.compose.ui.res.stringResource(R.string.dict_auto_stop),
            modifier = Modifier.size(size * 0.5f),
        )
    }
}

/** 0:07, 12:34, 1:02:03 */
fun formatElapsed(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

