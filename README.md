# Thai-Myanmar Voice Chat

မြန်မာ ⇄ ไทย two-way voice conversation translator.

- Web version: https://testme6464.github.io/thai-myanmar-voice-chat/
- Android APK: see the Releases page (v1.0.0) — download `thai-myanmar-voice-chat.apk` and install it directly (sideload). No login; conversation history is stored only on the phone.

Tap the Myanmar or Thai mic button, speak, and the translation is shown and spoken aloud. Typing works too if speech recognition is unavailable. Internet is required for translation and online voices.

The Android app is a native Kotlin WebView shell (`com.tryo.thaimyanmarvoicechat`) with a native `AndroidSpeech` bridge using Android's `SpeechRecognizer` for `my-MM` and `th-TH`.
