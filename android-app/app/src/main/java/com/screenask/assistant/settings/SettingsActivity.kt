package com.screenask.assistant.settings

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.data.ProviderProfile
import com.screenask.assistant.network.ConfigStatus
import com.screenask.assistant.network.ScreenAskApiClient
import com.screenask.assistant.ui.ScreenAskUi
import java.util.Locale
import java.util.concurrent.Executors

class SettingsActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var preferences: AppPreferences
    private lateinit var apiClient: ScreenAskApiClient

    private lateinit var providerBaseUrlInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var profileNameInput: EditText
    private lateinit var translationTargetInput: EditText
    private lateinit var blockedPackagesInput: EditText
    private lateinit var providerPresetSpinner: Spinner
    private lateinit var profileSpinner: Spinner
    private lateinit var statusText: TextView
    private lateinit var diagnosticsText: TextView
    private val inputModeButtons = mutableMapOf<ModelInputMode, Button>()
    private var selectedInputMode = ModelInputMode.AUTO

    private var lastKnownConfigStatus: ConfigStatus? = null
    private var lastDiagnosticError: String? = null
    private var lastDiagnosticSuccess: String? = null
    private var suppressPresetCallbacks = false
    private var suppressProfileCallbacks = false
    private var availableProfiles: List<ProviderProfile> = emptyList()
    private var editingProfileId: String? = null

    private val providerPresets = listOf(
        ProviderPreset(
            label = "千问 / 阿里云百炼（中国北京）",
            baseUrl = AppPreferences.QWEN_CHINA_PROVIDER_BASE_URL
        ),
        ProviderPreset(
            label = "千问 / Alibaba Model Studio（新加坡）",
            baseUrl = AppPreferences.QWEN_INTL_PROVIDER_BASE_URL
        ),
        ProviderPreset(
            label = "千问 / Alibaba Model Studio（美国）",
            baseUrl = AppPreferences.QWEN_US_PROVIDER_BASE_URL
        ),
        ProviderPreset(
            label = "OpenAI 官方",
            baseUrl = AppPreferences.OPENAI_PROVIDER_BASE_URL
        ),
        ProviderPreset(
            label = "Gemini OpenAI 兼容",
            baseUrl = AppPreferences.GEMINI_PROVIDER_BASE_URL
        ),
        ProviderPreset(
            label = "自定义 OpenAI-compatible",
            baseUrl = ""
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)

        preferences = AppPreferences(this)
        apiClient = ScreenAskApiClient(preferences)

        val dp = resources.displayMetrics.density

        profileNameInput = createInput("配置名称，例如：日常问答", InputType.TYPE_CLASS_TEXT)
        profileSpinner = createSpinner()
        providerBaseUrlInput = createInput("模型服务地址", InputType.TYPE_CLASS_TEXT)
        apiKeyInput = createInput(
            "API Key（已保存时可留空）",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        modelInput = createInput("模型名称", InputType.TYPE_CLASS_TEXT)
        translationTargetInput = createInput("翻译目标语言（默认中文）", InputType.TYPE_CLASS_TEXT)
        blockedPackagesInput = createInput("敏感应用包名（每行一个，可留空）", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 3
            maxLines = 6
        }
        providerPresetSpinner = createSpinner()
        val btnTestConfig = createButton("测试配置", false) { testConfig() }
        val btnSaveConfig = createButton("保存配置", true) { saveConfig() }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )

            btnTestConfig.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginEnd = (4 * dp).toInt() }
            btnSaveConfig.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginStart = (8 * dp).toInt() }
            addView(btnTestConfig)
            addView(btnSaveConfig)
        }

        statusText = createBodyText("状态：待命").apply {
            setTextColor(ScreenAskUi.Muted)
        }
        diagnosticsText = createBodyText("正在准备诊断信息...")

        providerBaseUrlInput.setText(AppPreferences.DEFAULT_PROVIDER_BASE_URL)
        modelInput.setText(AppPreferences.DEFAULT_PROVIDER_MODEL)
        translationTargetInput.setText(preferences.getTranslationTargetLanguage())
        blockedPackagesInput.setText(preferences.getBlockedPackageNames().sorted().joinToString("\n"))
        configurePresetControls()
        configureProfileControls()
        syncPresetSelection(AppPreferences.DEFAULT_PROVIDER_BASE_URL)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(ScreenAskUi.title(this@SettingsActivity, "模型设置", 26f).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ScreenAskUi.button(this@SettingsActivity, "关闭", ScreenAskUi.ButtonStyle.Quiet) { finish() })
        }
        val subtitle = createBodyText("直接连接你的模型服务。模型名称由你手动输入，已保存的 API Key 可以留空。")
        val basicCard = createCard("连接信息").apply {
            addView(createBodyText("先完成这三项，其他能力都可以之后再调。"))
            addView(createFieldLabel("服务地址"))
            addView(providerPresetSpinner)
            addView(providerBaseUrlInput)
            addView(createFieldLabel("API Key"))
            addView(apiKeyInput)
            addView(createFieldLabel("模型名称"))
            addView(modelInput)
            addView(buttonRow)
            addView(statusText)
        }

        val advancedContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(ScreenAskUi.divider(this@SettingsActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1 * dp).toInt()
                ).apply { topMargin = (8 * dp).toInt(); bottomMargin = (20 * dp).toInt() }
            })
            addView(ScreenAskUi.sectionTitle(this@SettingsActivity, "配置档案").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            })
            addView(profileSpinner)
            addView(profileNameInput)
            addView(createButton("新建配置", false) { beginNewProfile() })
            addView(createButton("分配各操作使用的配置", false) { showOperationBindings() })

            addView(ScreenAskUi.sectionTitle(this@SettingsActivity, "输入方式").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (12 * dp).toInt(); bottomMargin = (8 * dp).toInt() }
            })
            addView(createBodyText("默认自动判断；遇到特殊模型时可在这里手动覆盖。"))
            addView(createInputModeSelector())

            addView(ScreenAskUi.sectionTitle(this@SettingsActivity, "翻译与隐私").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (16 * dp).toInt(); bottomMargin = (8 * dp).toInt() }
            })
            addView(translationTargetInput)
            addView(blockedPackagesInput)
            addView(createButton("调整悬浮窗快捷操作", false) { showQuickActionOrdering() })

            addView(ScreenAskUi.sectionTitle(this@SettingsActivity, "连接诊断").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (16 * dp).toInt(); bottomMargin = (8 * dp).toInt() }
            })
            addView(diagnosticsText)
            addView(createButton("刷新配置", false) { loadConfigStatus() })
            addView(createButton("删除当前配置", false) { deleteConfig() }.apply {
                ScreenAskUi.applyButtonStyle(this, ScreenAskUi.ButtonStyle.Danger)
            })
        }
        lateinit var advancedToggle: Button
        advancedToggle = ScreenAskUi.button(this, "显示高级设置", ScreenAskUi.ButtonStyle.Quiet) {
            val show = advancedContent.visibility != View.VISIBLE
            advancedContent.visibility = if (show) View.VISIBLE else View.GONE
            advancedToggle.text = if (show) "收起高级设置" else "显示高级设置"
        }

        val content = ScreenAskUi.pageContainer(this, 20).apply {
            addView(header)
            addView(subtitle.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * dp).toInt(); bottomMargin = (22 * dp).toInt() }
            })
            addView(basicCard)
            addView(advancedToggle)
            addView(advancedContent)
        }

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(ScreenAskUi.Page)
                isFillViewport = true
                addView(content)
            }
        )

        renderDiagnostics()
    }

    private fun createInput(hintText: String, inputTypeFlag: Int): EditText {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.input(this, hintText, inputTypeFlag).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }
    }

    private fun createSpinner(): Spinner {
        val dp = resources.displayMetrics.density
        return Spinner(this).apply {
            background = ScreenAskUi.background(this@SettingsActivity, ScreenAskUi.Surface, 12, ScreenAskUi.Border)
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
    }

    private fun createInputModeSelector(): LinearLayout {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            ModelInputMode.entries.chunked(2).forEachIndexed { rowIndex, modes ->
                val row = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                modes.forEachIndexed { index, mode ->
                    val button = createButton(mode.label, mode == selectedInputMode) {
                        selectInputMode(mode)
                    }
                    button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = (6 * dp).toInt()
                        if (rowIndex > 0) topMargin = (6 * dp).toInt()
                    }
                    inputModeButtons[mode] = button
                    row.addView(button)
                }
                addView(row)
            }
        }
    }

    private fun selectInputMode(mode: ModelInputMode) {
        selectedInputMode = mode
        inputModeButtons.forEach { (candidate, button) ->
            ScreenAskUi.applyButtonStyle(
                button,
                if (candidate == mode) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary
            )
        }
    }

    private fun createFieldLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Muted)
        }
    }

    private fun configurePresetControls() {
        providerPresetSpinner.adapter = createSpinnerAdapter(providerPresets.map { it.label })
        providerPresetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressPresetCallbacks) return
                applyProviderPreset(providerPresets[position], requestFocus = false)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun configureProfileControls() {
        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProfileCallbacks) return
                val profile = availableProfiles.getOrNull(position) ?: return
                if (profile.id == editingProfileId) return
                updateStatus("正在切换模型配置...")
                executor.execute {
                    runCatching { preferences.activateProfile(profile.id) }
                        .onSuccess { runOnUiThread { loadConfigStatus() } }
                        .onFailure { error ->
                            runOnUiThread {
                                lastDiagnosticError = error.message.orEmpty()
                                updateStatus("切换配置失败：${error.message}")
                                renderDiagnostics()
                            }
                        }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun refreshProfileSelector(selectedProfileId: String?) {
        availableProfiles = preferences.getProfiles()
        suppressProfileCallbacks = true
        profileSpinner.adapter = createSpinnerAdapter(availableProfiles.map { profile -> profile.label })
        val index = availableProfiles.indexOfFirst { it.id == selectedProfileId }.takeIf { it >= 0 } ?: 0
        if (availableProfiles.isNotEmpty()) {
            profileSpinner.setSelection(index, false)
        }
        suppressProfileCallbacks = false
    }

    private fun beginNewProfile() {
        editingProfileId = null
        profileNameInput.setText("")
        providerBaseUrlInput.setText(AppPreferences.DEFAULT_PROVIDER_BASE_URL)
        modelInput.setText("")
        apiKeyInput.setText("")
        selectInputMode(ModelInputMode.AUTO)
        syncPresetSelection(AppPreferences.DEFAULT_PROVIDER_BASE_URL)
        lastDiagnosticError = null
        lastDiagnosticSuccess = "正在创建新的本地模型配置。"
        updateStatus("请填写新配置的名称、API Key 和模型名称。")
        renderDiagnostics()
        profileNameInput.requestFocus()
    }

    private fun showOperationBindings() {
        val profiles = preferences.getProfiles()
        if (profiles.isEmpty()) {
            updateStatus("请先保存至少一个模型配置。")
            return
        }
        val operations = AssistOperation.entries
        AlertDialog.Builder(this)
            .setTitle("选择要分配的操作")
            .setItems(operations.map(::operationLabel).toTypedArray()) { _, operationIndex ->
                val operation = operations[operationIndex]
                val bindings = preferences.getOperationBindings()
                val options = listOf("跟随当前配置") + profiles.map { it.label }
                val selected = bindings[operation]
                    ?.let { boundId -> profiles.indexOfFirst { it.id == boundId }.takeIf { it >= 0 }?.plus(1) }
                    ?: 0
                AlertDialog.Builder(this)
                    .setTitle("${operationLabel(operation)} 使用的配置")
                    .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, choice ->
                        preferences.bindOperationProfile(operation, profiles.getOrNull(choice - 1)?.id)
                        dialog.dismiss()
                        lastDiagnosticSuccess = "已更新${operationLabel(operation)}的模型配置分配。"
                        updateStatus("操作分配已保存。")
                        renderDiagnostics()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showQuickActionOrdering() {
        val operations = AssistOperation.entries.toList()
        val current = preferences.getQuickActionOrder()
        val currentFirstIndex = current.firstOrNull()?.let(operations::indexOf)?.takeIf { it >= 0 } ?: 0
        AlertDialog.Builder(this)
            .setTitle("选择第一个快捷操作")
            .setSingleChoiceItems(
                operations.map(::operationLabel).toTypedArray(),
                currentFirstIndex
            ) { firstDialog, firstIndex ->
                firstDialog.dismiss()
                val first = operations[firstIndex]
                val remaining = operations.filter { it != first }
                val currentSecond = current.firstOrNull { it != first }
                val currentSecondIndex = currentSecond?.let(remaining::indexOf)?.takeIf { it >= 0 } ?: 0
                AlertDialog.Builder(this)
                    .setTitle("选择第二个快捷操作")
                    .setSingleChoiceItems(
                        remaining.map(::operationLabel).toTypedArray(),
                        currentSecondIndex
                    ) { secondDialog, secondIndex ->
                        preferences.saveQuickActionOrder(listOf(first, remaining[secondIndex]))
                        secondDialog.dismiss()
                        lastDiagnosticSuccess = "悬浮窗快捷操作顺序已更新，下次展开悬浮窗时生效。"
                        updateStatus("快捷操作顺序已保存。")
                        renderDiagnostics()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun operationLabel(operation: AssistOperation): String = when (operation) {
        AssistOperation.ASK -> "Ask 提问"
        AssistOperation.TRANSLATE -> "翻译"
        AssistOperation.SUMMARIZE -> "总结"
        AssistOperation.SIMPLIFY -> "简化"
        AssistOperation.EXTRACT_KEY_POINTS -> "关键点"
        AssistOperation.QUIZ_ANALYZE -> "题目解析"
    }

    private fun createSpinnerAdapter(items: List<String>): ArrayAdapter<String> {
        return ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun selectedProviderPreset(): ProviderPreset {
        return providerPresets.getOrNull(providerPresetSpinner.selectedItemPosition) ?: providerPresets.first()
    }

    private fun applyCurrentProviderPreset(requestFocus: Boolean) {
        applyProviderPreset(selectedProviderPreset(), requestFocus)
    }

    private fun applyProviderPreset(preset: ProviderPreset, requestFocus: Boolean) {
        if (preset.baseUrl.isNotBlank()) {
            providerBaseUrlInput.setText(preset.baseUrl)
            providerBaseUrlInput.error = null
        }
        lastDiagnosticError = null
        lastDiagnosticSuccess = "已应用 base URL 预设：${preset.label}"
        updateStatus("已应用 base URL 预设")
        renderDiagnostics()
        if (requestFocus) {
            if (modelInput.text.toString().isBlank()) {
                modelInput.requestFocus()
            } else {
                apiKeyInput.requestFocus()
            }
        }
    }

    private fun syncPresetSelection(baseUrl: String?) {
        suppressPresetCallbacks = true
        val presetIndex = inferProviderPresetIndex(baseUrl.orEmpty())
        providerPresetSpinner.setSelection(presetIndex, false)
        suppressPresetCallbacks = false
    }

    private fun inferProviderPresetIndex(baseUrl: String): Int {
        val normalized = baseUrl.trim().trimEnd('/').lowercase(Locale.ROOT)
        return providerPresets.indexOfFirst { preset ->
            preset.baseUrl.isNotBlank() && preset.baseUrl.lowercase(Locale.ROOT) == normalized
        }.takeIf { it >= 0 } ?: providerPresets.lastIndex
    }

    private fun createButton(label: String, isPrimary: Boolean, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(
            this,
            label,
            if (isPrimary) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary,
            onClick
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
    }

    private fun createCard(title: String): LinearLayout {
        val dp = resources.displayMetrics.density
        val cardTitle = TextView(this).apply {
            text = title
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            background = ScreenAskUi.background(this@SettingsActivity, ScreenAskUi.Surface, 16, ScreenAskUi.Border)
            elevation = (1 * dp)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
            addView(cardTitle)
        }
    }

    private fun createBodyText(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            setLineSpacing(6f, 1f)
        }
    }

    override fun onResume() {
        super.onResume()
        loadConfigStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }

    private fun loadConfigStatus() {
        updateStatus("正在加载模型配置...")
        executor.execute {
            try {
                val status = apiClient.getConfigStatus()
                runOnUiThread {
                    editingProfileId = status.profileId
                    refreshProfileSelector(status.profileId)
                    profileNameInput.setText(status.profileLabel ?: "")
                    providerBaseUrlInput.setText(status.baseUrl ?: AppPreferences.DEFAULT_PROVIDER_BASE_URL)
                    modelInput.setText(status.model ?: AppPreferences.DEFAULT_PROVIDER_MODEL)
                    syncPresetSelection(status.baseUrl ?: AppPreferences.DEFAULT_PROVIDER_BASE_URL)
                    apiKeyInput.setText("")
                    translationTargetInput.setText(preferences.getTranslationTargetLanguage())
                    blockedPackagesInput.setText(preferences.getBlockedPackageNames().sorted().joinToString("\n"))
                    lastKnownConfigStatus = status
                    selectInputMode(status.inputMode)
                    lastDiagnosticError = null
                    lastDiagnosticSuccess = if (status.configured) {
                        "已读取本机保存的模型配置。"
                    } else {
                        "当前还没有保存模型配置。"
                    }
                    updateStatus(
                        if (status.configured) {
                            "已读取已保存配置，当前模型：${status.model.orEmpty()}"
                        } else {
                            "尚未保存模型配置。"
                        }
                    )
                    renderDiagnostics()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    lastKnownConfigStatus = null
                    lastDiagnosticError = error.message.orEmpty()
                    lastDiagnosticSuccess = null
                    updateStatus("加载失败：${error.message}")
                    renderDiagnostics()
                }
            }
        }
    }

    private fun testConfig() {
        val payload = gatherPayload(requireApiKey = true) ?: return
        updateStatus("正在测试模型直连配置...")
        executor.execute {
            try {
                apiClient.testConfig(payload.baseUrl, payload.apiKey, payload.model)
                runOnUiThread {
                    lastKnownConfigStatus = apiClient.getConfigStatus()
                    lastDiagnosticError = null
                    lastDiagnosticSuccess = "当前输入的模型直连配置测试通过，但还没有保存。"
                    updateStatus("配置测试通过。")
                    renderDiagnostics()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    lastDiagnosticError = error.message.orEmpty()
                    lastDiagnosticSuccess = null
                    updateStatus("配置测试失败：${error.message}")
                    renderDiagnostics()
                }
            }
        }
    }

    private fun saveConfig() {
        val payload = gatherPayload(requireApiKey = true) ?: return
        val translationTarget = translationTargetInput.text.toString().trim()
        val blockedPackages = blockedPackagesInput.text.toString()
            .split(',', '\n', '\r')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        updateStatus("正在保存配置...")
        executor.execute {
            try {
                val saved = apiClient.saveProfileConfig(
                    profileId = editingProfileId,
                    label = payload.profileLabel,
                    baseUrl = payload.baseUrl,
                    apiKey = payload.apiKey,
                    model = payload.model,
                    inputMode = selectedInputMode
                )
                preferences.saveTranslationTargetLanguage(translationTarget)
                preferences.saveBlockedPackageNames(blockedPackages)
                runOnUiThread {
                    editingProfileId = saved.profileId
                    refreshProfileSelector(saved.profileId)
                    profileNameInput.setText(saved.profileLabel.orEmpty())
                    providerBaseUrlInput.setText(saved.baseUrl.orEmpty())
                    modelInput.setText(saved.model.orEmpty())
                    syncPresetSelection(saved.baseUrl)
                    apiKeyInput.setText("")
                    lastKnownConfigStatus = saved
                    lastDiagnosticError = null
                    lastDiagnosticSuccess = "模型直连配置已保存到本机。保存操作不再依赖联网测试；如需确认连通性，请单独点击“测试配置”。"
                    updateStatus("配置已保存，尚未联网验证。")
                    renderDiagnostics()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    lastDiagnosticError = error.message.orEmpty()
                    lastDiagnosticSuccess = null
                    updateStatus("保存失败：${error.message}")
                    renderDiagnostics()
                }
            }
        }
    }

    private fun deleteConfig() {
        updateStatus("正在删除当前配置...")
        executor.execute {
            try {
                editingProfileId?.let(preferences::deleteProfile) ?: apiClient.deleteConfig()
                runOnUiThread {
                    lastDiagnosticError = null
                    lastDiagnosticSuccess = "已删除当前模型配置。"
                    loadConfigStatus()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    lastDiagnosticError = error.message.orEmpty()
                    lastDiagnosticSuccess = null
                    updateStatus("删除失败：${error.message}")
                    renderDiagnostics()
                }
            }
        }
    }

    private fun gatherPayload(requireApiKey: Boolean): SettingsPayload? {
        providerBaseUrlInput.error = null
        apiKeyInput.error = null
        modelInput.error = null

        val baseUrl = providerBaseUrlInput.text.toString().trim()
        val apiKey = apiKeyInput.text.toString().trim()
        val effectiveApiKey = apiKey.ifBlank {
            if (editingProfileId != null && editingProfileId == preferences.getActiveProfileId()) {
                preferences.getProviderApiKey().trim()
            } else {
                ""
            }
        }
        val model = modelInput.text.toString().trim()
        val profileLabel = profileNameInput.text.toString().trim()

        var hasError = false

        if (baseUrl.isBlank()) {
            providerBaseUrlInput.error = "请填写模型服务地址"
            hasError = true
        } else if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            providerBaseUrlInput.error = "为保护 API Key，模型服务地址必须以 https:// 开头"
            hasError = true
        }

        if (requireApiKey && effectiveApiKey.isBlank()) {
            apiKeyInput.error = "请填写 API Key"
            hasError = true
        }

        if (model.isBlank()) {
            modelInput.error = "请填写模型名称"
            hasError = true
        }

        if (hasError) {
            lastDiagnosticError = "输入项还不完整，请先修正带红字的字段。"
            lastDiagnosticSuccess = null
            updateStatus("请先修正输入项。")
            renderDiagnostics()
            return null
        }

        return SettingsPayload(baseUrl, effectiveApiKey, model, profileLabel)
    }

    private fun updateStatus(message: String) {
        statusText.text = "状态：$message"
    }

    private fun renderDiagnostics() {
        val providerUrl = providerBaseUrlInput.text.toString().trim()
        val model = modelInput.text.toString().trim()
        val configured = lastKnownConfigStatus?.configured == true

        diagnosticsText.text = buildString {
            appendLine("直连模式")
            appendLine("当前版本不再依赖 screenask-server，所有请求都会直接从手机发往模型服务。")
            appendLine()

            appendLine("模型服务")
            appendLine(describeProviderTarget(providerUrl))
            appendLine()

            appendLine("模型信息")
            appendLine(
                if (model.isBlank()) {
                    "当前还没有填写模型名称。"
                } else {
                    "模型名称：$model"
                }
            )
            lastKnownConfigStatus?.maskedApiKey?.takeIf { it.isNotBlank() }?.let { maskedApiKey ->
                appendLine("已保存的 API Key：$maskedApiKey")
            }
            if (configured) {
                appendLine(
                    lastKnownConfigStatus?.lastValidatedAt
                        ?.takeIf { it.isNotBlank() }
                        ?.let { lastValidatedAt -> "最近一次验证时间：$lastValidatedAt" }
                        ?: "最近一次验证时间：尚未验证"
                )
            }
            appendLine(if (configured) "当前状态：已保存配置。" else "当前状态：未保存配置。")
            appendLine()

            lastDiagnosticSuccess?.let { success ->
                appendLine("最近一次结果")
                appendLine(success)
                appendLine()
            }

            lastDiagnosticError?.takeIf { it.isNotBlank() }?.let { error ->
                appendLine("最近一次失败")
                appendLine(error)
                appendLine()
            }

            appendLine("排查建议")
            buildSuggestions(providerUrl, model, lastDiagnosticError).forEach { suggestion ->
                appendLine("• $suggestion")
            }
        }.trim()
    }

    private fun describeProviderTarget(providerUrl: String): String {
        if (providerUrl.isBlank()) {
            return "还没有填写模型服务地址。"
        }

        val normalized = providerUrl.lowercase(Locale.ROOT)
        return when {
            normalized.contains("dashscope.aliyuncs.com") || normalized.contains("dashscope-intl.aliyuncs.com") || normalized.contains("dashscope-us.aliyuncs.com") -> {
                "当前地址：$providerUrl\n检测到千问 DashScope / Model Studio OpenAI-compatible 地址；请使用阿里云百炼或 Alibaba Model Studio 的 API Key。"
            }

            normalized.contains("generativelanguage.googleapis.com") -> {
                "当前地址：$providerUrl\n检测到 Gemini OpenAI 兼容地址；如果失败，优先检查当前手机网络是否能直接访问 Google 接口。"
            }

            normalized.contains("api.openai.com") -> {
                "当前地址：$providerUrl\n检测到 OpenAI 官方 OpenAI-compatible 地址。"
            }

            else -> {
                "当前地址：$providerUrl"
            }
        }
    }

    private fun buildSuggestions(
        providerUrl: String,
        model: String,
        errorMessage: String?
    ): List<String> {
        val suggestions = mutableListOf<String>()
        val normalizedProviderUrl = providerUrl.lowercase(Locale.ROOT)
        val normalizedError = errorMessage.orEmpty().lowercase(Locale.ROOT)

        if (providerUrl.isBlank()) {
            suggestions += "先填写一个可访问的 OpenAI-compatible 模型服务地址。"
        } else if (normalizedProviderUrl.contains("dashscope")) {
            suggestions += "千问国内账号通常用 `https://dashscope.aliyuncs.com/compatible-mode/v1`；国际账号按地域选择 `dashscope-intl` 或 `dashscope-us`。"
            suggestions += "美国地域的千问模型名通常带 `-us` 后缀，例如 `qwen-plus-us`。"
            suggestions += "如果返回模型不支持图片输入，App 会尽量退回 OCR 文字继续提问；也可以在模型名称里手动填入你账号可用的视觉模型。"
        } else if (normalizedProviderUrl.contains("generativelanguage.googleapis.com")) {
            suggestions += "Gemini 直连失败时，先确认当前手机网络本身能访问 Google 服务。"
        }

        if (model.isBlank()) {
            suggestions += "补全模型名称，例如 `qwen-plus`、`gemini-2.5-flash`、`gpt-4.1-mini` 这类 provider 支持的模型名。"
        }

        when {
            normalizedError.contains("unknownhost") || normalizedError.contains("无法解析") -> {
                suggestions += "这是域名解析失败。先检查当前网络、DNS，或确认服务地址是否拼写正确。"
            }

            normalizedError.contains("timeout") || normalizedError.contains("超时") -> {
                suggestions += "这是网络超时。优先确认当前手机或模拟器网络能直连目标模型服务。"
            }

            normalizedError.contains("无法连接") || normalizedError.contains("failed to connect") || normalizedError.contains("connection refused") -> {
                suggestions += "模型服务地址不可达。检查 base URL、端口、线路可达性，以及服务端是否真的开放对外访问。"
            }

            normalizedError.contains("connection reset") || normalizedError.contains("连接被对端重置") -> {
                suggestions += "这是连接被对端重置。优先检查 base URL 是否填写到 provider 的 OpenAI-compatible 根路径，例如 OpenAI 用 /v1、Gemini 用 /v1beta/openai；其次检查当前网络、代理或证书链是否会中途断开 TLS。"
            }

            normalizedError.contains("tls") || normalizedError.contains("ssl") || normalizedError.contains("证书") -> {
                suggestions += "这是证书/TLS 问题。优先使用有效 HTTPS 证书，避免自签名证书。"
            }

            normalizedError.contains("api key") || normalizedError.contains("401") || normalizedError.contains("403") || normalizedError.contains("unauthorized") -> {
                suggestions += "优先检查 API Key 是否有效、是否有权限访问这个模型。"
            }

            normalizedError.contains("model") && normalizedError.contains("not") -> {
                suggestions += "模型名称可能不正确，去 provider 后台确认可用模型名再重试。"
            }
        }

        if (suggestions.isEmpty()) {
            suggestions += "先点一次“测试配置”，如果失败，通常可以直接定位到网络可达性、模型名或 API Key。"
        }

        return suggestions
    }

    private data class SettingsPayload(
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val profileLabel: String
    )

    private data class ProviderPreset(
        val label: String,
        val baseUrl: String
    )
}
