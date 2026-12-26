package br.baixatudo

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baixa de verdade dentro do Android e confere o arquivo salvo.
 * Antes, sirva um "filme.mp4" de 40 s no computador: python3 -m http.server 8099
 */
class FluxoTest {
    private val url = "http://10.0.2.2:8099/filme.mp4"
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun baixar(modo: String, formato: String, cancelar: Boolean = false): JSONObject {
        Fila.criar(JSONObject().put("modo", modo).put("formato", formato).put("corte_exato", true)
            .put("trechos", JSONArray().put(JSONObject().put("inicio", 7).put("fim", if (cancelar) 39 else 10)))
            .put("itens", JSONArray().put(JSONObject().put("url", url).put("titulo", "teste $formato"))))
        while (true) {
            val t = Fila.listar().getJSONObject(0)
            if (cancelar && t.getString("etapa").contains("trecho")) {
                Fila.acao(JSONObject().put("acao", "cancelar").put("id", t.getString("id")))
                Thread.sleep(8000)
                return Fila.listar().getJSONObject(0)
            }
            if (t.getString("estado") !in listOf("fila", "baixando")) return t
            Thread.sleep(300)
        }
    }

    private fun conferir(t: JSONObject, pasta: String) {
        assertEquals(t.toString(), "pronto", t.getString("estado"))
        val uri = android.net.Uri.parse(t.getJSONArray("arquivos").getString(0))
        ctx.contentResolver.query(uri, arrayOf("relative_path", "_size"), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("$pasta/Baixa Tudo/", it.getString(0))
            assertTrue(it.getLong(1) > 10_000)
        }
        val m = android.media.MediaMetadataRetriever().apply { setDataSource(ctx, uri) }
        val ms = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        assertTrue("durou $ms ms", ms in 2700..3400)
    }

    @Test fun a_analisa() {
        val r = Motor.analisar(JSONObject().put("url", url))
        assertEquals("analise", r.getString("tipo"))
        assertTrue(Motor.versao.orEmpty(), Motor.versao.orEmpty().startsWith("20"))
    }

    @Test fun a_analisa_e_baixa_com_login() {
        Motor.cookies.writeText("# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t4102444800\tsessionid\tteste%3A1\n")
        try {
            assertEquals("analise", Motor.analisar(JSONObject().put("url", url)).getString("tipo"))
            conferir(baixar("audio", "m4a"), "Music")
        } finally {
            Motor.cookies.delete()
        }
        assertTrue(ctx.cacheDir.list()!!.none { it.startsWith("cookies") })
    }

    @Test fun b_video() = conferir(baixar("video", "mp4"), "Movies")
    @Test fun c_audio() = conferir(baixar("audio", "mp3"), "Music")

    @Test fun d_cancela() {
        assertEquals("cancelado", baixar("video", "webm", cancelar = true).getString("estado"))
        val vivos = Runtime.getRuntime().exec(arrayOf("ps", "-A")).inputStream.bufferedReader().readText()
        assertTrue(vivos, !vivos.contains("libffmpeg") && !vivos.contains("libpython"))
    }
}
