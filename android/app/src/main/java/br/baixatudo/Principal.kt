package br.baixatudo

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Motor.ligar(this)
        Fila.ligar(this)
        thread { runCatching { Motor.preparar(); Motor.atualizarSePreciso() } }
    }
}

/** A tela é o index.html dos assets. Esta classe liga os botões dele ao Android. */
class Principal : Activity() {
    private lateinit var web: WebView
    private var carregada = false
    private var linkPendente: String? = null
    private val pool = Executors.newCachedThreadPool()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.fundo))
            settings.javaScriptEnabled = true
            settings.allowContentAccess = false
            isVerticalScrollBarEnabled = false
            webViewClient = object : WebViewClient() {
                // A ponte só existe para a página do app: links de fora abrem no navegador.
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                    return true
                }

                override fun onPageFinished(v: WebView, u: String) { carregada = true; entregarLink() }

                // Com pouca memória o Android derruba a página: monta a tela de novo. Os downloads seguem.
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    recreate()
                    return true
                }
            }
            addJavascriptInterface(Ponte(), "Ponte")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(web)
        if (b == null) lerLink(intent)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); lerLink(i) }

    private fun lerLink(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        linkPendente = acharLink(i.getStringExtra(Intent.EXTRA_TEXT))
        entregarLink()
    }

    private fun acharLink(t: String?) = t?.let { Regex("https?://\\S+").find(it)?.value }

    private fun entregarLink() {
        val u = linkPendente ?: return
        if (!carregada) return
        linkPendente = null
        web.evaluateJavascript("receberLink(${JSONObject.quote(u)})", null)
    }

    @Deprecated("Basta para esta tela")
    override fun onBackPressed() {
        web.evaluateJavascript("voltar()") { if (it != "true") moveTaskToBack(true) }
    }

    override fun onDestroy() { web.destroy(); pool.shutdown(); super.onDestroy() }

    inner class Ponte {
        @JavascriptInterface
        fun chamar(n: Int, rota: String, dados: String) {
            pool.execute {
                var deu = true
                val r = try {
                    atender(rota, JSONObject(dados))
                } catch (e: Falha) {
                    deu = false; JSONObject().put("erro", e.erro).put("detalhe", e.detalhe)
                } catch (e: Exception) {
                    deu = false; JSONObject().put("erro", "Algo falhou aqui dentro. Tente de novo.").put("detalhe", e.toString())
                }
                runOnUiThread { if (!isDestroyed) web.evaluateJavascript("resposta($n,$deu,$r)", null) }
            }
        }
    }

    private fun atender(rota: String, d: JSONObject): JSONObject {
        when (rota) {
            "estado" -> return JSONObject().put("tarefas", Fila.listar())
                .put("config", JSONObject().put("instagram", Motor.cookies.exists()).put("versao", Motor.versao))
            "analisar" -> return Motor.analisar(d)
            "atualizar" -> return Motor.atualizar()
            "baixar" -> Fila.criar(d)
            "tarefa" -> Fila.acao(d)
            "colar" -> {
                var t: String? = null
                val pronto = java.util.concurrent.CountDownLatch(1)
                runOnUiThread {
                    t = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(this)?.toString()
                    pronto.countDown()
                }
                pronto.await()
                // Vários links copiados juntos continuam valendo.
                return JSONObject().put("texto", Regex("https?://\\S+").findAll(t.orEmpty()).joinToString(" ") { it.value })
            }
            "entrar" -> runOnUiThread { startActivity(Intent(this, LoginInstagram::class.java)) }
            "sair" -> {
                Motor.cookies.delete()
                runOnUiThread { CookieManager.getInstance().removeAllCookies(null) }
            }
            else -> throw Falha("Não existe.")
        }
        return JSONObject()
    }
}
