package com.pinsave.app.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pinsave.app.R

/** Optional: lets the user sign in to their own Instagram account so private-ish/blocked posts can be read. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InstaLoginScreen(onResult: (String?) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val finished = remember { booleanArrayOf(false) }
    Dialog(onDismissRequest = { onResult(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = cs.background) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onResult(null) }) { Icon(painterResource(R.drawable.ic_close), "Close") }
                    Text("Log in to Instagram", fontWeight = FontWeight.Bold)
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        WebView(c).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    val ck = CookieManager.getInstance().getCookie("https://www.instagram.com")
                                    if (!finished[0] && ck != null && ck.contains("sessionid=")) {
                                        finished[0] = true
                                        onResult(ck)
                                    }
                                }
                            }
                            loadUrl("https://www.instagram.com/accounts/login/")
                        }
                    }
                )
            }
        }
    }
}
