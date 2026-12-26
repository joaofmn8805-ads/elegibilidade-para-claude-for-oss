package br.baixatudo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager

/** Mantém os downloads rodando com a tela apagada ou com outro app aberto. */
class Servico : Service() {
    private var trava: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        startForeground(1, aviso(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        ativo = this
        trava = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baixatudo:download").apply { acquire(6 * 3600_000L) }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        startForeground(1, aviso(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        ultimoId = id
        avisar(this, agora = true)
        return START_NOT_STICKY
    }

    private var ultimoId = 0

    override fun onDestroy() {
        ativo = null
        trava?.takeIf { it.isHeld }?.release()
    }

    companion object {
        private const val CANAL = "downloads"
        @Volatile private var ativo: Servico? = null
        @Volatile private var ultimo = 0L

        fun ligar(c: Context) { c.startForegroundService(Intent(c, Servico::class.java)) }

        fun avisar(c: Context, agora: Boolean = false) {
            val hora = System.currentTimeMillis()
            if (!agora && hora - ultimo < 1000) return
            ultimo = hora
            val s = ativo ?: return
            if (Fila.andamento().first == 0) s.stopSelf(s.ultimoId)
            else c.getSystemService(NotificationManager::class.java).notify(1, aviso(c))
        }

        private fun aviso(c: Context): Notification {
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CANAL, "Downloads", NotificationManager.IMPORTANCE_LOW))
            val (faltam, pct, titulo) = Fila.andamento()
            return Notification.Builder(c, CANAL).setSmallIcon(R.drawable.aviso)
                .setContentTitle(if (faltam > 1) "Baixando $faltam arquivos" else "Baixando $pct%")
                .setContentText(titulo).setProgress(100, pct, pct == 0).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, Principal::class.java), PendingIntent.FLAG_IMMUTABLE))
                .build()
        }
    }
}
