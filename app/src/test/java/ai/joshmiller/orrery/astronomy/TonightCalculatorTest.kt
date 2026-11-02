package ai.joshmiller.orrery.astronomy

import ai.joshmiller.orrery.settings.VisibleBodies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

class TonightCalculatorTest {

    private val calculator = TonightCalculator()

    // San Francisco Bay (Alameda) — the app's reference test location.
    private val sfLat = 37.7652
    private val sfLon = -122.2416
    private val pacific = ZoneId.of("America/Los_Angeles")

    private fun pacificMs(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, pacific).toInstant().toEpochMilli()

    private fun TonightReport.entry(body: CelestialBody): BodyTonight? =
        entries.firstOrNull { it.body == body }

    private fun assertWithinMinutes(expectedMs: Long, actualMs: Long?, minutes: Long, what: String) {
        assertNotNull("$what missing", actualMs)
        val diffMin = abs(actualMs!! - expectedMs) / 60_000.0
        println("$what: computed %s, published %s (%.2f min apart)".format(
            java.time.Instant.ofEpochMilli(actualMs).atZone(pacific).toLocalTime(),
            java.time.Instant.ofEpochMilli(expectedMs).atZone(pacific).toLocalTime(),
            diffMin
        ))
        assertTrue("$what off by %.1f min".format(diffMin), diffMin <= minutes)
    }

    /**
     * Published values from the US Naval Observatory, for the exact coordinates:
     * https://aa.usno.navy.mil/api/rstt/oneday?date=2026-06-21&coords=37.7652,-122.2416&tz=-8&dst=true
     * (fetched 2026-11-01): Sun rise 05:47 PDT, upper transit 13:11, set 20:34;
     * Moon rise 13:10, upper transit 19:14.
     * USNO rounds to the minute, so allow 2 minutes.
     */
    @Test
    fun sanFranciscoSolsticeMatchesUsno() {
        val report = calculator.calculate(
            sfLat, sfLon, 0.0, pacificMs(2026, 6, 21, 0, 0), VisibleBodies.ALL
        )
        val sun = report.entry(CelestialBody.SUN)!!
        assertWithinMinutes(pacificMs(2026, 6, 21, 5, 47), sun.riseMs, 2, "sunrise")
        assertWithinMinutes(pacificMs(2026, 6, 21, 13, 11), sun.transitMs, 2, "solar noon")
        assertWithinMinutes(pacificMs(2026, 6, 21, 20, 34), sun.setMs, 2, "sunset")
        assertFalse("Sun is down at midnight", sun.upNow)

        val moon = report.entry(CelestialBody.MOON)!!
        assertWithinMinutes(pacificMs(2026, 6, 21, 13, 10), moon.riseMs, 2, "moonrise")
        assertWithinMinutes(pacificMs(2026, 6, 21, 19, 14), moon.transitMs, 2, "moon transit")
    }

    @Test
    fun riseTransitSetAreOrderedForANormalDay() {
        val report = calculator.calculate(
            sfLat, sfLon, 0.0, pacificMs(2026, 6, 21, 0, 0), VisibleBodies.ALL
        )
        val sun = report.entry(CelestialBody.SUN)!!
        assertEquals(BodyTonight.Status.NORMAL, sun.status)
        assertTrue(sun.riseMs!! < sun.transitMs!!)
        assertTrue(sun.transitMs < sun.setMs!!)
        // Solstice noon altitude at 37.8 N: 90 - 37.8 + 23.4 ≈ 75.7 degrees
        assertEquals(75.7, sun.transitAltitude!!, 0.5)
    }

    @Test
    fun sunAndMoonAlwaysListedAndUpNowComesFirst() {
        val report = calculator.calculate(
            sfLat, sfLon, 0.0, pacificMs(2026, 6, 21, 0, 0), VisibleBodies.ALL
        )
        assertNotNull(report.entry(CelestialBody.SUN))
        assertNotNull(report.entry(CelestialBody.MOON))
        val firstDown = report.entries.indexOfFirst { !it.upNow }
        if (firstDown >= 0) {
            assertTrue(
                "up-now bodies must precede the rest",
                report.entries.drop(firstDown).none { it.upNow }
            )
        }
        // Within each group, soonest event first
        for (group in report.entries.groupBy { it.upNow }.values) {
            val times = group.map { it.nextEventMs ?: Long.MAX_VALUE }
            assertEquals(times.sorted(), times)
        }
    }

