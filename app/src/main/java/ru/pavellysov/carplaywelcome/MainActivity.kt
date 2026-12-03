package ru.pavellysov.carplaywelcome

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var deviceSpinner: Spinner
    private lateinit var bluetoothCard: LinearLayout
    private lateinit var modeSubtitle: TextView
    private lateinit var bluetoothPermission: Button
    private lateinit var bluetoothStatus: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private lateinit var checkButton: Button
    private var availableUpdate: UpdateInfo? = null
    private var updateBusy = false
    private var devices: List<BluetoothDevice> = emptyList()
    private val connectedAddresses = mutableSetOf<String>()
    private var profileGeneration = 0
    private var profilesChecked = 0
    private var profileCheckTimedOut = false
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { loadDevices() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = preferences(this)
        prefs.edit().putBoolean(KEY_CONFIGURED, true).apply()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BLACK)
            setPadding(dp(16), dp(18), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(BLACK); addView(root) }

        root.addView(label("AI イゴール", 28, Color.WHITE, true))
        root.addView(label("Голосовой ассистент магнитолы", 14, MUTED), margin(top = 2, bottom = 18))

        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }
        val settingsColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val audioColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val logColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val updateColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pages = listOf(settingsColumn, audioColumn, logColumn, updateColumn)
        val tabButtons = mutableListOf<Button>()
        listOf("Настройки", "Проверка", "Журнал", "Обновления").forEachIndexed { index, title ->
            val button = action(title, DARK, Color.WHITE) {
                pages.forEachIndexed { pageIndex, page -> page.visibility = if (index == pageIndex) View.VISIBLE else View.GONE }
                tabButtons.forEachIndexed { buttonIndex, tab ->
                    tab.background = rounded(if (index == buttonIndex) ORANGE else DARK)
                    tab.setTextColor(if (index == buttonIndex) BLACK else Color.WHITE)
                    tab.isSelected = index == buttonIndex
                }
                if (index == 2) logView.text = preferences(this).getString(KEY_LOG, "")?.ifBlank { "Пока нет событий" }
                scroll.smoothScrollTo(0, 0)
            }
            if (index == 0) { button.background = rounded(ORANGE); button.setTextColor(BLACK); button.isSelected = true }
            tabButtons.add(button)
            tabs.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        }
        root.addView(tabs, margin(bottom = 14))
        pages.forEachIndexed { index, page -> columns.addView(page, margin()); page.visibility = if (index == 0) View.VISIBLE else View.GONE }
        root.addView(columns, LinearLayout.LayoutParams(
            minOf(dp(850), dp(resources.configuration.screenWidthDp - 32)),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val mode = Switch(this).apply {
            isChecked = prefs.getBoolean(KEY_BLUETOOTH_MODE, true)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.rgb(0, 82, 57), Color.rgb(75, 38, 20))
            )
            setTextColor(BLACK)
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
        }
        modeSubtitle = label("", 13, Color.rgb(77, 38, 8))
        val delay = Spinner(this).apply {
            adapter = spinnerAdapter((1..5).map { "$it мин." })
            setSelection(prefs.getInt(KEY_DELAY_MINUTES, 1) - 1)
            onItemSelectedListener = simpleSelection { position ->
                val minutes = position + 1
                if (prefs.getInt(KEY_DELAY_MINUTES, 1) != minutes) {
                    prefs.edit().putInt(KEY_DELAY_MINUTES, minutes).apply()
                    WelcomeService.start(this@MainActivity)
                }
            }
        }
        settingsColumn.addView(card(ORANGE) {
            addView(label("СЦЕНАРИЙ ЗАПУСКА", 11, Color.rgb(92, 43, 8), true))
            addView(mode, margin(top = 8))
            addView(modeSubtitle, margin(top = 2, bottom = 12))
            addView(label("ЗАДЕРЖКА ПЕРЕД ПРИВЕТСТВИЕМ", 11, Color.rgb(92, 43, 8), true))
            addView(delay, margin(top = 4))
        }, margin(bottom = 10))

        bluetoothPermission = action("Разрешить Bluetooth", DARK, Color.WHITE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (preferences(this).getBoolean("bluetooth_denied", false) && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                } else requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), BLUETOOTH_REQUEST)
            }
        }
        deviceSpinner = Spinner(this).apply {
            onItemSelectedListener = simpleSelection { position ->
                devices.getOrNull(position)?.let {
                    if (prefs.getString(KEY_BLUETOOTH_ADDRESS, null) != it.address) {
                        prefs.edit().putString(KEY_BLUETOOTH_ADDRESS, it.address).apply()
                        WelcomeService.start(this@MainActivity)
                    }
                    updateBluetoothStatus()
                }
            }
        }
        bluetoothStatus = label("", 15, BLACK, true)
        bluetoothCard = card(YELLOW) {
            addView(label("BLUETOOTH", 11, Color.rgb(91, 73, 0), true))
            addView(label("Выберите телефон для отслеживания подключения", 15, BLACK, true), margin(top = 7, bottom = 8))
            addView(bluetoothPermission)
            addView(deviceSpinner, margin(top = 8))
            addView(bluetoothStatus, margin(top = 8))
            addView(action("Обновить список устройств", Color.TRANSPARENT, BLACK) { loadDevices() }, margin(top = 4))
        }
        settingsColumn.addView(bluetoothCard, margin(bottom = 10))

        audioColumn.addView(card(CYAN) {
            addView(label("АУДИО-СЦЕНАРИИ", 11, Color.rgb(44, 83, 86), true))
            addView(label("Утро • день • вечер • ночь", 18, BLACK, true), margin(top = 7))
            addView(label("Приветствия, Bluetooth и 37 диагностических сообщений", 13, Color.rgb(30, 63, 67)), margin(top = 4))
        }, margin(bottom = 10))

        audioColumn.addView(action("▶  Проверить фразу для текущего времени", GREEN, Color.WHITE) {
            WelcomeService.start(this@MainActivity, WelcomeService.ACTION_TEST)
        }, margin(bottom = 10))
        audioColumn.addView(action("Проверить предупреждение о перегреве", DARK, Color.WHITE) {
            WelcomeService.startDiagnostic(this@MainActivity, DiagnosticEvent.ENGINE_OVERHEAT)
        }, margin(bottom = 10))
        val diagnosticScenario = Spinner(this).apply {
            adapter = spinnerAdapter(DiagnosticEvent.values().map { "[${it.severity}] ${it.sound.rawName}" })
        }
        audioColumn.addView(card(CYAN) {
            addView(label("ТЕСТ ДИАГНОСТИКИ", 11, Color.rgb(44, 83, 86), true))
            addView(label("Выберите и прослушайте любую локальную дорожку", 15, BLACK, true), margin(top = 7, bottom = 8))
            addView(diagnosticScenario)
            addView(action("▶  Прослушать выбранный сценарий", Color.TRANSPARENT, BLACK) {
                WelcomeService.startDiagnostic(this@MainActivity, DiagnosticEvent.values()[diagnosticScenario.selectedItemPosition])
            }, margin(top = 4))
        }, margin(bottom = 10))
        settingsColumn.addView(action("Разрешить ожидание звонка и уведомления", DARK, Color.WHITE) {
            val permissions = mutableListOf(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(), PHONE_REQUEST)
        }, margin(bottom = 10))

        logView = label("Пока нет событий", 13, Color.WHITE).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(DARK)
        }
        logColumn.addView(label("ЖУРНАЛ", 15, MUTED, true), margin(top = 4, bottom = 5))
        logColumn.addView(logView)

        updateStatus = label(if (BuildConfig.UPDATE_URL.isBlank()) "Адрес сервера обновлений не настроен" else "Проверка ещё не выполнялась", 14, Color.WHITE)
        checkButton = action("Проверить обновления", DARK, Color.WHITE) { checkUpdates() }
        updateButton = action("Скачать и установить", GREEN, Color.WHITE) { installUpdate() }.apply { visibility = View.GONE }
        updateColumn.addView(label("Установлена версия ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 15, Color.WHITE, true), margin(bottom = 10))
        updateColumn.addView(updateStatus, margin(bottom = 10))
        updateColumn.addView(checkButton, margin(bottom = 10))
        updateColumn.addView(updateButton)
        checkButton.isEnabled = BuildConfig.UPDATE_URL.isNotBlank()

        fun refreshMode() {
            val bluetooth = mode.isChecked
            mode.text = if (bluetooth) "Запуск по Bluetooth" else "После включения магнитолы"
            modeSubtitle.text = if (bluetooth) "Ожидание подключения выбранного телефона" else "Приветствие после загрузки Android"
            bluetoothCard.visibility = if (bluetooth) View.VISIBLE else View.GONE
            prefs.edit().putBoolean(KEY_BLUETOOTH_MODE, bluetooth).apply()
            WelcomeService.start(this@MainActivity)
        }
        mode.setOnCheckedChangeListener { _, _ -> refreshMode() }
        setContentView(scroll)
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        registerReceiver(bluetoothReceiver, filter)
        refreshMode()
        loadDevices()
        if (BuildConfig.UPDATE_URL.isNotBlank() && System.currentTimeMillis() - prefs.getLong("last_update_check", 0) >= 24 * 60 * 60 * 1000L) checkUpdates()
    }

    private fun checkUpdates() {
        if (updateBusy) return
        updateBusy = true
        checkButton.isEnabled = false
        updateButton.visibility = View.GONE
        availableUpdate = null
        updateStatus.text = "Проверяем обновления…"
        preferences(this).edit().putLong("last_update_check", System.currentTimeMillis()).apply()
        Thread {
            val result = runCatching { Updates.check() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateBusy = false
                checkButton.isEnabled = true
                result.onSuccess { update ->
                    if (update.versionCode > BuildConfig.VERSION_CODE) {
                        availableUpdate = update
                        updateStatus.text = "Доступна версия ${update.versionName}\n${update.description}"
                        updateButton.visibility = View.VISIBLE
                    } else updateStatus.text = "Установлена актуальная версия"
                }.onFailure { updateStatus.text = "Не удалось проверить обновления. Проверьте сеть и повторите попытку." }
            }
        }.start()
    }

    private fun installUpdate() {
        val update = availableUpdate ?: return
        if (updateBusy) return
        if (!packageManager.canRequestPackageInstalls()) {
            updateStatus.text = "Разрешите установку из этого источника, затем нажмите кнопку ещё раз."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateBusy = true
        checkButton.isEnabled = false
        updateButton.isEnabled = false
        updateStatus.text = "Загружаем и проверяем APK…"
        Thread {
            val result = runCatching { Updates.download(applicationContext, update) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateBusy = false
                checkButton.isEnabled = true
                updateButton.isEnabled = true
                result.onSuccess {
                    updateStatus.text = "Подтвердите установку в системном установщике"
                    val uri = Uri.parse("content://$packageName.updates/update.apk")
                    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try { startActivity(intent) } catch (_: Exception) { updateStatus.text = "Не удалось открыть системный установщик" }
                }.onFailure { error ->
                    updateStatus.text = error.message?.takeIf { it.startsWith("Подпись") || it.startsWith("Контрольная") || it.startsWith("Пакет") }
                        ?: "Не удалось скачать или проверить APK. Повторите попытку."
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        logView.text = preferences(this).getString(KEY_LOG, "")?.ifBlank { "Пока нет событий" }
        loadDevices()
    }

    override fun onDestroy() {
        profileGeneration++
        unregisterReceiver(bluetoothReceiver)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BLUETOOTH_REQUEST) {
            preferences(this).edit().putBoolean("bluetooth_denied", grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED).apply()
            loadDevices()
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) WelcomeService.start(this)
        }
    }

    private fun loadDevices() {
        profileGeneration++
        val generation = profileGeneration
        connectedAddresses.clear()
        profilesChecked = 0
        profileCheckTimedOut = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            devices = emptyList()
            bluetoothPermission.visibility = View.VISIBLE
            bluetoothPermission.text = if (preferences(this).getBoolean("bluetooth_denied", false) && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) "Открыть разрешения приложения" else "Разрешить Bluetooth"
            deviceSpinner.visibility = View.GONE
            bluetoothStatus.text = "Для выбора телефона разрешите доступ к устройствам поблизости"
            deviceSpinner.adapter = spinnerAdapter(listOf("Разрешите Bluetooth"))
            return
        }
        bluetoothPermission.visibility = View.GONE
        deviceSpinner.visibility = View.VISIBLE
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null || !adapter.isEnabled) {
            devices = emptyList()
            deviceSpinner.adapter = spinnerAdapter(listOf("Bluetooth выключен или недоступен"))
            bluetoothStatus.text = "Включите Bluetooth в настройках магнитолы"
            return
        }
        devices = adapter.bondedDevices?.sortedBy { it.name ?: it.address }.orEmpty()
        val labels = devices.map { "${it.name ?: "Без имени"} (${it.address})" }.ifEmpty { listOf("Нет сопряжённых устройств") }
        deviceSpinner.adapter = spinnerAdapter(labels)
        val selected = preferences(this).getString(KEY_BLUETOOTH_ADDRESS, null)
        deviceSpinner.setSelection(devices.indexOfFirst { it.address == selected }.coerceAtLeast(0))
        updateBluetoothStatus()
        for (profile in listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)) {
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
                    if (generation == profileGeneration && !isFinishing && !isDestroyed) {
                        try {
                            connectedAddresses.addAll(proxy.connectedDevices.map { it.address })
                            profilesChecked++
                            updateBluetoothStatus()
                        } catch (_: SecurityException) { bluetoothStatus.text = "Нет доступа к состоянию Bluetooth" }
                    }
                    adapter.closeProfileProxy(type, proxy)
                }
                override fun onServiceDisconnected(type: Int) = Unit
            }, profile)
        }
        Handler(Looper.getMainLooper()).postDelayed({
            if (generation == profileGeneration && !isFinishing && !isDestroyed && profilesChecked < 2) {
                profileCheckTimedOut = true
                updateBluetoothStatus()
            }
        }, 3000)
    }

    private fun updateBluetoothStatus() {
        val device = devices.getOrNull(deviceSpinner.selectedItemPosition)
        bluetoothStatus.text = when {
            device == null -> "Сопрягите телефон в настройках Bluetooth магнитолы"
            device.address in connectedAddresses -> "${device.name ?: "Устройство"}: подключено"
            profilesChecked >= 2 -> "${device.name ?: "Устройство"}: не подключено по проверенным профилям"
            profileCheckTimedOut -> "${device.name ?: "Устройство"}: состояние недоступно"
            else -> "Проверяем состояние: ${device.name ?: "устройство"}"
        }
    }

    private fun action(text: String, color: Int, textColor: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(textColor)
        textSize = 19f
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = rounded(color)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { onClick() }
    }

    private fun spinnerAdapter(items: List<String>) = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            super.getView(position, convertView, parent).also { (it as TextView).apply { setTextColor(BLACK); textSize = 19f } }

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
            super.getDropDownView(position, convertView, parent).also { (it as TextView).textSize = 19f }
    }

    private fun card(color: Int, content: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        content()
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = (size + 4).toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(22).toFloat()
    }

    private fun margin(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun simpleSelection(onSelected: (Int) -> Unit) = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = onSelected(position)
    }

    companion object {
        private const val BLACK = 0xFF090909.toInt()
        private const val DARK = 0xFF202020.toInt()
        private const val ORANGE = 0xFFFF5A0A.toInt()
        private const val YELLOW = 0xFFF8BA00.toInt()
        private const val CYAN = 0xFFB9E4E4.toInt()
        private const val GREEN = 0xFF005239.toInt()
        private const val MUTED = 0xFFB5B1AD.toInt()
        private const val BLUETOOTH_REQUEST = 1
        private const val PHONE_REQUEST = 2
    }
}
