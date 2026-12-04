package com.mybypass.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.WindowCompat

class MainActivity : AppCompatActivity() {

    private val colorBg = Color.parseColor("#F7F5F0")
    private val colorCard = Color.parseColor("#FFFFFF")
    private val colorBorder = Color.parseColor("#E3DAD1")
    private val colorGreenPrimary = Color.parseColor("#2E5A36")
    private val colorGreenSoft = Color.parseColor("#E6F0E8")
    private val colorGreenText = Color.parseColor("#214728")
    private val colorBrownDark = Color.parseColor("#3E2A22")
    private val colorBrownMid = Color.parseColor("#6D5347")
    private val colorBrownBtn = Color.parseColor("#5C4033")
    private val colorSand = Color.parseColor("#EFEAE2")
    private val colorStopTerracotta = Color.parseColor("#8B3A2B")
    private val colorSearchOchre = Color.parseColor("#A4682A")
    private val colorConsoleBg = Color.parseColor("#2A1F1A")
    private val colorConsoleText = Color.parseColor("#EDE6DC")

    private lateinit var statusPill: TextView
    private lateinit var serverNameView: TextView
    private lateinit var serverMetaView: TextView
    private lateinit var badgesRow: LinearLayout
    private lateinit var toggleBtn: Button
    private lateinit var prevBtn: Button
    private lateinit var nextBtn: Button
    private lateinit var listBtn: Button
    private lateinit var findBtn: Button
    private lateinit var subInput: EditText
    private lateinit var localDpiSwitch: SwitchCompat
    private lateinit var dpiProfileSpinner: Spinner
    private lateinit var tgDirectSwitch: SwitchCompat
    private lateinit var onlyTargetsSwitch: SwitchCompat
    private lateinit var splitRuSwitch: SwitchCompat
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView

    private var workingNodes: MutableList<TestedNode> = mutableListOf()
    private var selectedTested: TestedNode? = null
    private var pendingServiceAction: String? = null
    private var pendingSkipCheck: Boolean = false

    private val subPresets = listOf(
        "Все базы (10)" to VlessParser.ALL_FREE_URLS.joinToString("\n"),
        "РФ-совмест. (6)" to VlessParser.RU_COMPATIBLE_URLS.joinToString("\n"),
        "Зарубежные (4)" to VlessParser.FOREIGN_FREE_URLS.joinToString("\n"),
        "Свой ключ" to ""
    )

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = pendingServiceAction
        val skip = pendingSkipCheck
        pendingServiceAction = null
        pendingSkipCheck = false
        if (result.resultCode == Activity.RESULT_OK) {
            when (action) {
                BypassVpnService.ACTION_AUTO_CONNECT,
                BypassVpnService.ACTION_RESCAN_AND_CONNECT -> sendServiceAction(action)
                else -> startSelectedVpn(skip)
            }
        } else {
            BypassVpnService.log("Разрешение на VPN отклонено.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BypassVpnService.initLogger(this)

        window.statusBarColor = colorBg
        window.navigationBarColor = colorBg
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        workingNodes = ServerScanner.loadWorkingList(this)
        selectedTested = ServerScanner.loadSelectedNode(this)

        val outerScroll = ScrollView(this).apply {
            setBackgroundColor(colorBg)
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(28))
        }
        outerScroll.addView(root)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBlock.addView(TextView(this).apply {
            text = "VPN дяди Андрея"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorBrownDark)
        })
        titleBlock.addView(TextView(this).apply {
            text = "Раздельные потоки: YouTube • Meta • Telegram"
            textSize = 12f
            setTextColor(colorBrownMid)
        })

