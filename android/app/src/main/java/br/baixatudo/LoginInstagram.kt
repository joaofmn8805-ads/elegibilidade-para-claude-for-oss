package br.baixatudo

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** Abre a página de login do próprio Instagram e guarda só os cookies da sessão. */
class LoginInstagram : Activity() {
    private lateinit var web: WebView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView, u: String) = conferir()
                override fun doUpdateVisitedHistory(v: WebView, u: String, r: Boolean) = conferir()
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { finish(); return true }
            }
            loadUrl("https://www.instagram.com/accounts/login/")
        }
        setContentView(web)
    }

    private fun conferir() {
        if (isFinishing) return
        val pares = CookieManager.getInstance().getCookie("https://www.instagram.com/").orEmpty()
            .split("; ").mapNotNull { c -> c.split("=", limit = 2).takeIf { it.size == 2 } }
        if (pares.none { it[0] == "sessionid" && it[1].isNotBlank() }) return
        val vence = System.currentTimeMillis() / 1000 + 90 * 86400
        Motor.cookies.writeText("# Netscape HTTP Cookie File\n" + pares.joinToString("") { (n, v) ->
            ".instagram.com\tTRUE\t/\tTRUE\t$vence\t$n\t$v\n"
        })
        CookieManager.getInstance().flush()
        Toast.makeText(this, "Instagram conectado", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() { web.destroy(); super.onDestroy() }
}
