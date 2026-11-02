package ai.joshmiller.orrery.astronomy

import ai.joshmiller.orrery.settings.VisibleBodies
import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.searchHourAngle
import io.github.cosinekitty.astronomy.searchRiseSet

/**
 * Rise / highest point / set for one body over the [TonightCalculator.WINDOW_MS]
 * following the reference time. All times are epoch milliseconds (UTC); the UI
 * converts them to the device time zone.
 */
data class BodyTonight(
    val body: CelestialBody,
    /** True when the body is above the horizon at the reference time. */
    val upNow: Boolean,
    /** Apparent (refracted) altitude at the reference time, degrees. */
    val altitudeNow: Double,
    /** Next rise within the window, or null if it does not rise in that time. */
    val riseMs: Long?,
    /** Next upper culmination within the window, or null. */
    val transitMs: Long?,
    /** Apparent altitude at [transitMs], degrees. */
    val transitAltitude: Double?,
    /** Next set within the window, or null if it does not set in that time. */
    val setMs: Long?,
    val status: Status
) {
    enum class Status {
        /** Rises and/or sets within the window. */
        NORMAL,
        /** Neither rises nor sets in the window and is up: circumpolar / midnight sun. */
        UP_ALL_DAY,
        /** Neither rises nor sets in the window and is down: polar night, or a planet hugging the Sun's declination at high latitude. */
        DOES_NOT_RISE
    }

    /** Soonest upcoming event (rise, transit or set), or null if none. */
    val nextEventMs: Long?
        get() = listOfNotNull(riseMs, transitMs, setMs).minOrNull()
}

data class TonightReport(
    val referenceMs: Long,
    /** Start of the dark window used for planet visibility, or null if there is none (midnight sun). */
    val darkWindowStartMs: Long?,
    val darkWindowEndMs: Long?,
    /** Sun, Moon and the planets worth seeing, in display order. */
    val entries: List<BodyTonight>
)

/**
 * Computes the "Tonight" list: rise, upper culmination ("high") and set for the
 * Sun, the Moon, and the planets worth seeing tonight, using Astronomy Engine.
 *
 * Pure Kotlin (no Android framework calls) so it can be unit-tested on the JVM.
 *
 * ### Events
 * For each body, starting at the reference time and looking ahead [WINDOW_MS] (24 h):
 *  - next rise / set: `searchRiseSet(body, observer, Direction.Rise|Set, start, 1.0)`.
 *    Astronomy Engine defines these as the moment the body's top limb crosses the
 *    horizon, with standard atmospheric refraction.
 *  - next "high" (upper culmination): `searchHourAngle(body, observer, 0.0, start, +1)`,
 *    kept only if it falls inside the window.
 *  - "up now" is derived from the same events so it is consistent with them: a body
 *    is up if its next set comes before its next rise (or it sets but does not rise).
 *    If it neither rises nor sets in the window it is circumpolar ([BodyTonight.Status.UP_ALL_DAY])
 *    or stays below the horizon ([BodyTonight.Status.DOES_NOT_RISE]), decided by its current altitude.
 *
 * ### Who is listed
 *  - The Sun and the Moon, always.
 *  - A planet (subject to [VisibleBodies.includes]) only if it is **worth seeing tonight**:
 *    at some sample, taken every [SAMPLE_STEP_MS] (10 min) across the dark window, the
 *    planet's apparent altitude is at least [MIN_PLANET_ALTITUDE] (5°) while the Sun's
 *    apparent altitude is at most [MAX_SUN_ALTITUDE] (−6°, i.e. after civil twilight).
 *  - The dark window is: if the Sun is up at the reference time, from the next sunset to
 *    the sunrise after it; if the Sun is down, from the reference time to the next sunrise.
 *    With no sunrise in sight (polar night) the window runs for 24 h; with no sunset in
 *    sight (midnight sun) there is no window and no planets are listed.
 *
 * ### Order
 * Bodies that are up now come first; within each group, soonest next event first.
 * Bodies with no event in the window sort last in their group.
 */
class TonightCalculator {

