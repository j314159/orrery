package ai.joshmiller.orrery.presentation

import android.location.Location
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.wear.compose.material3.Text
import ai.joshmiller.orrery.astronomy.CelestialCalculator
import ai.joshmiller.orrery.location.LocationProvider
import ai.joshmiller.orrery.presentation.theme.OrreryTheme
import ai.joshmiller.orrery.presentation.theme.SkyBackground
import ai.joshmiller.orrery.settings.DisplaySettings
import ai.joshmiller.orrery.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2

/** Fraction of the screen height, at the bottom, where an upward drag opens Tonight. */
private const val TONIGHT_EDGE_FRACTION = 0.12f

sealed class OrreryState {
    data object Loading : OrreryState()
    data object NeedsPermission : OrreryState()
    data class Ready(
        val snapshot: CelestialCalculator.SkySnapshot
    ) : OrreryState()
    data class Error(val message: String) : OrreryState()
}

@Composable
fun OrreryApp(
    hasLocationPermission: Boolean,
    permissionPermanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit
) {
    OrreryTheme {
        var state by remember { mutableStateOf<OrreryState>(OrreryState.Loading) }
        val context = LocalContext.current
        val locationProvider = remember { LocationProvider(context) }
        val calculator = remember { CelestialCalculator() }
        val settingsRepository = remember { SettingsRepository(context) }

        // Display settings
        var displaySettings by remember { mutableStateOf(settingsRepository.load()) }
        var showSettings by remember { mutableStateOf(false) }

        // Tonight screen: opened by a pull-up from the bottom edge (or from Settings).
        // The reference time is frozen when it opens so it matches the map.
        var showTonight by remember { mutableStateOf(false) }
        var tonightReferenceMs by remember { mutableLongStateOf(0L) }
        var tonightScrubbed by remember { mutableStateOf(false) }
        var tonightHintSeen by remember { mutableStateOf(settingsRepository.tonightHintSeen) }
        // Hoisted so the fade-out survives the switch to the Tonight screen and back
        val tonightHintAlpha = remember { Animatable(if (tonightHintSeen) 0f else 1f) }

        // Rotation via circular drag, in degrees
        val rotationAnimatable = remember { Animatable(0f) }
        val rotationDegrees = rotationAnimatable.value

        // Time scrubbing via crown — offset in milliseconds from "now"
        var timeOffsetMs by remember { mutableLongStateOf(0L) }

        val focusRequester = remember { FocusRequester() }
        val coroutineScope = rememberCoroutineScope()
        val vibrator = remember { context.getSystemService(Vibrator::class.java) }
        val tickEffect = remember { VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK) }

        // Accumulate scroll pixels — each "click" threshold = 1 hour of time
        var scrollAccumulator by remember { mutableFloatStateOf(0f) }
        val pixelsPerHourClick = 15f  // scroll pixels to trigger one hour step
        val msPerHour = 3_600_000L

        // Cached location so we can recalculate when time changes
        var cachedLocation by remember { mutableStateOf<Location?>(null) }

        // Incremented each time the app resumes to trigger recalculation
        var refreshTrigger by remember { mutableIntStateOf(0) }

        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            refreshTrigger++
            // Reset time offset when app resumes — show current sky
            timeOffsetMs = 0L
        }

        // Initial location fetch
        LaunchedEffect(hasLocationPermission, refreshTrigger) {
            if (!hasLocationPermission) {
                state = OrreryState.NeedsPermission
                return@LaunchedEffect
            }

            // Keep showing the previous sky while refreshing — only show
            // the loading screen when there's nothing to display yet.
            if (state !is OrreryState.Ready) {
                state = OrreryState.Loading
            }

            val location = withContext(Dispatchers.IO) {
                locationProvider.getLocation()
            }

            if (location == null) {
                if (state !is OrreryState.Ready) {
                    state = OrreryState.Error("Could not determine location")
                }
                return@LaunchedEffect
            }

            cachedLocation = location

            val snapshot = withContext(Dispatchers.Default) {
                calculator.calculate(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    elevation = location.altitude
                )
            }

            state = OrreryState.Ready(snapshot = snapshot)
        }

        // Recalculate when time offset changes (debounced for fast scrolling)
        LaunchedEffect(timeOffsetMs) {
            val location = cachedLocation ?: return@LaunchedEffect

            // Short debounce — if the user is spinning the crown fast,
            // wait for them to pause before recalculating
            delay(100)

            val snapshot = withContext(Dispatchers.Default) {
                calculator.calculate(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    elevation = location.altitude,
                    timeMillis = System.currentTimeMillis() + timeOffsetMs
                )
            }

            state = OrreryState.Ready(snapshot = snapshot)
        }

        fun openTonight(): Boolean {
            if (cachedLocation == null) return false
            tonightReferenceMs = System.currentTimeMillis() + timeOffsetMs
            tonightScrubbed = timeOffsetMs != 0L
            showTonight = true
            return true
        }

        val tonightLocation = cachedLocation
        if (showTonight && tonightLocation != null) {
            TonightScreen(
                latitude = tonightLocation.latitude,
                longitude = tonightLocation.longitude,
                elevation = tonightLocation.altitude,
                referenceMs = tonightReferenceMs,
                isScrubbed = tonightScrubbed,
                displaySettings = displaySettings,
                onDismiss = { showTonight = false }
            )
        } else if (showSettings) {
            SettingsScreen(
                settings = displaySettings,
                onSettingsChanged = { newSettings ->
                    displaySettings = newSettings
                    settingsRepository.save(newSettings)
                },
                onOpenTonight = {
                    if (openTonight()) showSettings = false
                },
                onDismiss = {
                    showSettings = false
                }
            )
        } else {
            // Re-request focus every time we return to the sky map
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }

            // After the first successful pull-up, fade the hint out once we're back
            LaunchedEffect(tonightHintSeen) {
                if (tonightHintSeen && tonightHintAlpha.value > 0f) {
                    delay(400)
                    tonightHintAlpha.animateTo(0f, tween(durationMillis = 900))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onRotaryScrollEvent { event ->
                        // Crown scroll: scrub time in 1-hour clicks
                        scrollAccumulator += event.verticalScrollPixels
                        val clicks = (scrollAccumulator / pixelsPerHourClick).toInt()
                        if (clicks != 0) {
                            scrollAccumulator -= clicks * pixelsPerHourClick
                            timeOffsetMs += clicks * msPerHour
                            vibrator?.vibrate(tickEffect)
                        }
                        true
                    }
                    .focusRequester(focusRequester)
                    .focusable()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                coroutineScope.launch {
                                    // Animate rotation back to north
                                    val current = rotationAnimatable.value
                                    val target = if (current > 180f) 360f else 0f
                                    rotationAnimatable.animateTo(
                                        targetValue = target,
                                        animationSpec = tween(durationMillis = 400)
                                    )
                                    rotationAnimatable.snapTo(0f)
                                    // Reset time to now
                                    timeOffsetMs = 0L
                                    scrollAccumulator = 0f
                                }
                            },
                            onDoubleTap = { showSettings = true },
                            onLongPress = {
                                // Toggle all labels on/off
                                val anyLabelsOn = displaySettings.showLabels ||
                                    displaySettings.showConstellationLabels
                                val newSettings = displaySettings.copy(
                                    showLabels = !anyLabelsOn,
                                    showConstellationLabels = !anyLabelsOn
                                )
                                displaySettings = newSettings
                                settingsRepository.save(newSettings)
                                vibrator?.vibrate(tickEffect)
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        // Circular drag for rotation
                        val centerX = size.width / 2f
                        val centerY = size.height / 2f
                        var previousAngle: Float? = null

                        // Bottom-edge pull-up for Tonight. A drag that starts in the
                        // bottom TONIGHT_EDGE_FRACTION of the screen is held briefly
                        // until it has moved decisionPx: if mostly upward it becomes a
                        // pull-up (no rotation); otherwise it reverts to an ordinary
                        // rotation drag measured from its start, so no rotation is lost.
                        // Drags starting anywhere else skip all of this.
                        val edgeTop = size.height * (1f - TONIGHT_EDGE_FRACTION)
                        val decisionPx = 10.dp.toPx()
                        val openPx = size.height * 0.15f
                        var edgeDrag = false
                        var pullUp = false
                        var pullUpFired = false
                        var edgeTotal = Offset.Zero

                        detectDragGestures(
                            onDragStart = { offset ->
                                previousAngle = atan2(
                                    offset.y - centerY,
                                    offset.x - centerX
                                ).let { Math.toDegrees(it.toDouble()).toFloat() }
                                edgeDrag = offset.y >= edgeTop
                                pullUp = false
                                pullUpFired = false
                                edgeTotal = Offset.Zero
                            },
                            onDrag = { change, dragAmount ->
                                if (edgeDrag) {
                                    edgeTotal += dragAmount
                                    if (!pullUp && edgeTotal.getDistance() >= decisionPx) {
                                        if (-edgeTotal.y > abs(edgeTotal.x)) pullUp = true
                                        else edgeDrag = false
                                    }
                                }
                                if (pullUp) {
                                    if (!pullUpFired && -edgeTotal.y >= openPx) {
                                        pullUpFired = true
                                        if (openTonight()) {
                                            vibrator?.vibrate(tickEffect)
                                            if (!tonightHintSeen) {
                                                tonightHintSeen = true
                                                settingsRepository.tonightHintSeen = true
                                            }
                                        }
                                    }
                                    return@detectDragGestures
                                }
                                // Still deciding whether an edge drag is a pull-up
                                if (edgeDrag) return@detectDragGestures

                                val currentAngle = atan2(
                                    change.position.y - centerY,
                                    change.position.x - centerX
                                ).let { Math.toDegrees(it.toDouble()).toFloat() }

                                previousAngle?.let { prev ->
                                    var delta = currentAngle - prev
                                    // Handle wrap-around at ±180
                                    if (delta > 180f) delta -= 360f
                                    if (delta < -180f) delta += 360f

                                    coroutineScope.launch {
                                        // Negate: dragging clockwise should rotate sky clockwise
                                        val newValue = rotationAnimatable.value - delta
                                        rotationAnimatable.snapTo(
                                            ((newValue % 360f) + 360f) % 360f
                                        )
                                    }
                                }
                                previousAngle = currentAngle
                            },
                            onDragEnd = { previousAngle = null; edgeDrag = false; pullUp = false },
                            onDragCancel = { previousAngle = null; edgeDrag = false; pullUp = false }
                        )
                    }
            ) {
                when (val s = state) {
                    is OrreryState.Loading -> {
                        CenteredMessage("Loading...")
                    }
                    is OrreryState.NeedsPermission -> {
                        if (permissionPermanentlyDenied) {
                            CenteredMessage(
                                "Location permission needed\n\nTap to open settings",
                                onClick = onOpenSettings
                            )
                        } else {
                            LaunchedEffect(Unit) {
                                onRequestPermission()
                            }
                            CenteredMessage(
                                "Location access needed\n\nTap to grant",
                                onClick = onRequestPermission
                            )
                        }
                    }
                    is OrreryState.Ready -> {
                        val snap = s.snapshot

                        // Filter bodies based on visibility setting
                        val filteredBodies = snap.bodies.filter {
                            displaySettings.visibleBodies.includes(it.body)
                        }

                        SkyMapCanvas(
                            bodies = filteredBodies,
                            moonPhaseDegrees = snap.moonPhaseDegrees,
                            sunAltitude = snap.sunAltitude,
                            sunAzimuth = snap.sunAzimuth,
                            eclipticPoints = snap.eclipticPoints,
                            stars = snap.stars,
                            rotationDegrees = rotationDegrees,
                            displaySettings = displaySettings,
                            southernHemisphere = (cachedLocation?.latitude ?: 0.0) < 0.0
                        )

                        // "︿ tonight" hint for the bottom-edge pull-up; fades for good
                        // after the first successful use. Hidden while scrubbing so it
                        // doesn't collide with the time indicator.
                        if (timeOffsetMs == 0L && tonightHintAlpha.value > 0f) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                // Sits just above the horizon ring so it clears the
                                // bottom cardinal label; the pill keeps it legible on
                                // both the daytime and night sky.
                                Text(
                                    text = "\uFE3F tonight",
                                    fontSize = 9.sp,
                                    color = Color(0xCCFFFFFF),
                                    modifier = Modifier
                                        .padding(bottom = 30.dp)
                                        .alpha(tonightHintAlpha.value)
                                        .background(Color(0x40000000), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 6.dp)
                                )
                            }
                        }

                        // Time indicator when scrubbing away from "now"
                        if (timeOffsetMs != 0L) {
                            val projectedTime = System.currentTimeMillis() + timeOffsetMs
                            val formatter = remember { SimpleDateFormat("MMM d  h:mm a", Locale.getDefault()) }
                            val timeString = formatter.format(Date(projectedTime))

                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                Text(
                                    text = timeString,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xDDFFD700),
                                    modifier = Modifier
                                        .padding(bottom = 8.dp)
                                        .background(
                                            Color(0x80000000),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    is OrreryState.Error -> {
                        CenteredMessage(
                            "${s.message}\n\nTap to retry",
                            onClick = { refreshTrigger++ }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(text: String, onClick: (() -> Unit)? = null) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyBackground)
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick)
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    }
}
