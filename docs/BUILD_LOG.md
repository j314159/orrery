# What it took to ship a watch app in 2026

I wanted to know what the bright dot above the sunset was. It was Venus. I found that out with a phone app, standing in my driveway, and thought: this should be on my wrist. The idea lodged.

It had lodged once before, actually. My PhD was on rotating radio transients — neutron stars that emit sporadic radio pulses — and one observation ran twenty-six hours straight: an X-ray telescope in orbit the whole time while, on the ground, we handed the star from Parkes in Australia to Effelsberg in Germany to Green Bank in West Virginia as it rose and set at each one. Knowing what was above which horizon, from where, at what minute, was the entire job. I just wanted that answer without the telescopes.

It took three years and two false starts to actually exist. What follows is less about the astronomy and more about what "shipping" turned out to mean once the code was the easy part.

## The thing itself

Orrery is a Wear OS app: a circular sky map with the zenith at the center and the horizon at the edge, showing every planet, the Sun, and the Moon exactly where they are for your location, plus the 170 brightest stars and 25 constellations. Turn the crown and the sky scrubs forward an hour per click, so you can see where Jupiter will be at midnight. It's fully offline. Your location never leaves the watch. There are two watch-face complications — planets overhead, and the Moon's current illumination. It's free and always will be.

The math comes from Astronomy Engine; the rendering is hand-drawn on a Compose canvas. About 2,600 lines of Kotlin.

## The revival

The first version worked well enough that I stopped. When I came back to it this summer with the goal of putting it on the Play Store, the first thing I did was a full code review — the kind you'd give a colleague's pull request, not the kind you give your own weekend project.

It found five real bugs. The one that would have gotten the app rejected: if a user denied the location permission, the app auto-requested it once and then sat on a dead screen forever — no retry, no path to settings. Play reviewers deny permissions on purpose to see what happens. Another: the location code caught only `SecurityException`, so a watch with location services off would crash the app *and* the background complication service. Another: the "planets overhead" complication was counting the Moon as a planet.

None of these were hard to fix. All of them were the difference between an app that works on my wrist and one that survives contact with strangers.

## The judgment calls

The decisions I'm happiest with weren't code:

- **Coarse location instead of fine.** Kilometer-scale error is invisible in sky positions, and "approximate location" is a friendlier permission prompt with less review scrutiny. Downgrading a permission is the kind of thing nobody asks for and everyone benefits from.
- **Saying no to ISS passes.** It would have been a genuinely cool feature. It also needs fresh orbital data from the network, which would have broken the promise that the app makes zero network requests. The privacy story was worth more than the feature.
- **The southern hemisphere.** The moon phase was drawn lit-on-the-right for waxing, which is only true north of the equator. An astronomy app's audience notices that. Fixed with one boolean and a latitude check.
- **Not counting stale cache.** The app caches your last location so the complication works without GPS. I added a two-week expiry, because showing the sky from a city you left last month is worse than showing nothing.

## The gauntlet

The store turned out to be most of the work.

A privacy policy had to be written, hosted, and linked. The Data Safety form had to be answered correctly — and "correctly" is subtle: on-device-only processing counts as *not collecting* data under Play's definitions. A new personal developer account can't publish publicly until twelve testers have stayed opted in for fourteen consecutive days, so distribution starts with a closed test and a recruiting problem. Every tester has to be on an email allowlist *before* they click the opt-in link, which is exactly the step non-technical people fall off of.

Then Google moved the goalposts, on schedule: Wear OS apps had to target Android 15 by August 30. That was a one-line change, a rebuild, an emulator check, an install on the real watch, and a console upload. Next year it'll be Android 16. This is the actual cost of publishing software: not the launch, the ratchet.

And a small hardware lesson that cost me half an hour: I'd assumed the Pixel Watch had no wired debug path and fought its wireless debugging, which turns itself off the moment the screen sleeps. The charging puck carries USB data. Watch on charger, plugged into the laptop, done.

## Finishing

What mattered in the end was deciding that coarse location was enough, that ISS passes weren't worth the network call, that the moon looked wrong from Sydney, and that the app was *finished* — that adding more features to make it impressive would have made it worse. The code was never the hard part. Finishing was.

---

*Orrery is on Google Play (closed beta — email me to get in) and on [GitHub](https://github.com/j314159/orrery).*
