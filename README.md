# Meta Glasses Test Android

Android test app for Meta glasses using the Meta Wearables Device Access Toolkit.

## Current State

This project is currently using:

- `mwdat 0.2.1`
- the older `startStreamSession(...)` flow
- live stream preview in-app
- photo capture plus Android share sheet

The newer `0.7.x` DAM flow is not currently enabled in this branch because the goal was to keep the known-working glasses connection path and only extend display/photo features.

## Features

- Register and unregister with Meta AI
- Start and stop a camera stream
- Preview incoming frames in the app
- Capture a photo while streaming
- Share the captured photo using Android's share sheet

## Project Setup

### Requirements

- Android Studio
- Meta glasses paired and available through the Meta AI app
- Access to the Meta Wearables DAT GitHub Packages feed

### GitHub Packages Token

This project currently resolves DAT artifacts from:

- `https://maven.pkg.github.com/facebook/meta-wearables-dat-android`

The repo currently reads the package token from `settings.gradle.kts`.

## Running

1. Open the project in Android Studio.
2. Sync Gradle.
3. Build and install the debug app.
4. Open the app.
5. Register with Meta AI.
6. Start the stream.
7. Use `Capture Photo` while the stream is active to test photo capture and sharing.

## Important Files

- `app/src/main/java/com/fovrinteractive/metaglassestest/MainActivity.kt`
- `app/src/main/res/layout/activity_main.xml`
- `app/src/main/res/xml/file_paths.xml`
- `app/src/main/AndroidManifest.xml`

## Git Remote

This local repo is configured with:

```bash
git@github.com:beardydevadventures/meta-glasses-test-android.git
```

## First Push

From the project root:

```bash
git add .
git commit -m "Initial import"
git branch -M main
git push -u origin main
```
