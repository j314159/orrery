package ai.joshmiller.orrery.presentation

import ai.joshmiller.orrery.astronomy.BodyTonight
import ai.joshmiller.orrery.astronomy.TonightCalculator
import ai.joshmiller.orrery.astronomy.TonightReport
import ai.joshmiller.orrery.astronomy.CelestialBody
import ai.joshmiller.orrery.presentation.theme.SkyBackground
import ai.joshmiller.orrery.settings.DisplaySettings
import ai.joshmiller.orrery.settings.PlanetStyle
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.SwipeToDismissBox
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val MutedText = Color(0xFF888899)
private val BodyText = Color(0xFFAAAAAA)
private val Gold = Color(0xFFFFD700)

/**
 * Rise / highest point / set for the Sun, Moon and the planets worth seeing,
 * as of [referenceMs] (now plus any crown offset, so it matches the sky map).
 */
@Composable
fun TonightScreen(
    latitude: Double,
    longitude: Double,
    elevation: Double,
    referenceMs: Long,
    isScrubbed: Boolean,
    displaySettings: DisplaySettings,
    onDismiss: () -> Unit
) {
    // System back (button / back gesture) returns to the map instead of
    // finishing the activity; SwipeToDismissBox handles the swipe-right.
    BackHandler(onBack = onDismiss)

    val report by produceState<TonightReport?>(null, latitude, longitude, referenceMs, displaySettings.visibleBodies) {
        value = withContext(Dispatchers.Default) {
            TonightCalculator().calculate(
                latitude, longitude, elevation, referenceMs, displaySettings.visibleBodies
            )
        }
    }

    SwipeToDismissBox(onDismissed = onDismiss) { isBackground ->
        if (isBackground) {
            Box(Modifier.fillMaxSize().background(SkyBackground))
        } else {
            TonightList(report, referenceMs, isScrubbed, displaySettings, onDismiss)
        }
    }
}

@Composable
private fun TonightList(
    report: TonightReport?,
    referenceMs: Long,
    isScrubbed: Boolean,
    displaySettings: DisplaySettings,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val is24h = remember { DateFormat.is24HourFormat(context) }
    val zone = remember { ZoneId.systemDefault() }
    val timeFormat = remember(is24h) {
        DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm a", Locale.getDefault())
    }
    val asOfFormat = remember(is24h) {
        DateTimeFormatter.ofPattern(if (is24h) "EEE H:mm" else "EEE h:mm a", Locale.getDefault())
    }

    val listState = rememberScalingLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    ScalingLazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(SkyBackground)
            // Same rotary wiring as SettingsScreen: the crown scrolls the list.
            .onRotaryScrollEvent { event ->
                coroutineScope.launch {
                    listState.scrollBy(event.verticalScrollPixels)
                }
                true
            }
            .focusRequester(focusRequester)
            .focusable(),
        // We drive rotary ourselves (above), so turn off the built-in handler.
        rotaryScrollableBehavior = null,
        autoCentering = null,
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 28.dp, bottom = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Tonight",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isScrubbed) {
                    Text(
                        text = "As of " + asOfFormat.format(Instant.ofEpochMilli(referenceMs).atZone(zone)),
                        fontSize = 11.sp,
                        color = Color(0xDDFFD700),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        val entries = report?.entries
        if (entries == null) {
            item {
                Text("Computing…", fontSize = 12.sp, color = MutedText)
            }
        } else {
            items(entries) { entry ->
                BodyRow(
                    entry = entry,
                    describe = { describeEvents(entry, referenceMs, zone, timeFormat) },
                    planetStyle = displaySettings.planetStyle
                )
            }
            if (entries.none { it.body != CelestialBody.SUN && it.body != CelestialBody.MOON }) {
                item {
                    Text(
                        text = if (report.darkWindowStartMs == null) "No dark sky tonight"
                        else "No planets in a dark sky tonight",
                        fontSize = 11.sp,
                        color = MutedText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            Text(
                text = "Done",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF4A90D9),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDismiss() }
                    .padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun BodyRow(
    entry: BodyTonight,
    describe: () -> AnnotatedString,
    planetStyle: PlanetStyle
) {
    val body = entry.body
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (planetStyle == PlanetStyle.SYMBOLS ||
                body == CelestialBody.SUN || body == CelestialBody.MOON
            ) {
                Text(text = body.symbol, fontSize = 14.sp, color = body.displayColor)
            } else {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(body.displayColor, CircleShape)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = body.displayName,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White
            )
            if (entry.upNow) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "up now",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    color = Gold,
                    modifier = Modifier
                        .background(Color(0x26FFD700), RoundedCornerShape(6.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }
        Spacer(Modifier.height(1.dp))
        Text(text = describe(), fontSize = 11.sp, color = BodyText, lineHeight = 14.sp)
    }
}

/**
 * "rises 9:42 PM · high 3:10 AM (62°) · sets 9:55 AM", events in time order,
 * with a muted "tomorrow" after any event on a later calendar day.
 */
private fun describeEvents(
    entry: BodyTonight,
    referenceMs: Long,
    zone: ZoneId,
    timeFormat: DateTimeFormatter
): AnnotatedString {
    val refDate = Instant.ofEpochMilli(referenceMs).atZone(zone).toLocalDate()
    val events = buildList {
        entry.riseMs?.let { add(it to "rises") }
        entry.transitMs?.let { ms ->
            if ((entry.transitAltitude ?: -1.0) > 0.0) {
                add(ms to "high")
            }
        }
        entry.setMs?.let { add(it to "sets") }
    }.sortedBy { it.first }

    return buildAnnotatedString {
        var first = true
        fun separator() {
            if (!first) append(" · ")
            first = false
        }
        when (entry.status) {
            BodyTonight.Status.UP_ALL_DAY -> {
                separator()
                append(if (entry.body == CelestialBody.SUN) "up all day" else "up all day and night")
            }
            BodyTonight.Status.DOES_NOT_RISE -> {
                separator()
                append("doesn’t rise today")
            }
            BodyTonight.Status.NORMAL -> Unit
        }
        for ((ms, verb) in events) {
            separator()
            val local = Instant.ofEpochMilli(ms).atZone(zone)
            // Non-breaking spaces keep each event on one line; wraps happen at " · "
            append("$verb ${timeFormat.format(local)}".replace(' ', '\u00A0'))
            if (verb == "high") {
                append("\u00A0(${entry.transitAltitude!!.toInt()}°)")
            }
            val days = ChronoUnit.DAYS.between(refDate, local.toLocalDate())
            if (days >= 1) {
                withStyle(SpanStyle(color = MutedText, fontSize = 9.sp)) {
                    append("\u00A0" + if (days == 1L) "tomorrow" else local.format(DateTimeFormatter.ofPattern("EEE")))
                }
            }
        }
    }
}
