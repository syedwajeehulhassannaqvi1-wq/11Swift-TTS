Swift TTS - five-language TTS switcher for TalkBack / Jieshuo
Languages: English, Urdu, Arabic, Hindi, Chinese (each can use its own installed TTS engine)

BUILD (GitHub):
1. Upload everything inside this folder to a new GitHub repository (keep the .github folder).
2. Open the Actions tab, choose "Build APK", press "Run workflow".
3. When it finishes, download the artifact "SwiftTTS-APK" and install the APK.

USE:
1. Open Swift TTS, choose an engine (and voice) for each language, then press Test configured languages.
2. Phone Settings > Text-to-speech output > Preferred engine > Swift TTS.

Updating: builds of Swift TTS are signed with one fixed key (app/smartswitcher.jks, the file keeps its old name on purpose), so every later build of
Swift TTS installs over the earlier Swift TTS and the saved settings stay. (Version 3.11 itself is a NEW app id, see below.) Every update has a higher versionCode in app/build.gradle (this one: 2026120201,
version 3.13). The version is shown at the top of the app. See CHANGELOG.txt for what changed.

NEW APP ID (version 3.13): the package name is now com.wajeeh.swifttts (it was com.wajeeh.smartswitcher). The phone sees Swift TTS as a NEW app:
it installs next to the old one, it does not update it, and the settings and the Word Voice Rules of the old app are not copied (export the rules
in the old app first and import them in Swift TTS). Choose Swift TTS as the preferred engine in the phone settings, then remove the old app.
