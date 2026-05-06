package com.screenask.assistant.ui

import android.content.Context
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

object ScreenAskUi {
    val Ink = Color.parseColor("#10201F")
    val Muted = Color.parseColor("#667472")
    val Subtle = Color.parseColor("#8A9694")
    val Primary = Color.parseColor("#0F766E")
    val PrimaryDark = Color.parseColor("#115E59")
    val PrimarySoft = Color.parseColor("#DDF3EF")
    val Accent = Color.parseColor("#2563EB")
    val Page = Color.parseColor("#F6F8F7")
    val Surface = Color.WHITE
    val SurfaceSoft = Color.parseColor("#F0F5F4")
    val Border = Color.parseColor("#DDE6E4")
    val Danger = Color.parseColor("#B42318")
    val DangerSoft = Color.parseColor("#FEEDEC")
    val Warning = Color.parseColor("#A15C07")
    val WarningSoft = Color.parseColor("#FFF5DA")
    val Success = Color.parseColor("#147A4A")
    val SuccessSoft = Color.parseColor("#E2F6EA")

    enum class ButtonStyle {
        Primary,
        Secondary,
        Quiet,
        Danger
    }

    enum class Tone {
        Neutral,
        Success,
        Warning,
        Danger,
        Working
    }

    fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    fun background(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 1,
        shape: Int = GradientDrawable.RECTANGLE
    ): GradientDrawable {
        return GradientDrawable().apply {
            this.shape = shape
            setColor(color)
            cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeColor != null) {
                setStroke(dp(context, strokeDp), strokeColor)
            }
        }
    }

    fun pageContainer(context: Context, paddingDp: Int = 20): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Page)
            val padding = dp(context, paddingDp)
            setPadding(padding, padding, padding, padding)
        }
    }

    fun title(context: Context, text: String, sizeSp: Float = 28f): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = sizeSp
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ink)
        }
    }

    fun body(context: Context, text: String, sizeSp: Float = 14f): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(Muted)
            setLineSpacing(dp(context, 3).toFloat(), 1.05f)
        }
    }

    fun sectionTitle(context: Context, text: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Subtle)
        }
    }

    fun card(context: Context, paddingDp: Int = 16): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp(context, paddingDp)
            setPadding(padding, padding, padding, padding)
            background = background(context, Surface, 14, Border)
            elevation = dp(context, 1).toFloat()
        }
    }

    fun button(
        context: Context,
        label: String,
        style: ButtonStyle = ButtonStyle.Secondary,
        onClick: () -> Unit
    ): Button {
        return Button(context).apply {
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
    }

    fun applyButtonStyle(button: Button, style: ButtonStyle) {
        val context = button.context
        val (bg, fg, stroke) = when (style) {
            ButtonStyle.Primary -> Triple(Primary, Color.WHITE, null)
            ButtonStyle.Secondary -> Triple(PrimarySoft, PrimaryDark, null)
            ButtonStyle.Quiet -> Triple(SurfaceSoft, Ink, Border)
            ButtonStyle.Danger -> Triple(DangerSoft, Danger, null)
        }
        button.setTextColor(fg)
        button.background = background(context, bg, 12, stroke)
    }

    fun input(
        context: Context,
        hintText: String,
        inputTypeFlag: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        return EditText(context).apply {
            hint = hintText
            textSize = 15f
            inputType = inputTypeFlag
            setTextColor(Ink)
            setHintTextColor(Subtle)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            background = background(context, Surface, 12, Border)
        }
    }

    fun chip(context: Context, text: String, tone: Tone = Tone.Neutral): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
            gravity = Gravity.CENTER
            applyTone(this, tone)
        }
    }

    fun applyTone(view: TextView, tone: Tone) {
        val context = view.context
        val (bg, fg, stroke) = when (tone) {
            Tone.Neutral -> Triple(SurfaceSoft, Muted, Border)
            Tone.Success -> Triple(SuccessSoft, Success, null)
            Tone.Warning -> Triple(WarningSoft, Warning, null)
            Tone.Danger -> Triple(DangerSoft, Danger, null)
            Tone.Working -> Triple(PrimarySoft, PrimaryDark, null)
        }
        view.setTextColor(fg)
        view.background = background(context, bg, 999, stroke)
    }

    fun divider(context: Context): View {
        return View(context).apply {
            background = background(context, Border, 1)
        }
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
