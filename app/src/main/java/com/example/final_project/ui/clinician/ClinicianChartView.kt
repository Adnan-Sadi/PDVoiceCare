package com.example.final_project.ui.clinician

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View
import androidx.core.content.ContextCompat
import com.example.final_project.R
import java.util.Locale

// The same small chart draws historical voice levels and weekday phrase counts.
// Its values and optional target come from the selected patient's saved data.
internal class ClinicianChartView(
    context: Context,
    private val samples: List<Sample>,
    private val bars: Boolean = false,
    private val reference: Float? = null
) : View(context) {

    data class Sample(
        val label: String,
        val value: Float?,
        val upcoming: Boolean = false
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val labels = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f * resources.displayMetrics.scaledDensity
    }

    private val dashed = DashPathEffect(
        floatArrayOf(dp(6f), dp(4f)),
        0f
    )

    private val values = samples.mapNotNull { it.value } + listOfNotNull(reference)
    private val minimum = if (bars) 0f else
        kotlin.math.floor(((values.minOrNull() ?: -40f) - 5f) / 5f) * 5f
    private val maximum = if (bars) maxOf(1f, values.maxOrNull() ?: 1f) else
        maxOf(minimum + 10f, kotlin.math.ceil(((values.maxOrNull() ?: -30f) + 5f) / 5f) * 5f)

    private val target = reference

    private val lineHeight: Float
        get() = labels.fontMetrics.run { bottom - top }

    private val plotLeft: Float
        get() = labels.measureText(number(minimum)) + dp(12f)

    private val plotTop: Float
        get() = lineHeight + dp(8f)

    private val plotBottom: Float
        get() = plotTop + dp(176f)

    init {
        // Ordinary TextViews below each chart provide its accessible equivalent.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun dp(value: Float): Float {
        return value * resources.displayMetrics.density
    }

    private fun color(resource: Int): Int {
        return ContextCompat.getColor(context, resource)
    }

    private fun number(value: Float): String {
        return String.format(Locale.US, "%.1f", value).removeSuffix(".0")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Grow the chart when font sizes increase instead of shrinking labels.
        // Its parent allows horizontal scrolling when necessary.
        val strings = samples.flatMap { it.label.lines() } +
                samples.mapNotNull { it.value }.map { number(it) }

        val columnWidth = maxOf(
            dp(40f),
            (strings.maxOfOrNull { labels.measureText(it) } ?: 0f) + dp(16f)
        )

        val labelRows = samples.maxOfOrNull {
            it.label.lines().size
        } ?: 1

        val desiredWidth = (
                plotLeft +
                        maxOf(1, samples.size) * columnWidth +
                        dp(12f)
                ).toInt()

        val desiredHeight = (
                plotBottom +
                        dp(16f) +
                        labelRows * lineHeight
                ).toInt()

        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val left = plotLeft
        val right = width - dp(8f)
        val bottom = plotBottom
        val metrics = labels.fontMetrics

        fun y(value: Float): Float {
            // Larger dBFS values appear higher, meaning closer to zero.
            return bottom -
                    (value - minimum) / (maximum - minimum) *
                    (bottom - plotTop)
        }

        val ticks = (0..4).map { minimum + (maximum - minimum) * it / 4f }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1f)
        paint.color = color(R.color.app_outline)
        labels.color = color(R.color.app_text_secondary)
        labels.textAlign = Paint.Align.RIGHT

        ticks.forEach { tick ->
            val position = y(tick)

            // Leave the reference line dashed rather than drawing solid behind it.
            if (tick != target) {
                canvas.drawLine(left, position, right, position, paint)
            }

            canvas.drawText(
                number(tick),
                left - dp(8f),
                position - (metrics.ascent + metrics.descent) / 2f,
                labels
            )
        }

        // Draw the left and bottom axes.
        canvas.drawLine(left, plotTop, left, bottom, paint)
        canvas.drawLine(left, bottom, right, bottom, paint)

        // The nearby TextView labels this dashed target line.
        paint.color = color(R.color.app_text_secondary)
        paint.strokeWidth = dp(2f)
        paint.pathEffect = dashed
        target?.let { canvas.drawLine(left, y(it), right, y(it), paint) }
        paint.pathEffect = null

        val slotWidth = (right - left) / maxOf(1, samples.size)
        var previous: Pair<Float, Float>? = null

        labels.textAlign = Paint.Align.CENTER

        samples.forEachIndexed { index, sample ->
            val x = left + slotWidth * (index + 0.5f)
            val value = sample.value

            if (bars) {
                val halfBar = slotWidth * 0.25f

                when {
                    sample.upcoming -> {
                        // An outlined bar means an upcoming day, not a missed day.
                        paint.color = color(R.color.app_outline)
                        paint.style = Paint.Style.STROKE
                        paint.pathEffect = dashed

                        canvas.drawRect(
                            x - halfBar,
                            y(maximum),
                            x + halfBar,
                            bottom,
                            paint
                        )

                        paint.pathEffect = null
                    }

                    value != null -> {
                        paint.style = Paint.Style.FILL
                        paint.color = color(
                            if (target != null && value >= target) {
                                R.color.app_success
                            } else {
                                R.color.app_primary
                            }
                        )

                        canvas.drawRect(
                            x - halfBar,
                            y(value),
                            x + halfBar,
                            bottom,
                            paint
                        )

                        // A visible zero marker distinguishes today from missing data.
                        if (value == 0f) {
                            canvas.drawCircle(x, bottom, dp(4f), paint)
                        }
                    }

                    else -> {
                        labels.color = color(R.color.app_text_secondary)
                        canvas.drawText("—", x, bottom - dp(8f), labels)
                    }
                }
            } else {
                if (value != null) {
                    val position = y(value)

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(3f)
                    paint.color = color(R.color.app_primary)

                    previous?.let { point ->
                        canvas.drawLine(
                            point.first,
                            point.second,
                            x,
                            position,
                            paint
                        )
                    }

                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(x, position, dp(5f), paint)
                    previous = x to position
                } else {
                    // Missing values break the line and never become zero dBFS.
                    previous = null
                }
            }

            if (value != null && !sample.upcoming) {
                labels.color = color(R.color.app_text_primary)
                canvas.drawText(
                    number(value),
                    x,
                    y(value) - dp(8f),
                    labels
                )
            }

            labels.color = color(R.color.app_text_secondary)

            sample.label.lines().forEachIndexed { row, label ->
                canvas.drawText(
                    label,
                    x,
                    bottom + dp(8f) - metrics.top + row * lineHeight,
                    labels
                )
            }
        }
    }
}