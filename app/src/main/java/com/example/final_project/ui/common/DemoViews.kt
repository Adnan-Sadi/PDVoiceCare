package com.example.final_project.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator

// Each tone pairs a readable foreground with a background in both themes.
// Written labels still communicate meaning independently of color.
internal enum class UiTone(val foreground: Int, val background: Int) {
    NEUTRAL(R.color.app_text_primary, R.color.app_surface),
    INFO(R.color.app_primary, R.color.app_selected_background),
    SUCCESS(R.color.app_success, R.color.app_success_container),
    ATTENTION(R.color.app_attention, R.color.app_attention_container),
    NOTE(R.color.app_clinician_note, R.color.app_clinician_note_container),
    ERROR(R.color.app_error, R.color.app_error_container)
}

// Reuse the app's existing visual styles without changing shared screen layouts.
internal class DemoViews(
    private val fragment: Fragment,
    private val content: LinearLayout,
    private val gap: Int = 12
) {
    private val context = fragment.requireContext()

    fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    fun put(
        view: View,
        parent: LinearLayout = content,
        top: Int = gap
    ) {
        parent.addView(
            view,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(top)
            }
        )
    }

    fun text(
        value: String,
        size: Float = 18f,
        color: Int = R.color.app_text_primary,
        heading: Boolean = false
    ): TextView {
        return TextView(context).apply {
            setTextAppearance(R.style.AppBodyText)
            text = value
            textSize = size
            setTextColor(ContextCompat.getColor(context, color))

            if (heading) {
                setTypeface(typeface, Typeface.BOLD)
                ViewCompat.setAccessibilityHeading(this, true)
            }

            put(this)
        }
    }

    fun notice(value: String, tone: UiTone, size: Float = 20f): TextView {
        return text(value, size, tone.foreground).apply {
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(ContextCompat.getColor(context, tone.background))
                setStroke(dp(1), ContextCompat.getColor(context, tone.foreground))
            }
        }
    }

    fun progress(
        value: Int,
        parent: LinearLayout = content,
        goal: Int = DemoContent.phraseGoal
    ): LinearProgressIndicator {
        return LinearProgressIndicator(context).apply {
            max = goal
            isIndeterminate = false
            trackThickness = dp(8)
            trackCornerRadius = dp(4)
            trackColor = ContextCompat.getColor(
                context,
                R.color.app_meter_track
            )
            setIndicatorColor(
                ContextCompat.getColor(
                    context,
                    if (value >= goal) R.color.app_success else R.color.app_primary
                )
            )
            setProgressCompat(value, false)
            contentDescription =
                "$value of $goal phrases completed"
            put(this, parent, top = 8)
        }
    }

    fun card(
        value: String,
        note: Boolean = false,
        completed: Int? = null,
        goal: Int = DemoContent.phraseGoal,
        tone: UiTone = if (note) UiTone.NOTE else UiTone.NEUTRAL,
        metric: String? = null
    ): MaterialCardView {
        val card = fragment.layoutInflater.inflate(
            R.layout.view_page_card,
            content,
            false
        ) as MaterialCardView

        card.setCardBackgroundColor(ContextCompat.getColor(context, tone.background))
        card.strokeColor = ContextCompat.getColor(
            context,
            if (tone == UiTone.NEUTRAL) R.color.app_card_outline else tone.foreground
        )
        card.strokeWidth = dp(1)

        val label = card.findViewById<TextView>(R.id.card_text)

        // Make the first line a simple card heading.
        label.text = SpannableString(value).apply {
            val firstLineEnd = value.indexOf('\n')
                .takeIf { it >= 0 } ?: value.length

            setSpan(
                StyleSpan(Typeface.BOLD),
                0,
                firstLineEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            setSpan(
                ForegroundColorSpan(ContextCompat.getColor(context, tone.foreground)),
                0, firstLineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            setSpan(
                RelativeSizeSpan(1.1f),
                0, firstLineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        if (completed != null || metric != null) {
            // Put today's progress inside the existing card.
            card.removeView(label)

            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }

            label.setPadding(0, 0, 0, 0)
            body.addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            metric?.let { value ->
                val metricView = TextView(context).apply {
                    setTextAppearance(R.style.AppBodyText)
                    text = value
                    textSize = 30f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, tone.foreground))
                }
                put(metricView, body, top = 12)
            }
            if (completed != null) progress(completed, body, goal)

            card.addView(
                body,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        put(card)
        return card
    }

    fun row(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            put(this)
        }
    }

    fun action(
        label: String,
        primary: Boolean = false,
        compact: Boolean = false,
        parent: LinearLayout = content,
        tone: UiTone? = null,
        onClick: () -> Unit
    ): MaterialButton {
        val layout = if (primary) {
            R.layout.view_page_primary_action
        } else {
            R.layout.view_page_action
        }

        val button = fragment.layoutInflater.inflate(
            layout,
            parent,
            false
        ) as MaterialButton

        button.text = label

        tone?.let {
            fun colors(enabled: Int, disabled: Int) = ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(
                    ContextCompat.getColor(context, disabled),
                    ContextCompat.getColor(context, enabled)
                )
            )
            button.setTextColor(colors(it.foreground, R.color.app_disabled_content))
            button.backgroundTintList = colors(it.background, R.color.app_disabled_background)
            button.strokeColor = colors(it.foreground, R.color.app_card_outline)
            button.strokeWidth = dp(1)
        }

        if (compact) {
            // Keep practice controls compact while preserving a 48 dp touch area.
            button.minHeight = dp(48)
            button.insetTop = 0
            button.insetBottom = 0
            button.textSize = 16f
            button.setPadding(dp(8), dp(4), dp(8), dp(4))
        }

        button.setOnClickListener { onClick() }

        if (parent === content) {
            put(button)
        } else {
            parent.addView(
                button,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = dp(2)
                    marginEnd = dp(2)
                }
            )
        }

        return button
    }
}

