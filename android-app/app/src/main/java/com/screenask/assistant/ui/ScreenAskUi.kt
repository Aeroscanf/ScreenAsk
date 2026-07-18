package com.screenask.assistant.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Lightweight, system-theme-aware tokens shared by the View-based UI. */
object ScreenAskUi {
    private data class Palette(
        val ink: Int,
        val muted: Int,
        val subtle: Int,
        val primary: Int,
        val primaryDark: Int,
        val primarySoft: Int,
        val accent: Int,
        val page: Int,
        val surface: Int,
        val surfaceSoft: Int,
        val border: Int,
        val danger: Int,
        val dangerSoft: Int,
        val warning: Int,
        val warningSoft: Int,
        val success: Int,
        val successSoft: Int
    )

    private val light = Palette(
        ink = Color.parseColor("#0D0D0D"),
        muted = Color.parseColor("#6B6B6B"),
        subtle = Color.parseColor("#8E8E8E"),
        primary = Color.parseColor("#171717"),
        primaryDark = Color.parseColor("#050505"),
        primarySoft = Color.parseColor("#E9E9E9"),
        accent = Color.parseColor("#0B57D0"),
        page = Color.parseColor("#F7F7F8"),
        surface = Color.WHITE,
        surfaceSoft = Color.parseColor("#F0F0F0"),
        border = Color.parseColor("#E5E5E5"),
        danger = Color.parseColor("#B42318"),
        dangerSoft = Color.parseColor("#FDECEC"),
        warning = Color.parseColor("#9A6700"),
        warningSoft = Color.parseColor("#FFF4D6"),
        success = Color.parseColor("#0B57D0"),
        successSoft = Color.parseColor("#E8F0FE")
    )

    private val dark = Palette(
        ink = Color.parseColor("#ECECEC"),
        muted = Color.parseColor("#B4B4B4"),
        subtle = Color.parseColor("#929292"),
        primary = Color.parseColor("#F5F5F5"),
        primaryDark = Color.parseColor("#FFFFFF"),
        primarySoft = Color.parseColor("#3A3A3A"),
        accent = Color.parseColor("#8AB4F8"),
        page = Color.parseColor("#212121"),
        surface = Color.parseColor("#2F2F2F"),
        surfaceSoft = Color.parseColor("#383838"),
        border = Color.parseColor("#424242"),
        danger = Color.parseColor("#FF8A80"),
        dangerSoft = Color.parseColor("#4A2927"),
        warning = Color.parseColor("#F4D06F"),
        warningSoft = Color.parseColor("#4A3A1C"),
        success = Color.parseColor("#A8C7FA"),
        successSoft = Color.parseColor("#24324A")
    )

    @Volatile
    private var darkMode = false

    fun install(context: Context) {
        darkMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private val palette: Palette
        get() = if (darkMode) dark else light

    val Ink: Int get() = palette.ink
    val Muted: Int get() = palette.muted
    val Subtle: Int get() = palette.subtle
    val Primary: Int get() = palette.primary
    val PrimaryDark: Int get() = palette.primaryDark
    val PrimarySoft: Int get() = palette.primarySoft
    val Accent: Int get() = palette.accent
    val Page: Int get() = palette.page
    val Surface: Int get() = palette.surface
    val SurfaceSoft: Int get() = palette.surfaceSoft
    val Border: Int get() = palette.border
    val Danger: Int get() = palette.danger
    val DangerSoft: Int get() = palette.dangerSoft
    val Warning: Int get() = palette.warning
    val WarningSoft: Int get() = palette.warningSoft
    val Success: Int get() = palette.success
    val SuccessSoft: Int get() = palette.successSoft
    val OnPrimary: Int get() = if (darkMode) Color.parseColor("#171717") else Color.WHITE
    val FloatingSurface: Int get() = if (darkMode) Color.parseColor("#1F1F1F") else Color.WHITE
    val FloatingMark: Int get() = if (darkMode) Color.parseColor("#F5F5F5") else Color.parseColor("#111111")
    val FloatingBorder: Int get() = if (darkMode) Color.parseColor("#3A3A3A") else Color.parseColor("#DADADA")

    enum class ButtonStyle { Primary, Secondary, Quiet, Danger }

    enum class Tone { Neutral, Success, Warning, Danger, Working }

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun background(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 1,
        shape: Int = GradientDrawable.RECTANGLE
    ): GradientDrawable {
        val normalizedRadius = when {
            shape == GradientDrawable.OVAL -> 0
            radiusDp >= 999 -> radiusDp
            else -> radiusDp.coerceIn(0, 8)
        }
        return GradientDrawable().apply {
            this.shape = shape
            setColor(color)
            if (shape != GradientDrawable.OVAL) {
                cornerRadius = dp(context, normalizedRadius).toFloat()
            }
            if (strokeColor != null) setStroke(dp(context, strokeDp), strokeColor)
        }
    }

    fun pageContainer(context: Context, paddingDp: Int = 20): LinearLayout {
        install(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Page)
            val padding = dp(context, paddingDp)
            setPadding(padding, padding, padding, padding)
        }
    }

