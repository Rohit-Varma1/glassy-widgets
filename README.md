# Glassy Widgets

Glass-styled Android home-screen widgets for calendars, tasks and smart lights.

## Widgets

- **Month:** a month grid with the current week highlighted, a weeks-remaining bar and event dots.
- **Work agenda:** upcoming meetings from the calendars a work account syncs to the phone, with "Now", tentative and unanswered markers and a Join button for Teams, Zoom, Meet and Webex links.
- **Personal agenda:** tasks and events together, with predicted repeats for recurring items such as monthly bills.
- **Lights:** room-by-room control of Govee smart lights through Govee's developer API, in three selectable looks.

## Technical highlights

- **Read-only calendar access.** Reads Android's calendar storage (`READ_CALENDAR`); nothing is written or sent anywhere.
- **Duplicate invitation handling.** Duplicate copies of one invitation are merged by iCalendar UID, or by title, organizer and meeting link when the UID is missing. Titles alone are never enough.
- **Efficient refresh.** Widgets redraw on calendar changes (a content-triggered job), at midnight, and exactly when a shown meeting starts or ends (a non-waking exact alarm).

## Build

```bash
./gradlew testDebugUnitTest assembleDebug
```

## Development process

Built with AI coding agents (Claude Code and OpenAI Codex) working from my specifications. Each change was reviewed by a second model and verified on physical devices. The development log is in [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md).

**Stack:** Kotlin, Android App Widgets, Jetpack Compose (API 31+).