    /** Tromsø, Norway (69.65 N) in late June: midnight sun. */
    @Test
    fun tromsoLateJuneSunUpAllDay() {
        val oslo = ZoneId.of("Europe/Oslo")
        val ref = ZonedDateTime.of(2026, 6, 25, 23, 0, 0, 0, oslo).toInstant().toEpochMilli()
        val report = calculator.calculate(69.6492, 18.9553, 0.0, ref, VisibleBodies.ALL)
        val sun = report.entry(CelestialBody.SUN)!!
        assertEquals(BodyTonight.Status.UP_ALL_DAY, sun.status)
        assertTrue(sun.upNow)
        assertNull(sun.riseMs)
        assertNull(sun.setMs)
        assertNotNull("culmination still happens", sun.transitMs)
        // No dark sky, so no planets
        assertNull(report.darkWindowStartMs)
        assertTrue(report.entries.all { it.body == CelestialBody.SUN || it.body == CelestialBody.MOON })
    }

    /** Tromsø in December: polar night, the Sun does not rise. */
    @Test
    fun tromsoDecemberSunDoesNotRise() {
        val oslo = ZoneId.of("Europe/Oslo")
        val ref = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, oslo).toInstant().toEpochMilli()
        val report = calculator.calculate(69.6492, 18.9553, 0.0, ref, VisibleBodies.ALL)
        val sun = report.entry(CelestialBody.SUN)!!
        assertEquals(BodyTonight.Status.DOES_NOT_RISE, sun.status)
        assertFalse(sun.upNow)
        assertNull(sun.riseMs)
        assertNull(sun.setMs)
        // A 24 h dark window: the bright planets above the horizon get listed
        assertNotNull(report.darkWindowStartMs)
    }

    /**
     * Mars is at solar conjunction on 2026-01-09, so from SF it rises and sets with the
     * Sun and is never above 5 degrees in a dark sky: it must be excluded. Jupiter is at
     * opposition the next day (up all night) and must be included.
     */
    @Test
    fun daylightOnlyPlanetIsExcluded() {
        val ref = pacificMs(2026, 1, 9, 12, 0)
        val report = calculator.calculate(sfLat, sfLon, 0.0, ref, VisibleBodies.ALL)
        assertNull("Mars at conjunction should not be listed", report.entry(CelestialBody.MARS))
        assertNotNull("Jupiter at opposition should be listed", report.entry(CelestialBody.JUPITER))

        // Premise check: Mars is above the horizon during the day (culminates near local noon)
        val observer = io.github.cosinekitty.astronomy.Observer(sfLat, sfLon, 0.0)
        val start = io.github.cosinekitty.astronomy.Time.fromMillisecondsSince1970(ref)
        val mars = calculator.eventsFor(CelestialBody.MARS, observer, start, ref)
        val sun = calculator.eventsFor(CelestialBody.SUN, observer, start, ref)
        assertTrue("Mars is up at noon", mars.upNow)
        assertTrue(mars.transitAltitude!! > 20.0)
        assertTrue(
            "Mars culminates within an hour of the Sun",
            abs(mars.transitMs!! - sun.transitMs!!) < 60 * 60_000L
        )
    }

    @Test
    fun nakedEyeSettingHidesUranusAndNeptune() {
        val ref = pacificMs(2026, 1, 9, 12, 0)
        val all = calculator.calculate(sfLat, sfLon, 0.0, ref, VisibleBodies.ALL)
        val nakedEye = calculator.calculate(sfLat, sfLon, 0.0, ref, VisibleBodies.NAKED_EYE)
        assertTrue(nakedEye.entries.none {
            it.body == CelestialBody.URANUS || it.body == CelestialBody.NEPTUNE
        })
        // Uranus is well placed in January 2026 evenings, so ALL should list it
        assertNotNull(all.entry(CelestialBody.URANUS))
    }
}