    fun title(context: Context, text: String, sizeSp: Float = 28f): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ink)
    }

    fun body(context: Context, text: String, sizeSp: Float = 14f): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(Muted)
        setLineSpacing(dp(context, 3).toFloat(), 1.05f)
    }

    fun sectionTitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Subtle)
    }

    fun card(context: Context, paddingDp: Int = 16): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = dp(context, paddingDp)
        setPadding(padding, padding, padding, padding)
        background = background(context, Surface, 8, Border)
        elevation = 0f
    }

    fun button(
        context: Context,
        label: String,
        style: ButtonStyle = ButtonStyle.Secondary,
        onClick: () -> Unit
    ): Button = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minHeight = dp(context, 44)
        minWidth = 0
        minimumHeight = dp(context, 44)
        minimumWidth = 0
        stateListAnimator = null
        setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
        applyButtonStyle(this, style)
        setOnClickListener { onClick() }
    }

    fun applyButtonStyle(button: Button, style: ButtonStyle) {
        val (bg, fg, stroke) = when (style) {
            ButtonStyle.Primary -> Triple(Primary, OnPrimary, null)
            ButtonStyle.Secondary -> Triple(SurfaceSoft, Ink, Border)
            ButtonStyle.Quiet -> Triple(Color.TRANSPARENT, Muted, null)
            ButtonStyle.Danger -> Triple(DangerSoft, Danger, null)
        }
        button.setTextColor(fg)
        button.background = background(button.context, bg, 8, stroke)
    }

    fun input(
        context: Context,
        hintText: String,
        inputTypeFlag: Int = InputType.TYPE_CLASS_TEXT
    ): EditText = EditText(context).apply {
        hint = hintText
        textSize = 15f
        inputType = inputTypeFlag
        setTextColor(Ink)
        setHintTextColor(Subtle)
        setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
        background = background(context, Surface, 8, Border)
    }

    fun chip(context: Context, text: String, tone: Tone = Tone.Neutral): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
        gravity = Gravity.CENTER
        applyTone(this, tone)
    }

    fun applyTone(view: TextView, tone: Tone) {
        val (bg, fg, stroke) = when (tone) {
            Tone.Neutral -> Triple(SurfaceSoft, Muted, Border)
            Tone.Success -> Triple(SuccessSoft, Success, null)
            Tone.Warning -> Triple(WarningSoft, Warning, null)
            Tone.Danger -> Triple(DangerSoft, Danger, null)
            Tone.Working -> Triple(PrimarySoft, PrimaryDark, null)
        }
        view.setTextColor(fg)
        view.background = background(view.context, bg, 999, stroke)
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(Border)
    }

    fun LinearLayout.addGap(context: Context, heightDp: Int) {
        addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(context, heightDp)
            )
        })
    }
}