    fun calculate(
        latitude: Double,
        longitude: Double,
        elevation: Double,
        referenceMs: Long,
        visibleBodies: VisibleBodies
    ): TonightReport {
        val observer = Observer(latitude, longitude, elevation)
        val start = Time.fromMillisecondsSince1970(referenceMs)

        val sun = eventsFor(CelestialBody.SUN, observer, start, referenceMs)
        val moon = eventsFor(CelestialBody.MOON, observer, start, referenceMs)

        val (darkStart, darkEnd) = darkWindow(sun, observer, referenceMs)

        val planets = CelestialBody.entries
            .filter { it != CelestialBody.SUN && it != CelestialBody.MOON }
            .filter { visibleBodies.includes(it) }
            .filter { darkStart != null && darkEnd != null &&
                isWorthSeeing(it.body, observer, darkStart, darkEnd) }
            .map { eventsFor(it, observer, start, referenceMs) }

        return TonightReport(
            referenceMs = referenceMs,
            darkWindowStartMs = darkStart,
            darkWindowEndMs = darkEnd,
            entries = order(listOf(sun, moon) + planets)
        )
    }

    /** Rise / transit / set for [body] in the window after [referenceMs]. */
    fun eventsFor(
        body: CelestialBody,
        observer: Observer,
        start: Time,
        referenceMs: Long
    ): BodyTonight {
        val windowEnd = referenceMs + WINDOW_MS
        val rise = searchRiseSet(body.body, observer, Direction.Rise, start, WINDOW_DAYS)
            ?.toMillisecondsSince1970()?.takeIf { it <= windowEnd }
        val set = searchRiseSet(body.body, observer, Direction.Set, start, WINDOW_DAYS)
            ?.toMillisecondsSince1970()?.takeIf { it <= windowEnd }
        val culmination = searchHourAngle(body.body, observer, 0.0, start, +1)
        val transitMs = culmination.time.toMillisecondsSince1970().takeIf { it <= windowEnd }

        val altitudeNow = apparentAltitude(body.body, observer, start)

        val (upNow, status) = when {
            rise == null && set == null ->
                if (altitudeNow > 0.0) true to BodyTonight.Status.UP_ALL_DAY
                else false to BodyTonight.Status.DOES_NOT_RISE
            rise == null -> true to BodyTonight.Status.NORMAL          // sets, then stays down
            set == null -> false to BodyTonight.Status.NORMAL          // rises, then stays up
            else -> (set < rise) to BodyTonight.Status.NORMAL
        }

        return BodyTonight(
            body = body,
            upNow = upNow,
            altitudeNow = altitudeNow,
            riseMs = rise,
            transitMs = transitMs,
            transitAltitude = if (transitMs != null) culmination.hor.altitude else null,
            setMs = set,
            status = status
        )
    }

    /**
     * The window in which planets are judged, as (start, end) epoch ms, or (null, null)
     * when the Sun does not set in the next day.
     */
    private fun darkWindow(sun: BodyTonight, observer: Observer, referenceMs: Long): Pair<Long?, Long?> {
        return if (sun.upNow) {
            val sunset = sun.setMs ?: return null to null
            val sunrise = searchRiseSet(
                Body.Sun, observer, Direction.Rise,
                Time.fromMillisecondsSince1970(sunset), WINDOW_DAYS
            )?.toMillisecondsSince1970()
            sunset to (sunrise ?: (sunset + WINDOW_MS))
        } else {
            referenceMs to (sun.riseMs ?: (referenceMs + WINDOW_MS))
        }
    }

    /** See the class KDoc for the rule. */
    fun isWorthSeeing(body: Body, observer: Observer, startMs: Long, endMs: Long): Boolean {
        var t = startMs
        while (t <= endMs) {
            val time = Time.fromMillisecondsSince1970(t)
            if (apparentAltitude(Body.Sun, observer, time) <= MAX_SUN_ALTITUDE &&
                apparentAltitude(body, observer, time) >= MIN_PLANET_ALTITUDE
            ) return true
            t += SAMPLE_STEP_MS
        }
        return false
    }

    private fun apparentAltitude(body: Body, observer: Observer, time: Time): Double {
        val eq = equator(body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        return horizon(time, observer, eq.ra, eq.dec, Refraction.Normal).altitude
    }

    private fun order(entries: List<BodyTonight>): List<BodyTonight> =
        entries.sortedWith(
            compareBy<BodyTonight> { if (it.upNow) 0 else 1 }
                .thenBy { it.nextEventMs ?: Long.MAX_VALUE }
        )

    companion object {
        const val WINDOW_MS = 24L * 60 * 60 * 1000
        private const val WINDOW_DAYS = 1.0
        const val SAMPLE_STEP_MS = 10L * 60 * 1000
        const val MIN_PLANET_ALTITUDE = 5.0
        const val MAX_SUN_ALTITUDE = -6.0
    }
}
