package ru.pavellysov.carplaywelcome

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private lateinit var checkButton: Button
    private var availableUpdate: UpdateInfo? = null
    private var updateBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = preferences(this)
        prefs.edit().putBoolean(KEY_CONFIGURED, true).apply()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface_background))
            setPadding(dp(16), dp(18), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(getColor(R.color.surface_background)); addView(root) }

        root.addView(label("AI イゴール", 28, Color.WHITE, true))
        root.addView(label("Голосовой ассистент магнитолы", 14, getColor(R.color.text_muted)), margin(top = 2, bottom = 18))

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
            val button = action(title, getColor(R.color.surface_control), Color.WHITE) {
                pages.forEachIndexed { pageIndex, page -> page.visibility = if (index == pageIndex) View.VISIBLE else View.GONE }
                tabButtons.forEachIndexed { buttonIndex, tab ->
                    tab.background = rounded(if (index == buttonIndex) getColor(R.color.accent) else getColor(R.color.surface_control))
                    tab.setTextColor(if (index == buttonIndex) getColor(R.color.surface_background) else Color.WHITE)
                    tab.isSelected = index == buttonIndex
                }
                if (index == 2) logView.text = preferences(this).getString(KEY_LOG, "")?.ifBlank { "Пока нет событий" }
                scroll.smoothScrollTo(0, 0)
            }
            if (index == 0) { button.background = rounded(getColor(R.color.accent)); button.setTextColor(getColor(R.color.surface_background)); button.isSelected = true }
            tabButtons.add(button)
            tabs.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        }
        root.addView(tabs, margin(bottom = 14))
        pages.forEachIndexed { index, page -> columns.addView(page, margin()); page.visibility = if (index == 0) View.VISIBLE else View.GONE }
        root.addView(columns, LinearLayout.LayoutParams(
            minOf(dp(850), dp(resources.configuration.screenWidthDp - 32)),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val delay = Spinner(this).apply {
            adapter = spinnerAdapter((1..5).map { "$it мин." })
            setSelection(prefs.getInt(KEY_DELAY_MINUTES, 1) - 1)
            onItemSelectedListener = simpleSelection { position ->
                val minutes = position + 1
                if (prefs.getInt(KEY_DELAY_MINUTES, 1) != minutes) {
                    prefs.edit().putInt(KEY_DELAY_MINUTES, minutes).apply()
                    WelcomeService.start(this@MainActivity, WelcomeService.ACTION_DELAY_CHANGED)
                }
            }
        }
        settingsColumn.addView(card(getColor(R.color.accent)) {
            addView(label("СЦЕНАРИЙ ЗАПУСКА", 11, getColor(R.color.text_warm_heading), true))
            addView(label("При загрузке и пробуждении", 18, getColor(R.color.surface_background), true), margin(top = 8))
            addView(label("Приветствие не чаще раза в час", 13, getColor(R.color.text_warm_body)), margin(top = 2, bottom = 12))
            addView(label("ЗАДЕРЖКА ПЕРЕД ПРИВЕТСТВИЕМ", 11, getColor(R.color.text_warm_heading), true))
            addView(delay, margin(top = 4))
        }, margin(bottom = 10))

        audioColumn.addView(card(getColor(R.color.surface_audio)) {
            addView(label("АУДИО-СЦЕНАРИИ", 11, getColor(R.color.text_cool_heading), true))
            addView(label("Утро • день • вечер • ночь", 18, getColor(R.color.surface_background), true), margin(top = 7))
            addView(label("Приветствия и 37 диагностических сообщений", 13, getColor(R.color.text_cool_body)), margin(top = 4))
        }, margin(bottom = 10))

        audioColumn.addView(action("▶  Проверить фразу для текущего времени", getColor(R.color.action_primary), Color.WHITE) {
            WelcomeService.start(this@MainActivity, WelcomeService.ACTION_TEST)
        }, margin(bottom = 10))
        audioColumn.addView(action("Проверить предупреждение о перегреве", getColor(R.color.surface_control), Color.WHITE) {
            WelcomeService.startDiagnostic(this@MainActivity, DiagnosticEvent.ENGINE_OVERHEAT)
        }, margin(bottom = 10))
        val diagnosticScenario = Spinner(this).apply {
            adapter = spinnerAdapter(DiagnosticEvent.values().map { "[${it.severity}] ${it.sound.rawName}" })
        }
        audioColumn.addView(card(getColor(R.color.surface_audio)) {
            addView(label("ТЕСТ ДИАГНОСТИКИ", 11, getColor(R.color.text_cool_heading), true))
            addView(label("Выберите и прослушайте любую локальную дорожку", 15, getColor(R.color.surface_background), true), margin(top = 7, bottom = 8))
            addView(diagnosticScenario)
            addView(action("▶  Прослушать выбранный сценарий", Color.TRANSPARENT, getColor(R.color.surface_background)) {
                WelcomeService.startDiagnostic(this@MainActivity, DiagnosticEvent.values()[diagnosticScenario.selectedItemPosition])
            }, margin(top = 4))
        }, margin(bottom = 10))
        settingsColumn.addView(action("Разрешить ожидание звонка и уведомления", getColor(R.color.surface_control), Color.WHITE) {
            val permissions = mutableListOf(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(), PHONE_REQUEST)
        }, margin(bottom = 10))

        logView = label("Пока нет событий", 13, Color.WHITE).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(getColor(R.color.surface_control))
        }
        logColumn.addView(label("ЖУРНАЛ", 15, getColor(R.color.text_muted), true), margin(top = 4, bottom = 5))
        logColumn.addView(logView)

        updateStatus = label(if (BuildConfig.UPDATE_URL.isBlank()) "Адрес сервера обновлений не настроен" else "Проверка ещё не выполнялась", 14, Color.WHITE)
        checkButton = action("Проверить обновления", getColor(R.color.surface_control), Color.WHITE) { checkUpdates() }
        updateButton = action("Скачать и установить", getColor(R.color.action_primary), Color.WHITE) { installUpdate() }.apply { visibility = View.GONE }
        updateColumn.addView(label("Установлена версия ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 15, Color.WHITE, true), margin(bottom = 10))
        updateColumn.addView(updateStatus, margin(bottom = 10))
        updateColumn.addView(checkButton, margin(bottom = 10))
        updateColumn.addView(updateButton)
        checkButton.isEnabled = BuildConfig.UPDATE_URL.isNotBlank()

        setContentView(scroll)
        WelcomeService.start(this)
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
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PHONE_REQUEST) WelcomeService.start(this)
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
            super.getView(position, convertView, parent).also { (it as TextView).apply { setTextColor(getColor(R.color.surface_background)); textSize = 19f } }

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
        private const val PHONE_REQUEST = 2
    }
}
