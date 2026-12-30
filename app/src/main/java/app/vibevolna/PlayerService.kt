package app.vibevolna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.net.URL
import kotlin.concurrent.thread

/** Держит приложение активным в фоне и показывает плеер в уведомлении. */
class PlayerService : Service() {
    companion object {
        var instance: PlayerService? = null
        var control: ((String) -> Unit)? = null
        var title = ""
        var playing = false
        var position = 0L
        var duration = 0L
        var art = ""
        var defaultArt = 0
        private const val CHANNEL = "player"
        private const val ID = 1
    }

    private lateinit var session: MediaSession
    private lateinit var lock: PowerManager.WakeLock
    private var foreground = false
    private var cover: Bitmap? = null
    private var coverUrl = ""
    private var shown = ""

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
            override fun onSeekTo(pos: Long) {
                position = pos
                control?.invoke("seek:$pos")
                refresh()
            }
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

    /** Обложка грузится в отдельном потоке; пока её нет, показываем иконку приложения. */
    private fun loadCover() {
        if (art == coverUrl) return
        val url = art
        coverUrl = url
        cover = null
        if (!url.startsWith("https://")) return
        thread {
            val bitmap = try {
                URL(url).openConnection().apply { connectTimeout = 10000; readTimeout = 10000 }
                    .getInputStream().use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) {
                null
            }
            Handler(Looper.getMainLooper()).post {
                if (instance === this && coverUrl == url && bitmap != null) {
                    cover = bitmap
                    shown = ""
                    refresh()
                }
            }
        }
    }

    private fun picture(): Bitmap? = cover ?: BitmapFactory.decodeResource(resources, if (defaultArt != 0) defaultArt else R.drawable.ic_fg)

    fun refresh() {
        loadCover()
        // метаданные и уведомление обновляем, только когда что-то изменилось
        val key = "$title|$playing|$art|$duration|${cover != null}"
        val changed = key != shown
        shown = key
        if (changed) {
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "SoundClaude")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, picture())
                    .build()
            )
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                )
                .addCustomAction("close", "Закрыть", android.R.drawable.ic_menu_close_clear_cancel)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    position,
                    if (playing) 1f else 0f,
                    SystemClock.elapsedRealtime()
                )
                .build()
        )
        // не даём процессору засыпать, пока играет музыка
        if (playing) lock.acquire(6 * 60 * 60 * 1000L) else if (lock.isHeld) lock.release()

        if (foreground && !changed) return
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
            .setLargeIcon(picture())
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
