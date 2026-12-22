package ru.pavellysov.carplaywelcome

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import java.time.LocalDateTime
import java.time.LocalTime

const val KEY_CONFIGURED = "configured"
const val KEY_DELAY_MINUTES = "delay_minutes"
const val KEY_LOG = "log"
const val KEY_LAST_DIAGNOSTIC = "last_diagnostic"
const val KEY_LAST_DIAGNOSTIC_AT = "last_diagnostic_at"

private const val KEY_LAST_GREETING_AT = "last_greeting_at"
private const val CHANNEL_ID = "monitoring"
private const val NOTIFICATION_ID = 1

fun preferences(context: Context) = context.getSharedPreferences("welcome", Context.MODE_PRIVATE)

class WelcomeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private var pending: Sound? = null
    private var pendingAutomatic = false
    private var phoneIdle = true
    private var telephonyCallback: TelephonyCallback? = null
    @Suppress("DEPRECATION") private var phoneStateListener: PhoneStateListener? = null
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private var monitoringStarted = false

    private val playAfterDelay = Runnable {
        if (powerManager.isInteractive && automaticGreetingAllowed()) {
            playWhenCallEnds(greetingFor(LocalTime.now()), automatic = true)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    cancelAutomaticGreeting()
                    log("Магнитола перешла в неактивное состояние")
                }
                Intent.ACTION_SCREEN_ON -> {
                    log("Магнитола активна: запуск сценария")
                    scheduleAutomaticGreeting()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, notification())
        registerPhoneListener()
        when (intent?.action) {
            ACTION_TEST -> playWhenCallEnds(greetingFor(LocalTime.now()))
            ACTION_DIAGNOSTIC -> intent.getStringExtra(EXTRA_DIAGNOSTIC)?.let { name ->
                DiagnosticEvent.values().firstOrNull { it.name == name }?.let(::playDiagnostic)
            }
            ACTION_BOOT, ACTION_DELAY_CHANGED -> {
                monitoringStarted = true
                scheduleAutomaticGreeting()
            }
            else -> if (!monitoringStarted) {
                monitoringStarted = true
                scheduleAutomaticGreeting()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(screenReceiver)
        val manager = getSystemService(TelephonyManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) telephonyCallback?.let(manager::unregisterTelephonyCallback)
        else phoneStateListener?.let { manager.listen(it, PhoneStateListener.LISTEN_NONE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun automaticGreetingAllowed() = canPlayAutomaticGreeting(
        preferences(this).getLong(KEY_LAST_GREETING_AT, 0L),
        System.currentTimeMillis()
    )

    private fun cancelAutomaticGreeting() {
        handler.removeCallbacks(playAfterDelay)
        if (pendingAutomatic) {
            pending = null
            pendingAutomatic = false
        }
    }

    private fun scheduleAutomaticGreeting() {
        cancelAutomaticGreeting()
        if (!powerManager.isInteractive) return
        if (!automaticGreetingAllowed()) {
            log("Приветствие пропущено: с последнего запуска прошло меньше часа")
            return
        }
        val minutes = preferences(this).getInt(KEY_DELAY_MINUTES, 1)
        handler.postDelayed(playAfterDelay, minutes * 60_000L)
        log("Запуск по таймеру: ожидание $minutes мин.")
    }

    private fun registerPhoneListener() {
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(TelephonyManager::class.java)
        phoneIdle = manager.callState == TelephonyManager.CALL_STATE_IDLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (telephonyCallback != null) return
            telephonyCallback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = onPhoneStateChanged(state)
            }
            manager.registerTelephonyCallback(mainExecutor, telephonyCallback!!)
        } else {
            if (phoneStateListener != null) return
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = onPhoneStateChanged(state)
            }
            phoneStateListener = listener
            @Suppress("DEPRECATION") manager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        }
    }

    private fun onPhoneStateChanged(state: Int) {
        phoneIdle = state == TelephonyManager.CALL_STATE_IDLE
        if (phoneIdle) pending?.let { sound ->
            val automatic = pendingAutomatic
            pending = null
            pendingAutomatic = false
            play(sound, automatic)
        }
    }

    private fun playWhenCallEnds(sound: Sound, automatic: Boolean = false) {
        if (automatic && pending != null && !pendingAutomatic) {
            log("Приветствие пропущено: другая фраза ждёт завершения звонка")
            return
        }
        if (phoneIdle) play(sound, automatic) else {
            pending = sound
            pendingAutomatic = automatic
            log("Фраза ждёт завершения звонка")
        }
    }

    private fun playDiagnostic(event: DiagnosticEvent) {
        val prefs = preferences(this)
        val now = System.currentTimeMillis()
        if (event.severity != Severity.CRITICAL &&
            prefs.getString(KEY_LAST_DIAGNOSTIC, null) == event.name &&
            now - prefs.getLong(KEY_LAST_DIAGNOSTIC_AT, 0) < DIAGNOSTIC_REPEAT_DELAY_MS
        ) {
            log("Повтор диагностического события пропущен: ${event.name}")
            return
        }
        prefs.edit().putString(KEY_LAST_DIAGNOSTIC, event.name).putLong(KEY_LAST_DIAGNOSTIC_AT, now).apply()
        log("Диагностическое событие: ${event.name}")
        playWhenCallEnds(event.sound)
    }

    private fun play(sound: Sound, automatic: Boolean) {
        if (automatic && (!powerManager.isInteractive || !automaticGreetingAllowed())) return
        val resource = resources.getIdentifier(sound.rawName, "raw", packageName)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            log("Не удалось получить audio focus")
            return
        }
        val player = MediaPlayer.create(this, resource, attributes, 0)
        if (player == null) {
            audioManager.abandonAudioFocusRequest(request)
            log("Не удалось открыть дорожку: ${sound.rawName}")
            return
        }
        player.apply {
            setOnErrorListener { failed, what, extra ->
                log("Ошибка плеера: $what, $extra (${sound.rawName})")
                failed.release()
                audioManager.abandonAudioFocusRequest(request)
                true
            }
            setOnCompletionListener { player ->
                player.release()
                audioManager.abandonAudioFocusRequest(request)
                log("Воспроизведено: ${sound.rawName}")
            }
            start()
            if (automatic) {
                preferences(this@WelcomeService).edit()
                    .putLong(KEY_LAST_GREETING_AT, System.currentTimeMillis()).apply()
            }
            val routeName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) routedDevice?.productName else null
            log("Начато: ${sound.rawName}; аудиовыход: ${routeName ?: "не определён"}")
        }
    }

    private fun log(message: String) {
        val entry = "${LocalDateTime.now()}: $message"
        val entries = (preferences(this).getString(KEY_LOG, "")!!.lines().filter { it.isNotBlank() } + entry).takeLast(20)
        preferences(this).edit().putString(KEY_LOG, entries.joinToString("\n")).apply()
    }

    private fun notification(): Notification = Notification.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setContentTitle("AI イゴール включён")
        .setContentText("Автоматическое приветствие включено")
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "AI イゴール", NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        const val ACTION_BOOT = "ru.pavellysov.carplaywelcome.BOOT"
        const val ACTION_DELAY_CHANGED = "ru.pavellysov.carplaywelcome.DELAY_CHANGED"
        const val ACTION_TEST = "ru.pavellysov.carplaywelcome.TEST"
        const val ACTION_DIAGNOSTIC = "ru.pavellysov.carplaywelcome.DIAGNOSTIC"
        const val EXTRA_DIAGNOSTIC = "diagnostic"
        private const val DIAGNOSTIC_REPEAT_DELAY_MS = 10 * 60_000L

        fun start(context: Context, action: String? = null) {
            val intent = Intent(context, WelcomeService::class.java).also { it.action = action }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun startDiagnostic(context: Context, event: DiagnosticEvent) {
            val intent = Intent(context, WelcomeService::class.java)
                .setAction(ACTION_DIAGNOSTIC)
                .putExtra(EXTRA_DIAGNOSTIC, event.name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
