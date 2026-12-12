package io.github.batatinha.pestana.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.R
import io.github.batatinha.pestana.Source

/**
 * A site asks the person to show they are human (see [Source.Challenge]):
 * first a question, then the site's own page in the app. Its cookie lands in
 * the WebView's store, which the app's requests send, so the site answers the
 * app again; what failed for want of it is loaded again.
 */
@Composable
fun SiteCheck(state: AppState) {
    val c = Source.challenge ?: return
    val t = LocalReading.current
    var open by remember(c) { mutableStateOf(false) }
    val name = c.site.label
    if (!open) {
        AlertDialog(
            onDismissRequest = { Source.dismissChallenge() },
            containerColor = t.surface,
            title = { Text(stringResource(R.string.site_check_title, name), color = t.text) },
            text = { Text(stringResource(R.string.site_check_text, name), color = t.muted) },
            confirmButton = { TextButton(onClick = { open = true }) { Text(stringResource(R.string.site_check_open), color = t.chord) } },
            dismissButton = { TextButton(onClick = { Source.dismissChallenge() }) { Text(stringResource(R.string.not_now), color = t.text) } },
        )
        return
    }
    val done = stringResource(R.string.site_check_done, name)
    Dialog(onDismissRequest = { Source.dismissChallenge() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var loading by remember { mutableStateOf(true) }
        Column(Modifier.fillMaxSize().background(t.bg).statusBarsPadding().navigationBarsPadding()) {
            TopBar(stringResource(R.string.site_check_title, name), stringResource(R.string.site_check_subtitle), onBack = { Source.dismissChallenge() })
            Box(Modifier.fillMaxWidth()) { if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.bg) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx -> checkView(ctx, c, onLoading = { loading = it }) { state.toast = done; Source.passed(c.site) } },
                onRelease = { it.stopLoading(); it.destroy() },
            )
        }
    }
}

/** Still the check (a captcha on the page), or the site itself. */
private const val STILL_CHECKING = """(function(){
  var t=document.title||'', h=document.documentElement.outerHTML;
  var check=/quick check|just a moment|attention required|verify you are human/i.test(t)
    || h.indexOf('grecaptcha.render')>=0 || h.indexOf('challenges.cloudflare.com')>=0 || h.indexOf('hcaptcha.com/1/api.js')>=0;
  return check?'check':'ok';
})()"""

@SuppressLint("SetJavaScriptEnabled")
private fun checkView(ctx: android.content.Context, c: Source.Challenge, onLoading: (Boolean) -> Unit, onPassed: () -> Unit): WebView {
    val wv = WebView(ctx)
    val cookies = CookieManager.getInstance()
    cookies.setAcceptCookie(true)
    // reCAPTCHA and its kin run from Google's or Cloudflare's own domains.
    cookies.setAcceptThirdPartyCookies(wv, true)
    wv.settings.javaScriptEnabled = true
    wv.settings.domStorageEnabled = true
    val host = runCatching { java.net.URL(c.url).host }.getOrDefault("")
    var passed = false
    wv.webViewClient = object : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) = onLoading(true)
        override fun onPageFinished(view: WebView, url: String) {
            onLoading(false)
            if (passed || runCatching { java.net.URL(url).host }.getOrNull() != host) return
            view.evaluateJavascript(STILL_CHECKING) { v ->
                if (v == "\"ok\"" && !passed) { passed = true; onPassed() }
            }
        }
    }
    wv.loadUrl(c.url)
    return wv
}
