# Development log

Written during development in the private repository this copy comes from. Links to its CI runs and releases point there and are not public.

## Glassy Widgets

Glass home-screen widgets that replace the stock calendar widgets.

- **Glassy month**: the month grid with today, the current week highlighted, a weeks-left bar
  ("Week 40 · 4 more weeks · 29 days left") and dots on days with events. ‹ › change month; the
  month name jumps back to today; a day opens in Outlook.
- **Glassy work agenda**: the coming days' Outlook meetings with "Now", tentative and unanswered
  markers and a Join button for Teams, Zoom, Meet and Webex links. Work meetings open Outlook at
  their day (Outlook cannot open its synced events directly from another app), Google events open
  in Google Calendar, and + starts a new Outlook event.

The work agenda lists only Outlook's calendars unless you pick others in its settings. On a phone where
Outlook syncs no calendar it stays empty and shows the steps to turn *Sync calendars* on, instead of
filling up with personal events; the month keeps falling back to every visible calendar.

Both read the phone's calendar storage (`READ_CALENDAR`), which Outlook fills when *Sync calendars*
is on for the account. Nothing is written or sent anywhere. Each widget has settings (calendars,
glass, translucency, accent, week start, week numbers, agenda look-ahead), opened from the
launcher's long-press Customize or from the Customize button beside each placed widget in the app.

Duplicate Outlook invitation copies are combined for display within each calendar and occurrence.
They must share an iCalendar UID or, when Outlook omits it, the same title, organizer and meeting
link. Matching titles alone are kept separate. The most recently inserted local copy supplies the
displayed RSVP state and tap target; the source calendar records are never changed.

The widgets redraw when a calendar changes (a content-triggered job), at midnight, and exactly when
a shown meeting starts or ends (a non-waking exact alarm).

### Glassy lights (Govee)

Govee lights room by room, with Regular, Red, Yellow and Off for each room and All off for the home.
One widget, three looks chosen in its settings: **Rows**, **Glow tiles** (tap a tile for on/off) and
**Night house** (tap a window to pick the room, then a button below).

- It talks to Govee's developer service (`openapi.api.govee.com`) with the personal key Govee emails
  on request (Govee Home → profile → gear → Apply for API Key). The key is pasted once in the widget's
  settings, kept in the app's private storage and sent only to Govee.
- Lights are sorted into rooms by their Govee names ("Bedroom…" is Master) and can be moved or hidden
  in settings. Govee's app groups ("SameModeGroup") are not lights and are left out.
- The looks start as 4000 K white, pure red and yellow at each light's current brightness. **Save
  what's on now as…** records each lit light's colour and brightness as that look, so a room keeps its
  own brightness (Govee's own Tap-to-Run buttons can't be read or triggered from outside).
- Brightness has three ways, chosen per widget: **Tap again** (the lit colour steps 100 → 60 → 30 → 10),
  **Level bar** (five steps per room) and **Room page** (a ten-step dimmer per room). Only the brightness
  is sent, to the room's lit lights, and the level is remembered per light and look. Where a bar or sun
  button cannot fit (Glow tiles two rows tall, very narrow widgets) the widget falls back to Tap again.
- A tap shows on the widget at once and is then sent; if Govee can't be reached the room goes back and
  the heading says why. Changes made elsewhere show after the half-hourly refresh or a tap on the heading.
- The widget is one drawn picture (`LightsRenderer`) with invisible tap areas laid over its buttons.

Tests: `LightsTest` (rooms, looks, failures, the HTTP client against a local stand-in) and
`LightsWidgetTest` on an emulator (every look, size and state drawn to PNGs; every button tapped in a
widget host against a stand-in). `liveAgainstTheRealLights` drives the real Guest-room bulbs and puts
every bulb back; it runs only with `-e goveeKey <key>` and changes real lights, so say so first.

### Build and check

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

On-device renders and a real widget-host check (works with the phone locked):

```bash
adb shell appwidget grantbind --package com.rohitvarma.glassywidgets
./gradlew :app:connectedDebugAndroidTest
adb shell appwidget revokebind --package com.rohitvarma.glassywidgets
adb pull /sdcard/Android/data/com.rohitvarma.glassywidgets/files/renders
```

### Automatic GitHub APKs

Every push to `main` (or **Actions → Android APK → Run workflow**) runs the unit tests and lint,
builds the debug APK signed with the shared development key from the
`ANDROID_DEBUG_KEYSTORE_BASE64` secret, checks the signing certificate, and publishes a GitHub
**prerelease** tagged `v<version>.<commit>` with the APK, its SHA-256 and build metadata. Download
from **Releases → matching version → Assets**. A completed release is never overwritten.
Publishing to Rohit Downloads (Cloudflare) stays manual; see
`~/AndroidStudioProjects/RohitDownloads/RELEASING.md`.

### Google Tasks setup

Google Tasks access needs this package and the development key's SHA-1 registered as an Android
app in the Firebase project `example-firebase-project` (done 2026-10-02), where the Tasks API is enabled.
No `google-services.json` is used.

### Upcoming tasks

The personal agenda can display future copies inferred from title wording such as “every month”
or “daily”. Dated bill/payment titles such as “Card payment due 11th” also get an
**Estimated monthly** fallback, anchored to the last actual scheduled date: a September 8 task
is displayed on October 8, preserving its advance notice before the bill's deadline.

These faded ↻ rows are display-only; they create no Google tasks or notifications. Tapping one
opens Google Calendar's Day view on its date, where the real upcoming copy can be opened (the API
offers no link to it, only to the older, often ticked, copy). Google reports a copy ticked ahead
of its day only once that day arrives, so tapping a row's ↻ hides that one copy in the widget;
it changes nothing in Google. Real API occurrences take their place when available. In the widget's
settings, turn off **Upcoming repeats** or hide an individual **Monthly bill estimate**.
Google’s public API supplies no repeat rule, so these estimates can differ from the Google schedule.
Completed tasks disappear from the agenda immediately; their cached dates remain available to
estimate future copies.