// This meter only draws a scripted value for demo purposes. It never accesses the microphone.
internal class DemoVoiceMeter(
    context: Context,
    private val levelDbfs: Int,
    private val thresholdDbfs: Int
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.app_text_primary)
        textSize = 16f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Simulated voice level: " +
                if (levelDbfs >= thresholdDbfs) {
                    "Target reached. The target is marked by a vertical line."
                } else {
                    "Below target. The target is marked by a vertical line."
                }
    }

    private fun dp(value: Float): Float {
        return value * resources.displayMetrics.density
    }

    private fun color(resource: Int): Int {
        return ContextCompat.getColor(context, resource)
    }

    private fun ratio(value: Int): Float {
        // The drawing range is fixed; no technical units are shown to patients.
        return ((value + 60) / 60f).coerceIn(0f, 1f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val textHeight = labelPaint.fontMetrics.run { bottom - top }

        setMeasuredDimension(
            resolveSize(dp(240f).toInt(), widthMeasureSpec),
            resolveSize((textHeight + dp(32f)).toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val metrics = labelPaint.fontMetrics
        val trackTop = metrics.bottom - metrics.top + dp(8f)
        val trackBottom = trackTop + dp(12f)
        val targetX = width * ratio(thresholdDbfs)

        paint.color = color(R.color.app_selected_background)
        canvas.drawRect(0f, trackTop, width.toFloat(), trackBottom, paint)

        // The right-hand region is the target zone.
        paint.color = color(R.color.app_success_container)
        canvas.drawRect(targetX, trackTop, width.toFloat(), trackBottom, paint)

        paint.color = color(R.color.app_primary)
        canvas.drawRect(
            0f,
            trackTop + dp(3f),
            width * ratio(levelDbfs),
            trackBottom - dp(3f),
            paint
        )

        // An outlined vertical marker remains distinguishable without color.
        paint.color = color(R.color.app_surface)
        paint.strokeWidth = dp(6f)
        canvas.drawLine(
            targetX,
            trackTop - dp(3f),
            targetX,
            trackBottom + dp(3f),
            paint
        )

        paint.color = color(R.color.app_text_primary)
        paint.strokeWidth = dp(2f)
        canvas.drawLine(
            targetX,
            trackTop - dp(3f),
            targetX,
            trackBottom + dp(3f),
            paint
        )

        val labelX = minOf(
            targetX + dp(4f),
            width - labelPaint.measureText("Target")
        ).coerceAtLeast(0f)

        canvas.drawText("Target", labelX, -metrics.top, labelPaint)
    }
}