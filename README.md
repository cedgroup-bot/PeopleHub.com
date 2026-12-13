# PeopleHub

PeopleHub is a native Android social networking application.

## Initial navigation
- Feed
- Friends
- Channel
- Profile

The Menu and Messenger entry points are separate from the four primary destinations.

## In-app updates
Open Menu → Check for Updates. When an update is available, choose Update Now.
PeopleHub downloads the signed APK and opens Android's package installer. Android
requires the user to confirm installation. If Android blocks installation because
install permission is missing, grant permission for PeopleHub and return to the app.
If the installer does not open, the downloaded update is retained so installation
can be retried from the app.

Updates install over the existing app when the application ID and signing
certificate match; uninstalling first is not required.

## Build
Open the project in Android Studio or run `gradle assembleDebug` with JDK 17 and Gradle 8.9.
