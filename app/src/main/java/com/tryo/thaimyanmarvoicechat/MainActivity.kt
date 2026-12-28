package com.tryo.thaimyanmarvoicechat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private var speechRecognizer: SpeechRecognizer? = null
    private var pendingLang: String? = null
    private var recogUserStopped = false
    private var recogAccumulated = ""
    private var recogLastPartial = ""
    private var recogConsecutiveErrors = 0
    private var recogLastSpeechAt = 0L

    // Mic closes only after a full 7 seconds of silence (user spec
    // 2026-12-29, all three languages, never less).
    private val silenceChecker = object : Runnable {
        override fun run() {
            if (recogUserStopped) return
            val silentFor = android.os.SystemClock.elapsedRealtime() - recogLastSpeechAt
            if (silentFor >= 7000L) {
                stopSpeech()
            } else {
                mainHandler.postDelayed(this, 400)
            }
        }
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingTtsText: String? = null
    private var pendingTtsLang: String? = null
    private var ttsUtteranceCount = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val REQUEST_RECORD_AUDIO = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            allowFileAccess = true
            allowContentAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val wantsAudio = request.resources.contains(
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    )
                    val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (wantsAudio && granted) {
                        request.grant(request.resources)
                    } else {
                        request.deny()
                    }
                }
            }
        }
        webView.addJavascriptInterface(SpeechBridge(), "AndroidSpeech")
        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
    }

    inner class SpeechBridge {
        @JavascriptInterface
        fun start(lang: String) {
            runOnUiThread { startSpeech(lang) }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread { stopSpeech() }
        }

        @JavascriptInterface
        fun speak(text: String, lang: String) {
            runOnUiThread { speakNative(text, lang) }
        }

        @JavascriptInterface
        fun stopSpeak() {
            runOnUiThread {
                pendingTtsText = null
                pendingTtsLang = null
                try {
                    tts?.stop()
                } catch (e: Exception) {
                    // Ignore: nothing speaking.
                }
            }
        }
    }

    /**
     * Native TTS for the page: AndroidSpeech.speak(text, langCode).
     * Reports back via window.__onTtsDone() / __onTtsError(message) so
     * the page can fall back to device/online voices on any failure
     * (engine init failure, missing language data, speak error).
     */
    private fun speakNative(text: String, lang: String) {
        val engine = tts
        if (engine != null && ttsReady) {
            doSpeak(engine, text, lang)
            return
        }
        // Engine still initialising (or not created yet): queue latest.
        pendingTtsText = text
        pendingTtsLang = lang
        if (engine != null) return
        tts = TextToSpeech(this) { status ->
            runOnUiThread {
                val created = tts
                if (status == TextToSpeech.SUCCESS && created != null) {
                    ttsReady = true
                    try {
                        created.setSpeechRate(0.95f)
                    } catch (e: Exception) {
                        // Rate is cosmetic; keep default.
                    }
                    created.setOnUtteranceProgressListener(object :
                        UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}

                        override fun onDone(utteranceId: String?) {
                            jsTtsDone()
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            jsTtsDone()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            jsTtsError("native tts error")
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            jsTtsError("native tts error $errorCode")
                        }
                    })
                    val queuedText = pendingTtsText
                    val queuedLang = pendingTtsLang
                    pendingTtsText = null
                    pendingTtsLang = null
                    if (queuedText != null && queuedLang != null) {
                        doSpeak(created, queuedText, queuedLang)
                    }
                } else {
                    // Init failed: drop the engine so a later call retries,
                    // and tell the page to fall back.
                    try {
                        created?.shutdown()
                    } catch (e: Exception) {
                        // Ignore.
                    }
                    tts = null
                    ttsReady = false
                    pendingTtsText = null
                    pendingTtsLang = null
                    jsTtsError("native tts init failed")
                }
            }
        }
    }

    private fun doSpeak(engine: TextToSpeech, text: String, lang: String) {
        val locale = Locale.forLanguageTag(lang)
        val langResult = try {
            engine.setLanguage(locale)
        } catch (e: Exception) {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            jsTtsError("native tts language unavailable: $lang")
            return
        }
        ttsUtteranceCount++
        val result = try {
            engine.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "tts-$ttsUtteranceCount"
            )
        } catch (e: Exception) {
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.ERROR) {
            jsTtsError("native tts speak failed")
        }
    }

    private fun jsTtsDone() {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.__onTtsDone && window.__onTtsDone();",
                    null
                )
            }
        }
    }

    private fun jsTtsError(message: String) {
        jsCall("__onTtsError", message)
    }

    private fun startSpeech(lang: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingLang = lang
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_RECORD_AUDIO
            )
            return
        }
        beginRecognition(lang)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_RECORD_AUDIO) {
            val lang = pendingLang
            pendingLang = null
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED &&
                lang != null
            ) {
                beginRecognition(lang)
            } else {
                jsError("မိုက်ခရိုဖုန်း ခွင့်ပြုချက် မရပါ။ Settings မှာ ခွင့်ပြုပေးပါ။")
            }
        }
    }

    /**
     * Manual-stop continuous listening (user request 2026-12-29):
     * tap mic to start, tap again to stop. The recognizer itself ends
     * sessions on silence (very fast for Thai on this phone), so each
     * finished segment is accumulated and the mic quietly reopens
     * until the user taps stop. Only then is the full text delivered.
     */
    private fun beginRecognition(lang: String) {
        recogUserStopped = false
        recogAccumulated = ""
        recogLastPartial = ""
        recogConsecutiveErrors = 0
        recogLastSpeechAt = android.os.SystemClock.elapsedRealtime()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            jsError("ဒီဖုန်းမှာ အသံမှတ်စနစ် မရပါ။ စာရိုက်ပြီး သုံးပါ။")
            return
        }
        startRecognizer(lang)
    }

    private fun joinSpeech(a: String, b: String?): String {
        val t = b?.trim().orEmpty()
        if (t.isEmpty()) return a
        return if (a.isEmpty()) t else "$a $t"
    }

    private fun deliverAccumulated() {
        // Never lose the last partial words if the final segment
        // result has not arrived yet.
        val text = if (recogLastPartial.length > recogAccumulated.trim().length)
            recogLastPartial.trim() else recogAccumulated.trim()
        recogAccumulated = ""
        recogLastPartial = ""
        jsCall("__onSpeechResult", text)
    }

    private fun startRecognizer(lang: String) {
        if (recogUserStopped) return
        destroyRecognizer()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {
                recogLastSpeechAt = android.os.SystemClock.elapsedRealtime()
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val text = firstResult(partialResults)
                if (!text.isNullOrBlank()) {
                    recogConsecutiveErrors = 0
                    recogLastSpeechAt = android.os.SystemClock.elapsedRealtime()
                    recogLastPartial = joinSpeech(recogAccumulated, text)
                    jsCall("__onSpeechPartial", recogLastPartial)
                }
            }

            override fun onResults(results: Bundle?) {
                val seg = firstResult(results)
                if (!seg.isNullOrBlank()) {
                    recogLastSpeechAt = android.os.SystemClock.elapsedRealtime()
                }
                recogAccumulated = joinSpeech(recogAccumulated, seg)
                recogConsecutiveErrors = 0
                destroyRecognizer()
                if (recogUserStopped) {
                    deliverAccumulated()
                } else {
                    if (recogAccumulated.isNotBlank()) {
                        jsCall("__onSpeechPartial", recogAccumulated)
                    }
                    mainHandler.postDelayed({
                        if (!recogUserStopped) startRecognizer(lang)
                    }, 250)
                }
            }

            override fun onError(error: Int) {
                destroyRecognizer()
                if (recogUserStopped) {
                    deliverAccumulated()
                    return
                }
                val recoverable =
                    error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_NETWORK ||
                    error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_AUDIO
                if (recoverable && recogConsecutiveErrors < 30) {
                    recogConsecutiveErrors++
                    mainHandler.postDelayed({
                        if (!recogUserStopped) startRecognizer(lang)
                    }, 400)
                } else {
                    jsError(errorMessage(error))
                }
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                7000L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                7000L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                7000L
            )
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        mainHandler.removeCallbacks(silenceChecker)
        mainHandler.postDelayed(silenceChecker, 400)
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            destroyRecognizer()
            if (!recogUserStopped && recogConsecutiveErrors < 30) {
                recogConsecutiveErrors++
                mainHandler.postDelayed({
                    if (!recogUserStopped) startRecognizer(lang)
                }, 600)
            } else {
                jsError("အသံမှတ်စနစ် စလို့ မရပါ။ ထပ်နှိပ်ကြည့်ပါ။")
            }
        }
    }

    private fun firstResult(bundle: Bundle?): String? {
        return bundle
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "အသံ မကြားရပါ။ ထပ်ပြောကြည့်ပါ။"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "မိုက်ခရိုဖုန်း ခွင့်ပြုချက် မရပါ။ Settings မှာ ခွင့်ပြုပေးပါ။"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "အင်တာနက် ချိတ်ဆက်မှု စစ်ပေးပါ။"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "ခဏစောင့်ပြီး ထပ်နှိပ်ပါ။"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "ဒီဘာသာစကား အသံမှတ်စနစ် ဖုန်းမှာ မရပါ။ စာရိုက်ပြီး သုံးပါ။"
        SpeechRecognizer.ERROR_AUDIO ->
            "မိုက်ခရိုဖုန်း အသံ ဖမ်းလို့ မရပါ။ ထပ်စမ်းကြည့်ပါ။"
        else ->
            "အသံမှတ်တာ အဆင်မပြေပါ။ ထပ်စမ်းကြည့်ပါ။"
    }

    /**
     * User tapped stop: ask the recognizer to finish and deliver its
     * final result via onResults/onError. Do NOT cancel/destroy here —
     * that throws away the words just spoken. A delayed destroy is only
     * a safety net if no callback ever arrives.
     */
    private fun stopSpeech() {
        recogUserStopped = true
        val recognizer = speechRecognizer
        if (recognizer == null) {
            deliverAccumulated()
            return
        }
        try {
            recognizer.stopListening()
        } catch (e: Exception) {
            // Already stopped; the delayed deliver below cleans up.
        }
        mainHandler.postDelayed({
            if (speechRecognizer === recognizer) {
                destroyRecognizer()
                deliverAccumulated()
            }
        }, 2500)
    }

    /** Immediate teardown for pause/destroy/switching sessions. */
    private fun cancelSpeech() {
        recogUserStopped = true
        recogAccumulated = ""
        recogLastPartial = ""
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
    }

    private fun destroyRecognizer() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            speechRecognizer?.cancel()
        } catch (e: Exception) {
            // Ignore: destroy still runs.
        }
        try {
            speechRecognizer?.destroy()
        } catch (e: Exception) {
            // Ignore.
        }
        speechRecognizer = null
    }

    private fun jsCall(function: String, text: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.$function && window.$function(${JSONObject.quote(text)});",
                    null
                )
            }
        }
    }

    private fun jsError(message: String) {
        jsCall("__onSpeechError", message)
    }

    override fun onPause() {
        cancelSpeech()
        try {
            tts?.stop()
        } catch (e: Exception) {
            // Ignore.
        }
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        cancelSpeech()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            // Ignore.
        }
        tts = null
        ttsReady = false
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidSpeech")
            webView.destroy()
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
