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
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private var speechRecognizer: SpeechRecognizer? = null
    private var pendingLang: String? = null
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

    private fun beginRecognition(lang: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            jsError("ဒီဖုန်းမှာ အသံမှတ်စနစ် မရပါ။ စာရိုက်ပြီး သုံးပါ။")
            return
        }
        // Destroy any previous recognizer so a busy one never blocks a new session.
        destroyRecognizer()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val text = firstResult(partialResults)
                if (!text.isNullOrBlank()) {
                    jsCall("__onSpeechPartial", text)
                }
            }

            override fun onResults(results: Bundle?) {
                val text = firstResult(results)
                destroyRecognizer()
                if (text.isNullOrBlank()) {
                    jsError("အသံ မကြားရပါ။ ထပ်ပြောကြည့်ပါ။")
                } else {
                    jsCall("__onSpeechResult", text)
                }
            }

            override fun onError(error: Int) {
                destroyRecognizer()
                jsError(errorMessage(error))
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
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            destroyRecognizer()
            jsError("အသံမှတ်စနစ် စလို့ မရပါ။ ထပ်နှိပ်ကြည့်ပါ။")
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
        val recognizer = speechRecognizer ?: return
        try {
            recognizer.stopListening()
        } catch (e: Exception) {
            // Already stopped; the delayed destroy below cleans up.
        }
        mainHandler.postDelayed({
            if (speechRecognizer === recognizer) destroyRecognizer()
        }, 4000)
    }

    /** Immediate teardown for pause/destroy/switching sessions. */
    private fun cancelSpeech() {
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
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        cancelSpeech()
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
