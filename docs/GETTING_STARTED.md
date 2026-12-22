# Getting started with VYBE

## For a listener

1. Install VYBE and open it.
2. Tap **Choose Google account**. Pick the Google account whose YouTube playlists you want to use, review Google's permission prompt, and approve it.
3. Search for a song, artist, or album. Open a song menu to play, like, add to a playlist, or queue a track.
4. Open **Your library +** to create a private playlist in the connected YouTube account or import an audio file from the device.
5. Open **Downloads** to search, sort, play, or remove audio saved on the device. Imported files remain available offline.

VYBE does not receive a Google password. The Android authorization flow selects the account and requests YouTube playlist access. A listener can use **Settings > Switch Google account** to disconnect the current account and choose another one. Playlists remain in the account where they were created; likes and imported audio stay on the device.

YouTube videos stream in VYBE. Offline files come from audio already on the device or direct links the creator placed in a video description. A creator folder link opens in the browser so the listener can download the file there and import it. VYBE does not extract YouTube video audio.

## If Google sign-in is blocked

The account chooser is provided by Google Play services. If Google says VYBE is in testing or unavailable, changing accounts on the phone will not fix the app registration. The publisher must enable YouTube Data API v3, register the Android package and signing certificate, configure the consent screen, and allow the intended users. Public use of sensitive scopes may require Google's verification. The exact setup for this build is in [Google OAuth setup](GOOGLE_SETUP.md).

## For the app publisher

The OAuth registration is associated with the app package and signing certificate, not with a hard-coded listener account. Each install keeps its own connection state. For a shareable release, register the release signing certificate, provide the required privacy and terms pages, and complete Google's OAuth review if it applies. Do not put a client secret or user access token in the APK or repository.