        statusPill = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }

        headerRow.addView(titleBlock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(statusPill, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(headerRow)

        val serverCard = createCard().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        serverCard.addView(TextView(this).apply {
            text = "ОСНОВНОЙ СЕРВЕР #1 (META / ПРОКСИ)"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(colorBrownMid)
        })

        serverNameView = TextView(this).apply {
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorBrownDark)
            setPadding(0, dp(4), 0, dp(2))
            setOnClickListener { showServerPickerDialog() }
        }
        serverCard.addView(serverNameView)

        serverMetaView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colorBrownMid)
            setPadding(0, 0, 0, dp(8))
        }
        serverCard.addView(serverMetaView)

        badgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(12))
        }
        serverCard.addView(badgesRow)

        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        prevBtn = createSecondaryButton("◀ Назад") { switchServerByStep(-1) }
        listBtn = createSecondaryButton("Список (0)") { showServerPickerDialog() }
        nextBtn = createSecondaryButton("Дальше ▶") { switchServerByStep(1) }

        switchRow.addView(prevBtn, LinearLayout.LayoutParams(0, dp(40), 0.9f).apply { marginEnd = dp(6) })
        switchRow.addView(listBtn, LinearLayout.LayoutParams(0, dp(40), 1.3f).apply { marginEnd = dp(6) })
        switchRow.addView(nextBtn, LinearLayout.LayoutParams(0, dp(40), 0.9f))
        serverCard.addView(switchRow)

        root.addView(serverCard, cardParams())

        toggleBtn = Button(this).apply {
            textSize = 16f
            isAllCaps = false
            stateListAnimator = null
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { onMainToggleClicked() }
        }
        root.addView(toggleBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply { bottomMargin = dp(14) })

        val sourceCard = createCard().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        sourceCard.addView(TextView(this).apply {
            text = "ИСТОЧНИКИ СЕРВЕРОВ ИЛИ ЛИЧНЫЙ КЛЮЧ"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(colorBrownMid)
            setPadding(0, 0, 0, dp(8))
        })

        val subScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val subRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        subPresets.forEach { (label, url) ->
            subRow.addView(createChip(label) {
                subInput.setText(url)
                savePrefs()
            })
        }
        subScroll.addView(subRow)
        sourceCard.addView(subScroll)

        subInput = EditText(this).apply {
            setText(ServerScanner.getSavedSubText(this@MainActivity))
            hint = "Ссылки на списки или свой ключ vless:// (например, Cloudflare Workers)"
            setTextColor(colorBrownDark)
            setHintTextColor(Color.parseColor("#9C8A80"))
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            maxLines = 3
            background = roundedDrawable(colorBg, dp(10).toFloat(), colorBorder, dp(1))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        sourceCard.addView(subInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10); bottomMargin = dp(10) })

        findBtn = Button(this).apply {
            text = "Найти рабочие серверы"
            isAllCaps = false
            stateListAnimator = null
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = roundedDrawable(colorBrownBtn, dp(10).toFloat())
            setOnClickListener {
                savePrefs()
                requestVpnAndRun(BypassVpnService.ACTION_RESCAN_AND_CONNECT)
            }
        }
        sourceCard.addView(findBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44)
        ))
        root.addView(sourceCard, cardParams())

        val settingsCard = createCard().apply {
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        settingsCard.addView(TextView(this).apply {
            text = "ПОТОКИ И МАРШРУТИЗАЦИЯ"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(colorBrownMid)
            setPadding(0, 0, 0, dp(6))
        })

        localDpiSwitch = createStyledSwitch(
            title = "Поток YouTube: нативный ByeDPI",
            subtitle = "Вкл. = видео на скорости тарифа без прокси; выкл. = сервер #2",
            checked = ServerScanner.isLocalDpiEnabled(this),
            container = settingsCard
        )

        dpiProfileSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                LocalDpiProxy.PROFILE_NAMES
            )
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            this.adapter = adapter
            setSelection(ServerScanner.getDpiProfileIndex(this@MainActivity).coerceIn(0, LocalDpiProxy.PROFILE_NAMES.lastIndex))
            background = roundedDrawable(colorSand, dp(10).toFloat(), colorBorder, dp(1))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    (view as? TextView)?.apply {
                        setTextColor(colorBrownDark)
                        textSize = 12.5f
                    }
                    savePrefs()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        settingsCard.addView(dpiProfileSpinner, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40)
        ).apply { bottomMargin = dp(10) })
        addDivider(settingsCard)

        tgDirectSwitch = createStyledSwitch(
            title = "Поток Telegram: напрямую",
            subtitle = "Выкл. = выделенный сервер #3; вкл. = в обход VPN",
            checked = ServerScanner.isTgDirectEnabled(this),
            container = settingsCard
        )
        addDivider(settingsCard)

        onlyTargetsSwitch = createStyledSwitch(
            title = "Только YouTube, Meta и Telegram через VPN",
            subtitle = "Остальные сайты работают напрямую на полной скорости",
            checked = ServerScanner.isOnlyTargetsEnabled(this),
            container = settingsCard
        )
        addDivider(settingsCard)

        splitRuSwitch = createStyledSwitch(
            title = "РФ (.ru), банки и Госуслуги напрямую",
            subtitle = "Российские сервисы всегда идут без прокси",
            checked = ServerScanner.isSplitRuEnabled(this),
            container = settingsCard
        )

        root.addView(settingsCard, cardParams())

        val logHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        logHeaderRow.addView(TextView(this).apply {
            text = "ЖУРНАЛ ПОДКЛЮЧЕНИЙ"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(colorBrownMid)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val copyBtn = Button(this).apply {
            text = "Копировать"
            isAllCaps = false
            stateListAnimator = null
            textSize = 12f
            setTextColor(colorBrownDark)
            background = roundedDrawable(colorSand, dp(8).toFloat(), colorBorder, dp(1))
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(
                    ClipData.newPlainText(
                        "VPN Log",
                        BypassVpnService.getDiagnosticsReport(this@MainActivity)
                    )
                )
                Toast.makeText(this@MainActivity, "Журнал скопирован", Toast.LENGTH_SHORT).show()
            }
        }
        logHeaderRow.addView(copyBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(32)
        ))
        root.addView(logHeaderRow)

        logView = TextView(this).apply {
            text = BypassVpnService.getDiagnosticsReport(this@MainActivity)
            setTextColor(colorConsoleText)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        logScroll = ScrollView(this).apply {
            background = roundedDrawable(colorConsoleBg, dp(12).toFloat())
            addView(logView)
        }
        root.addView(logScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(190)
        ))

        setContentView(outerScroll)
        refreshSelectedCard()
        updateUi()
        handleTileAutoAction(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleTileAutoAction(intent)
    }

    private fun handleTileAutoAction(intent: Intent?) {
        val autoAction = intent?.getStringExtra(EXTRA_AUTO_ACTION) ?: return
        intent.removeExtra(EXTRA_AUTO_ACTION)
        requestVpnAndRun(autoAction)
    }

    private fun onMainToggleClicked() {
        if (BypassVpnService.isRunning || BypassVpnService.isAutoSearching) {
            stopVpnService()
            return
        }

        savePrefs()
        val input = subInput.text.toString().trim()
        val isSingleKey = !input.contains('\n') && (
            input.startsWith("vless://", true) ||
                input.startsWith("trojan://", true) ||
                input.startsWith("ss://", true)
            )

        if (isSingleKey) {
            val parsed = VlessParser.parseVlessUri(input, isCuratedSource = true)
            if (parsed != null) {
                val manual = TestedNode(node = parsed, pingMs = -1L, ytOk = true, metaOk = true, tgOk = true)
                selectedTested = manual
                ServerScanner.saveSelectedNode(this, manual)
                refreshSelectedCard()
                requestVpnAndRun(BypassVpnService.ACTION_START, skipCheck = true)
            } else {
                Toast.makeText(this, "Неверный формат ключа", Toast.LENGTH_SHORT).show()
            }
        } else if (selectedTested != null) {
            requestVpnAndRun(BypassVpnService.ACTION_START, skipCheck = false)
        } else {
            requestVpnAndRun(BypassVpnService.ACTION_RESCAN_AND_CONNECT)
        }
    }

    private fun switchServerByStep(step: Int) {
        workingNodes = ServerScanner.loadWorkingList(this)
        if (workingNodes.size <= 1) {
            Toast.makeText(this, "В списке меньше двух серверов", Toast.LENGTH_SHORT).show()
            return
        }
        val currentIdx = workingNodes.indexOfFirst { it.node.rawUri == selectedTested?.node?.rawUri }
        val nextIdx = if (currentIdx >= 0) {
            (currentIdx + step + workingNodes.size) % workingNodes.size
        } else {
            0
        }
        selectAndConnectNode(workingNodes[nextIdx], nextIdx)
    }

    private fun showServerPickerDialog() {
        workingNodes = ServerScanner.loadWorkingList(this)
        if (workingNodes.isEmpty()) {
            Toast.makeText(this, "Список пуст. Нажмите «Найти рабочие серверы».", Toast.LENGTH_SHORT).show()
            return
        }

        val items = workingNodes.mapIndexed { idx, tested ->
            tested.listItemLabel(idx, tested.node.rawUri == selectedTested?.node?.rawUri)
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Выбор сервера #1 (${workingNodes.size})")
            .setItems(items) { _, which ->
                selectAndConnectNode(workingNodes[which], which)
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun selectAndConnectNode(chosen: TestedNode, index: Int) {
        selectedTested = chosen
        ServerScanner.saveSelectedNode(this, chosen)
        refreshSelectedCard()
        BypassVpnService.log("Выбран сервер #${index + 1}: ${chosen.shortTitle()}")
        savePrefs()
        requestVpnAndRun(BypassVpnService.ACTION_START, skipCheck = false)
    }

    private fun refreshSelectedCard() {
        val current = selectedTested
        val idx = workingNodes.indexOfFirst { it.node.rawUri == current?.node?.rawUri }

        if (current == null) {
            serverNameView.text = "Сервер не выбран"
            serverMetaView.text = "Нажмите «Найти рабочие серверы» или вставьте личный ключ"
            badgesRow.visibility = View.GONE
        } else {
            val pos = if (idx >= 0 && workingNodes.isNotEmpty()) "[${idx + 1}/${workingNodes.size}] " else ""
            serverNameView.text = "$pos${current.node.name}"

            val metrics = mutableListOf<String>()
            metrics.add("${current.node.protocol.uppercase()}/${current.node.security}")
            if (current.pingMs > 0) metrics.add("${current.pingMs} мс")
            val sp = current.speedLabel()
            if (sp.isNotEmpty()) metrics.add(sp)
            serverMetaView.text = metrics.joinToString("  •  ")

            badgesRow.removeAllViews()
            badgesRow.visibility = View.VISIBLE
            badgesRow.addView(createServiceBadge("YouTube", current.ytOk || localDpiSwitch.isChecked))
            badgesRow.addView(createServiceBadge("Meta", current.metaOk))
            badgesRow.addView(createServiceBadge("Telegram", current.tgOk || tgDirectSwitch.isChecked))
        }

        listBtn.text = "Список (${workingNodes.size})"
        val canStep = workingNodes.size > 1 && !BypassVpnService.isAutoSearching
        prevBtn.isEnabled = canStep
        nextBtn.isEnabled = canStep
        prevBtn.alpha = if (canStep) 1f else 0.45f
        nextBtn.alpha = if (canStep) 1f else 0.45f
    }

    private fun savePrefs() {
        getSharedPreferences(ServerScanner.PREFS_NAME, MODE_PRIVATE).edit()
            .putString("sub_url", subInput.text.toString().trim())
            .putBoolean("local_dpi", localDpiSwitch.isChecked)
            .putInt("dpi_profile", dpiProfileSpinner.selectedItemPosition.coerceAtLeast(0))
            .putBoolean("tg_direct", tgDirectSwitch.isChecked)
            .putBoolean("only_targets", onlyTargetsSwitch.isChecked)
            .putBoolean("split_ru", splitRuSwitch.isChecked)
            .apply()
    }

    override fun onStart() {
        super.onStart()
        workingNodes = ServerScanner.loadWorkingList(this)
        selectedTested = ServerScanner.loadSelectedNode(this)
        logView.text = BypassVpnService.getDiagnosticsReport(this)

        BypassVpnService.onStateListener = {
            runOnUiThread {
                workingNodes = ServerScanner.loadWorkingList(this)
                selectedTested = ServerScanner.loadSelectedNode(this)
                refreshSelectedCard()
                updateUi()
            }
        }
        BypassVpnService.onLogListener = { fullLog ->
            runOnUiThread {
                logView.text = fullLog
                logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
        ServerScanner.onProgressListener = { progress ->
            runOnUiThread {
                findBtn.text = if (progress.isNotBlank()) progress else "Найти рабочие серверы"
            }
        }
        ServerScanner.onListUpdatedListener = { updated ->
            runOnUiThread {
                workingNodes = updated.toMutableList()
                selectedTested = ServerScanner.loadSelectedNode(this)
                refreshSelectedCard()
            }
        }

        refreshSelectedCard()
        updateUi()
    }

    override fun onStop() {
        BypassVpnService.onStateListener = null
        BypassVpnService.onLogListener = null
        ServerScanner.onProgressListener = null
        ServerScanner.onListUpdatedListener = null
        super.onStop()
    }

    private fun requestVpnAndRun(action: String, skipCheck: Boolean = false) {
        val prepIntent = VpnService.prepare(this)
        if (prepIntent != null) {
            pendingServiceAction = action
            pendingSkipCheck = skipCheck
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            when (action) {
                BypassVpnService.ACTION_AUTO_CONNECT,
                BypassVpnService.ACTION_RESCAN_AND_CONNECT -> sendServiceAction(action)
                else -> startSelectedVpn(skipCheck)
            }
        }
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, BypassVpnService::class.java).apply {
            this.action = action
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun startSelectedVpn(skipCheck: Boolean) {
        val tested = selectedTested ?: run {
            sendServiceAction(BypassVpnService.ACTION_RESCAN_AND_CONNECT)
            return
        }
        val intent = Intent(this, BypassVpnService::class.java).apply {
            action = BypassVpnService.ACTION_START
            putExtra(BypassVpnService.EXTRA_VLESS_URI, tested.node.rawUri)
            putExtra(BypassVpnService.EXTRA_SKIP_CHECK, skipCheck)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopVpnService() {
        startService(Intent(this, BypassVpnService::class.java).apply {
            action = BypassVpnService.ACTION_STOP
        })
    }

    private fun updateUi() {
        val running = BypassVpnService.isRunning
        val searching = BypassVpnService.isAutoSearching

        when {
            searching -> {
                statusPill.text = "● Подбор..."
                statusPill.setTextColor(colorSearchOchre)
                statusPill.background = roundedDrawable(Color.parseColor("#F8EFE2"), dp(20).toFloat())
                toggleBtn.text = "Отменить"
                toggleBtn.background = roundedDrawable(colorSearchOchre, dp(14).toFloat())
                findBtn.isEnabled = false
                findBtn.alpha = 0.6f
            }
            running -> {
                statusPill.text = "● Подключено"
                statusPill.setTextColor(colorGreenText)
                statusPill.background = roundedDrawable(colorGreenSoft, dp(20).toFloat())
                toggleBtn.text = "Отключить VPN"
                toggleBtn.background = roundedDrawable(colorStopTerracotta, dp(14).toFloat())
                findBtn.isEnabled = true
                findBtn.alpha = 1f
                findBtn.text = "Найти рабочие серверы"
            }
            else -> {
                statusPill.text = "○ Отключено"
                statusPill.setTextColor(colorBrownMid)
                statusPill.background = roundedDrawable(colorSand, dp(20).toFloat())
                toggleBtn.text = "Подключить VPN"
                toggleBtn.background = roundedDrawable(colorGreenPrimary, dp(14).toFloat())
                findBtn.isEnabled = true
                findBtn.alpha = 1f
                findBtn.text = "Найти рабочие серверы"
            }
        }

        val editable = !running && !searching
        localDpiSwitch.isEnabled = editable
        dpiProfileSpinner.isEnabled = editable && localDpiSwitch.isChecked
        dpiProfileSpinner.alpha = if (dpiProfileSpinner.isEnabled) 1f else 0.5f
        tgDirectSwitch.isEnabled = editable
        onlyTargetsSwitch.isEnabled = editable
        splitRuSwitch.isEnabled = editable
        refreshSelectedCard()
    }

    private fun createCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedDrawable(colorCard, dp(16).toFloat(), colorBorder, dp(1))
        elevation = dp(1).toFloat()
    }

    private fun cardParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(14) }

    private fun createSecondaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        stateListAnimator = null
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(colorBrownDark)
        background = roundedDrawable(colorSand, dp(10).toFloat(), colorBorder, dp(1))
        setPadding(dp(6), 0, dp(6), 0)
        setOnClickListener { onClick() }
    }

    private fun createServiceBadge(name: String, active: Boolean): TextView = TextView(this).apply {
        text = if (active) "✓ $name" else "• $name"
        textSize = 11.5f
        setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (active) colorGreenText else colorBrownMid)
        background = roundedDrawable(
            fill = if (active) colorGreenSoft else colorSand,
            radius = dp(8).toFloat()
        )
        setPadding(dp(10), dp(4), dp(10), dp(4))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
    }

    private fun createChip(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        stateListAnimator = null
        textSize = 12f
        setTextColor(colorBrownDark)
        background = roundedDrawable(colorSand, dp(20).toFloat(), colorBorder, dp(1))
        setPadding(dp(14), dp(4), dp(14), dp(4))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(34)
        ).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun createStyledSwitch(
        title: String,
        subtitle: String,
        checked: Boolean,
        container: LinearLayout
    ): SwitchCompat {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorBrownDark)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(colorBrownMid)
            setPadding(0, dp(2), dp(8), 0)
        })

        val thumbColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(colorGreenPrimary, Color.WHITE)
        )
        val trackColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.parseColor("#A7C4AD"), colorBorder)
        )

        val sw = SwitchCompat(this).apply {
            isChecked = checked
            thumbTintList = thumbColors
            trackTintList = trackColors
            setOnCheckedChangeListener { _, _ ->
                savePrefs()
                if (this === localDpiSwitch && !BypassVpnService.isRunning) {
                    dpiProfileSpinner.isEnabled = isChecked
                    dpiProfileSpinner.alpha = if (isChecked) 1f else 0.5f
                }
            }
        }

        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        container.addView(row)
        return sw
    }

    private fun addDivider(container: LinearLayout) {
        container.addView(View(this).apply {
            setBackgroundColor(colorBorder)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            )
        })
    }

    private fun roundedDrawable(
        fill: Int,
        radius: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidth: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius
        if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_AUTO_ACTION = "extra_auto_action"
    }
}
