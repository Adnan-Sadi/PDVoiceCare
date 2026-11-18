package com.example.final_project.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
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
                R.color.app_selected_background
            )
            setIndicatorColor(
                ContextCompat.getColor(context, R.color.app_primary)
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
        goal: Int = DemoContent.phraseGoal
    ): MaterialCardView {
        val card = fragment.layoutInflater.inflate(
            R.layout.view_page_card,
            content,
            false
        ) as MaterialCardView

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
        }

        if (note) {
            // A thin purple border identifies a clinician note.
            card.strokeColor = ContextCompat.getColor(
                context,
                R.color.app_clinician_note
            )
            card.strokeWidth = dp(1)
        }

        if (completed != null) {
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
            progress(completed, body, goal)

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