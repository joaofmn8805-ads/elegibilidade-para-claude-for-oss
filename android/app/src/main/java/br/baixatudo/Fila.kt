package br.baixatudo

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class Tarefa(val id: String, val titulo: String, val pedido: JSONObject) {
    var estado = "fila"
    var dados = JSONObject().put("pct", 0).put("etapa", "Na fila")
    var detalhe: String? = null
    var proc: Process? = null
    var arquivos = listOf<Pair<Uri, String>>()
    var tamanho = 0L
    val viva get() = estado == "fila" || estado == "baixando"
}

/** Guarda os downloads, roda dois por vez e salva o resultado na Galeria ou em Música. */
object Fila {
    private lateinit var ctx: Context
    private val tarefas = LinkedHashMap<String, Tarefa>()
    private val pool = Executors.newFixedThreadPool(2)
    private val raiz by lazy { File(ctx.noBackupFilesDir, "baixando") }

    fun ligar(c: Context) {
        ctx = c.applicationContext
        raiz.deleteRecursively() // sobras de quando o app foi fechado no meio
    }

    @Synchronized
    fun criar(d: JSONObject) {
        val itens = d.getJSONArray("itens")
        d.remove("itens")
        for (n in 0 until itens.length()) {
            val i = itens.getJSONObject(n)
            val id = UUID.randomUUID().toString()
            val pasta = File(raiz, id)
            val p = JSONObject(d.toString()).put("acao", "baixar").put("url", i.getString("url"))
                .put("indice", i.opt("indice")).put("pasta", File(pasta, "pronto").path).put("temp", File(pasta, "temp").path)
            tarefas[id] = Tarefa(id, i.optString("titulo", i.getString("url")), p)
            pool.execute { executar(id) }
        }
        Servico.ligar(ctx)
    }

    private fun executar(id: String) {
        val t = synchronized(this) { tarefas[id]?.takeIf { it.estado == "fila" }?.also { it.estado = "baixando" } } ?: return
        var fim: JSONObject? = null
        var falha: Falha? = null
        try {
            Motor.preparar()
            fim = Motor.comCookies(t.pedido) { ped ->
                val p = synchronized(this) { if (!t.viva) null else Motor.abrir(ped).also { t.proc = it } }
                p?.let { Motor.acompanhar(it) { e -> synchronized(this) { if (t.viva) t.dados = e }; Servico.avisar(ctx) } }
            }
            if (t.viva) when (fim?.optString("tipo")) {
                "pronto" -> {
                    val arqs = fim.getJSONArray("arquivos")
                    val salvos = (0 until arqs.length()).map { salvar(File(arqs.getString(it)), t.pedido.getString("modo")) }
                    synchronized(this) {
                        t.arquivos = salvos; t.tamanho = fim.getLong("tamanho")
                        t.dados = JSONObject().put("pct", 100).put("etapa", "Pronto"); t.estado = "pronto"
                    }
                }
                "erro" -> falha = Falha(fim.getString("erro"), fim.optString("detalhe"))
                else -> falha = Falha("O download parou de repente. Tente de novo.")
            }
        } catch (e: Falha) {
            falha = e
        } catch (e: Exception) {
            falha = Falha("Não consegui salvar o arquivo. Confira se há espaço livre no celular.", e.toString())
        }
        synchronized(this) {
            t.proc = null
            if (falha != null && t.viva) {
                t.estado = "erro"; t.detalhe = falha.detalhe
                t.dados = JSONObject().put("pct", t.dados.optDouble("pct", 0.0)).put("etapa", falha.erro)
            }
            // No erro guarda o que já veio, para "Tentar de novo" continuar.
            if (t.estado == "pronto" || t.estado == "cancelado") File(raiz, id).deleteRecursively()
        }
        Servico.avisar(ctx, agora = true)
    }

    private val TIPOS = mapOf("mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "mov" to "video/quicktime",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "opus" to "audio/ogg", "ogg" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/x-wav")

    private fun salvar(f: File, modo: String): Pair<Uri, String> {
        val audio = modo == "audio"
        val tipo = TIPOS[f.extension.lowercase()] ?: "application/octet-stream"
        val certo = tipo.startsWith(if (audio) "audio/" else "video/")
        val v = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val (colecao, pasta) = when {
            certo && audio -> MediaStore.Audio.Media.getContentUri(v) to "Music"
            certo -> MediaStore.Video.Media.getContentUri(v) to "Movies"
            else -> MediaStore.Downloads.getContentUri(v) to "Download"
        }
        val valores = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, tipo)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$pasta/Baixa Tudo")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(colecao, valores) ?: error("sem lugar para salvar")
        try {
            cr.openOutputStream(uri)!!.use { s -> f.inputStream().use { it.copyTo(s, 1 shl 20) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
        f.delete()
        return uri to tipo
    }

    @Synchronized
    fun acao(d: JSONObject) {
        val acao = d.getString("acao")
        if (acao == "limpar") {
            tarefas.values.filter { !it.viva && it.proc == null }.forEach { tarefas.remove(it.id); File(raiz, it.id).deleteRecursively() }
            return
        }
        val t = tarefas[d.getString("id")] ?: throw Falha("Esse download não está mais na lista.")
        when (acao) {
            "cancelar" -> if (t.viva) {
                t.estado = "cancelado"
                t.dados = JSONObject().put("pct", t.dados.optDouble("pct", 0.0)).put("etapa", "Cancelado")
                t.proc?.let { Motor.parar(it) }
                Servico.avisar(ctx, agora = true)
            }
            "repetir" -> if (!t.viva) {
                if (t.proc != null) throw Falha("Ainda estou cancelando. Tente em um segundo.")
                t.estado = "fila"; t.detalhe = null
                t.dados = JSONObject().put("pct", 0).put("etapa", "Na fila")
                pool.execute { executar(t.id) }
                Servico.ligar(ctx)
            }
            "abrir", "compartilhar" -> if (t.arquivos.isNotEmpty()) mostrar(t, acao == "abrir")
        }
    }

    private fun mostrar(t: Tarefa, abrir: Boolean) {
        val (uri, tipo) = t.arquivos[0]
        val i = when {
            abrir -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, tipo)
            t.arquivos.size == 1 -> Intent(Intent.ACTION_SEND).setType(tipo).putExtra(Intent.EXTRA_STREAM, uri)
            else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType(tipo)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(t.arquivos.map { it.first }))
        }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            ctx.startActivity(Intent.createChooser(i, if (abrir) "Abrir com" else "Compartilhar")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            throw Falha("Não achei um app para abrir esse arquivo.", e.toString())
        }
    }

    @Synchronized
    fun listar() = JSONArray(tarefas.values.reversed().map { t ->
        JSONObject(t.dados.toString()).put("id", t.id).put("titulo", t.titulo).put("estado", t.estado)
            .put("detalhe", t.detalhe).put("formato", t.pedido.getString("formato")).put("tamanho", t.tamanho)
            .put("trechos", t.pedido.optJSONArray("trechos")?.length() ?: 0)
            .put("arquivos", JSONArray(t.arquivos.map { it.first.toString() }))
    })

    /** Quantos faltam e a média do progresso, para a notificação. */
    @Synchronized
    fun andamento(): Triple<Int, Int, String> {
        val vivas = tarefas.values.filter { it.viva }
        val atual = vivas.firstOrNull { it.estado == "baixando" } ?: vivas.firstOrNull()
        return Triple(vivas.size, atual?.dados?.optDouble("pct", 0.0)?.toInt() ?: 0, atual?.titulo ?: "")
    }
}
