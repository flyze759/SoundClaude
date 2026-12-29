package app.vibevolna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager

/** Держит приложение активным в фоне и показывает плеер в уведомлении. */
class PlayerService : Service() {
    companion object {
        var instance: PlayerService? = null
        var control: ((String) -> Unit)? = null
        var title = ""
        var playing = false
        private const val CHANNEL = "player"
        private const val ID = 1
    }

    private lateinit var session: MediaSession
    private lateinit var lock: PowerManager.WakeLock
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Плеер", NotificationManager.IMPORTANCE_LOW)
        )
        session = MediaSession(this, "SoundClaude")
        // кнопки гарнитуры и системной шторки
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { control?.invoke("play") }
            override fun onPause() { control?.invoke("pause") }
            override fun onSkipToNext() { control?.invoke("next") }
            override fun onSkipToPrevious() { control?.invoke("prev") }
            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == "close") close()
            }
        })
        session.isActive = true
        lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SoundClaude:player")
        lock.setReferenceCounted(false)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refresh()
        when (val action = intent?.action) {
            "prev", "toggle", "next" -> control?.invoke(action)
            "close" -> close()
        }
        return START_NOT_STICKY
    }

    fun refresh() {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "SoundClaude")
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .addCustomAction("close", "Закрыть", android.R.drawable.ic_menu_close_clear_cancel)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    1f
                )
                .build()
        )
        // не даём процессору засыпать, пока играет музыка
        if (playing) lock.acquire(6 * 60 * 60 * 1000L) else if (lock.isHeld) lock.release()

        val notification = build()
        if (foreground) {
            getSystemService(NotificationManager::class.java).notify(ID, notification)
        } else {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(ID, notification)
            }
            foreground = true
        }
    }

    private fun button(icon: Int, label: String, action: String): Notification.Action {
        val intent = PendingIntent.getService(
            this, action.hashCode(), Intent(this, PlayerService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(Icon.createWithResource(this, icon), label, intent).build()
    }

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText("SoundClaude")
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(button(android.R.drawable.ic_media_previous, "Назад", "prev"))
            .addAction(
                button(
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (playing) "Пауза" else "Играть", "toggle"
                )
            )
            .addAction(button(android.R.drawable.ic_media_next, "Дальше", "next"))
            .addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "Закрыть", "close"))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun close() {
        control?.invoke("pause")
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
    }

    override fun onDestroy() {
        if (lock.isHeld) lock.release()
        session.release()
        instance = null
        super.onDestroy()
    }
}
