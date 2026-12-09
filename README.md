# HARIS CLIP AI

Free, on-device gaming-clip app for Android (Kotlin, Jetpack Compose, Material 3).
No account, no subscription, no watermark, no paid APIs.

## Status: Phase 1 of 7

| Phase | Module | State |
|---|---|---|
| 1 | UI, navigation, gallery import, project history, settings | **Written, not yet compiled by the author** |
| 2 | FFmpeg trim / crop / MP4 export | planned |
| 3 | Whisper subtitles (Urdu, Hindi, English) | planned |
| 4 | OpenCV facecam detection + smart crop | planned |
| 5 | AI highlight detection | planned |
| 6 | Timeline editor + export | planned |
| 7 | Twitch (official API) + trending | planned |

Phase 1 was written without access to the Android SDK, so the first GitHub build is the first compile.
If it fails, send the error log and it will be fixed before moving on.

## Build on your phone (no PC)
See `docs/PHONE_SETUP.md`.

## What Phase 1 does
- Splash + onboarding (first launch only)
- Import videos via the system file picker, or "Share" a video to the app from your gallery
- Reads real duration / resolution / size; rejects corrupt or non-video files with a message
- Video preview (Media3), project history, delete (original files are never deleted)
- Settings for default ratio, clip length and subtitle language (saved; used by later phases)

## Online sources
- YouTube: downloading is against YouTube's Terms of Service, so it is intentionally not implemented. Import your own file instead.
- Twitch: own broadcasts can be saved from the Creator Dashboard and imported; chat analysis via the official API comes in Phase 7.
