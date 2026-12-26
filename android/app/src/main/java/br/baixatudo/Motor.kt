package br.baixatudo

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class Falha(val erro: String, val detalhe: String? = null) : Exception(erro)

/** Roda o trabalhador.py com o Python, o yt-dlp e o ffmpeg que vêm dentro do APK. */
object Motor {
    private const val VERSAO_PY = "trabalhador.py"
    private lateinit var ctx: Context
    private val prefs by lazy { ctx.getSharedPreferences("motor", Context.MODE_PRIVATE) }
    private val pasta by lazy { File(ctx.noBackupFilesDir, "motor").apply { mkdirs() } }
    val cookies by lazy { File(ctx.noBackupFilesDir, "cookies.txt") }
    val versao: String? get() = prefs.getString("versao", null)
    @Volatile private var pronto = false

    fun ligar(c: Context) { ctx = c.applicationContext }

    /** Depois de pronto não espera ninguém, nem uma atualização em andamento. */
    fun preparar() { if (!pronto) prepararAgora() }

    @Synchronized
    private fun prepararAgora() {
        if (pronto) return
        try {
            YoutubeDL.init(ctx)
            FFmpeg.init(ctx)
            copiar(VERSAO_PY)
            // Ao instalar um APK novo, volta a usar o yt-dlp que veio nele.
            val instalado = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
            if (prefs.getLong("instalado", 0) != instalado || !ytdlp().exists()) {
                copiar("yt-dlp.zip")
                prefs.edit().putString("arquivo", "yt-dlp.zip").remove("versao").putLong("instalado", instalado).apply()
            }
            pasta.listFiles()?.filter { it.name.startsWith("yt-dlp") && it != ytdlp() }?.forEach { it.delete() }
            pronto = true
        } catch (e: Exception) {
            throw Falha("Não consegui preparar o app. Confira se há espaço livre no celular.", e.toString())
        }
        if (versao == null) runCatching { prefs.edit().putString("versao", perguntarVersao(ytdlp())).apply() }
    }

    private fun copiar(nome: String) =
        ctx.assets.open(nome).use { e -> File(pasta, nome).outputStream().use { e.copyTo(it) } }

    private fun ytdlp() = File(pasta, prefs.getString("arquivo", "yt-dlp.zip")!!)

    fun abrir(pedido: JSONObject, motor: File = ytdlp()): Process {
        val libs = ctx.applicationInfo.nativeLibraryDir
        val pacotes = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
        val py = File(pacotes, "python/usr")
        return ProcessBuilder("$libs/libpython.so", File(pasta, VERSAO_PY).path)
            .redirectError(File("/dev/null"))
            .apply {
                environment().putAll(mapOf(
                    "LD_LIBRARY_PATH" to "$py/lib:$pacotes/ffmpeg/usr/lib",
                    "SSL_CERT_FILE" to "$py/etc/tls/cert.pem",
                    "PYTHONHOME" to py.path, "HOME" to py.path,
                    "PYTHONPATH" to motor.path, "PYTHONDONTWRITEBYTECODE" to "1",
                    "TMPDIR" to ctx.cacheDir.path,
                    "PATH" to "${System.getenv("PATH")}:$libs",
                    "BT_FFMPEG" to "$libs/libffmpeg.so", "BT_QJS" to "$libs/libqjs.so"))
            }.start().also { p -> p.outputStream.use { it.write((pedido.toString() + "\n").toByteArray()) } }
    }

    /** Lê os eventos até o processo acabar e devolve o último que não é progresso. */
    fun acompanhar(p: Process, aoProgredir: (JSONObject) -> Unit = {}): JSONObject? {
        var fim: JSONObject? = null
        try {
            p.inputStream.bufferedReader().forEachLine {
                val e = runCatching { JSONObject(it) }.getOrNull() ?: return@forEachLine
                if (e.optString("tipo") == "progresso") aoProgredir(e) else fim = e
            }
        } catch (_: java.io.IOException) { /* cancelado */ }
        p.waitFor()
        return fim
    }

    /** O destroy() manda um SIGTERM, e o trabalhador derruba o ffmpeg junto com ele. */
    fun parar(p: Process) {
        p.destroy()
        thread { if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly() }
    }

    /** Cada processo usa a própria cópia, porque o yt-dlp regrava o arquivo ao terminar. */
    fun comCookies(pedido: JSONObject, bloco: (JSONObject) -> JSONObject?): JSONObject? {
        if (!cookies.exists()) return bloco(pedido)
        val copia = File.createTempFile("cookies", null, ctx.cacheDir)
        try {
            cookies.copyTo(copia, overwrite = true)
            return bloco(pedido.put("cookies", copia.path))
        } finally {
            copia.delete()
            pedido.remove("cookies")
        }
    }

    fun analisar(d: JSONObject): JSONObject {
        preparar()
        val r = comCookies(d.put("acao", "analisar")) { ped ->
            val p = abrir(ped)
            val relogio = thread { runCatching { if (!p.waitFor(4, TimeUnit.MINUTES)) parar(p) } }
            acompanhar(p).also { relogio.interrupt() }
        } ?: throw Falha("O site demorou demais para responder. Tente de novo.")
        if (r.optString("tipo") == "erro") throw Falha(r.getString("erro"), r.optString("detalhe"))
        return r
    }

    private fun perguntarVersao(motor: File): String {
        val p = abrir(JSONObject().put("acao", "versao"), motor)
        return acompanhar(p)?.takeIf { it.optString("tipo") == "versao" }?.getString("versao")
            ?: throw Falha("Essa versão do yt-dlp não funciona neste celular.")
    }

    fun atualizarSePreciso() {
        if (System.currentTimeMillis() - prefs.getLong("conferido", 0) > 86_400_000L) runCatching { atualizar() }
    }

    /** Baixa o yt-dlp mais novo para um arquivo à parte e só troca se ele funcionar. */
    @Synchronized
    fun atualizar(): JSONObject {
        preparar()
        val nova: String
        try {
            val c = URL("https://github.com/yt-dlp/yt-dlp/releases/latest").openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            nova = c.getHeaderField("Location")?.substringAfterLast("/tag/", "").orEmpty()
            c.disconnect()
            if (!Regex("[0-9.]+").matches(nova)) throw Falha("Não consegui conferir a versão mais nova. Tente mais tarde.")
            if (nova != versao) {
                val arq = File(pasta, "yt-dlp-$nova.zip")
                val b = URL("https://github.com/yt-dlp/yt-dlp/releases/download/$nova/yt-dlp").openConnection()
                b.connectTimeout = 10_000; b.readTimeout = 30_000
                b.getInputStream().use { e -> arq.outputStream().use { e.copyTo(it) } }
                try { perguntarVersao(arq) } catch (e: Exception) { arq.delete(); throw e }
                prefs.edit().putString("arquivo", arq.name).putString("versao", nova)
                    .putLong("conferido", System.currentTimeMillis()).apply()
                return JSONObject().put("versao", nova).put("nova", true)
            }
        } catch (e: java.io.IOException) {
            throw Falha("Não consegui atualizar. Confira a internet e tente de novo.", e.toString())
        }
        prefs.edit().putLong("conferido", System.currentTimeMillis()).apply()
        return JSONObject().put("versao", nova).put("nova", false)
    }
}
