package com.example.final_project.ui.clinician

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.content.ContextCompat
import com.example.final_project.R
import com.example.final_project.data.model.TremorAnalysis
import java.util.Locale
import kotlin.math.ceil

// A classification step chart, not a continuous sensor trace. Missing intervals are never filled with zero.
internal class TremorChartView(
    context: Context,
    private val analysis: TremorAnalysis
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labels = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 16f * resources.displayMetrics.scaledDensity
    }
    private val lineHeight get() = labels.fontMetrics.run { bottom - top }
    private val left get() = labels.measureText("0") + dp(16f)
    private val top get() = lineHeight * 2 + dp(12f)
    private val bottom get() = top + dp(120f)
    private fun dp(value: Float) = value * resources.displayMetrics.density
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = buildString {
            append("Motion classification by elapsed session time. ")
            append("${analysis.positiveWindows} of ${analysis.windows.size} windows positive. ")
            analysis.windows.forEach {
                append("${time(it.startMs)} to ${time(it.endMs)}: ")
                append(if (it.positive) "possible tremor. " else "not detected. ")
            }
            append("All other intervals were excluded or not analyzed.")
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Keep five-second intervals legible. The parent scrolls horizontally for longer sessions.
        val plotWidth = maxOf(dp(280f), dp(32f) * (analysis.elapsedMs / 5_000f))
            .coerceAtMost(dp(40_000f))
        val desiredWidth = (left + plotWidth + labels.measureText(time(analysis.elapsedMs))).toInt()
        val desiredHeight = (bottom + lineHeight * 3 + dp(24f)).toInt()
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val right = width - labels.measureText(time(analysis.elapsedMs)) / 2 - dp(8f)
        val duration = analysis.elapsedMs.coerceAtLeast(1)
        fun x(ms: Long) = left + (ms.toDouble() / duration * (right - left)).toFloat()
        fun y(positive: Boolean) = if (positive) top else bottom
        labels.color = color(R.color.app_text_secondary)
        labels.textAlign = Paint.Align.LEFT
        canvas.drawText("Classification", left, lineHeight, labels)
        canvas.drawText("1", 0f, top - labels.fontMetrics.ascent / 2, labels)
        canvas.drawText("0", 0f, bottom - labels.fontMetrics.ascent / 2, labels)

        // Put the time axis below zero so an excluded interval cannot look like a negative result.
        val axisY = bottom + dp(12f)
        paint.color = color(R.color.app_card_outline)
        paint.strokeWidth = dp(1f)
        canvas.drawLine(left, top, left, axisY, paint)
        canvas.drawLine(left, axisY, right, axisY, paint)
        val tickWidth = maxOf(dp(64f), labels.measureText(time(duration)) + dp(24f))
        val tickCount = ((right - left) / tickWidth).toInt().coerceAtLeast(1)
        val tickMs = (ceil(duration / tickCount.toDouble() / 5_000) * 5_000).toLong()
        labels.textAlign = Paint.Align.CENTER
        var tick = 0L
        while (tick <= duration) {
            canvas.drawLine(x(tick), axisY, x(tick), axisY + dp(4f), paint)
            canvas.drawText(time(tick), x(tick), axisY + lineHeight + dp(6f), labels)
            tick += tickMs
        }
        canvas.drawText("Elapsed session time (m:ss)", (left + right) / 2,
            axisY + lineHeight * 2 + dp(10f), labels)

        analysis.windows.forEachIndexed { index, window ->
            if (window.positive) {
                paint.color = color(R.color.app_attention_container)
                canvas.drawRect(x(window.startMs), top - dp(6f), x(window.endMs), bottom + dp(4f), paint)
            }
            paint.color = color(if (window.positive) R.color.app_attention else R.color.app_primary)
            paint.strokeWidth = dp(3f)
            canvas.drawLine(x(window.startMs), y(window.positive), x(window.endMs), y(window.positive), paint)
            val previous = analysis.windows.getOrNull(index - 1)
            // Connect steps only when two analyzed windows touch; never bridge a gap or pause.
            if (previous != null && previous.endMs == window.startMs &&
                previous.positive != window.positive) {
                canvas.drawLine(x(window.startMs), y(previous.positive),
                    x(window.startMs), y(window.positive), paint)
            }
        }
    }

    private fun time(ms: Long): String =
        String.format(Locale.US, "%d:%02d", ms / 60_000, ms / 1_000 % 60)
}
