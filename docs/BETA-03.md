# Beta 03 — optional accessibility shortcut

REK Control registers for the Android accessibility button and pauses/resumes an existing user-initiated screen recording on explicit user activation. No window content, event subscriptions, gestures, key filtering, screenshots, audio capture or automatic actions through the accessibility service. The existing microphone foreground service and MediaProjection remain the only recording paths. A dedicated in-app disclosure precedes opening accessibility settings. The user activates and disables the service in Android settings; isAccessibilityTool is false. This is not a remote call recording feature and not a workaround for protected audio.

The Android audio input sharing documentation indicates that accessibility services can have different microphone-sharing behavior during voice calls, while remote call audio requires privileged access. No claim is made that enabling this shortcut will improve the REK microphone on Galaxy A54 or that the Glip implementation is identical. Compare local mic levels with the shortcut off/on only with participants' consent. Remote audio availability continues to depend on the source's authorized playback capture. The Play policy disallows accessibility for remote call audio and privacy-control bypass; publication requires policy review and an accessibility declaration if this service is included.

Sources:
- https://developer.android.com/media/platform/sharing-audio-input
- https://developer.android.com/guide/topics/ui/accessibility/service
- https://support.google.com/googleplay/android-developer/answer/10964491
- https://support.google.com/googleplay/android-developer/answer/16558241
- https://play.google.com/store/apps/details?id=glip.gg

Compilation and device behavior remain unvalidated.
