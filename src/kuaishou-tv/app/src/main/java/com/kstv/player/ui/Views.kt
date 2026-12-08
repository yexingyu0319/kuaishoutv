package com.kstv.player.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.kstv.player.R

/** 纯代码构建的小工具，避免一堆 XML 布局与 binding 类。 */
object Views {

    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun text(
        context: Context,
        content: CharSequence,
        sizeSp: Float = 14f,
        color: Int = Color.WHITE,
        bold: Boolean = false
    ): TextView = TextView(context).apply {
        text = content
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        includeFontPadding = false
    }

    fun singleLine(view: TextView, ellipsize: TextUtils.TruncateAt = TextUtils.TruncateAt.END) {
        view.maxLines = 1
        view.ellipsize = ellipsize
    }

    fun topicCard(context: Context): View {
        val card = FrameLayout(context)
        card.background = ContextCompat.getDrawable(context, R.drawable.bg_card_selector)
        card.isFocusable = true
        card.isClickable = true
        card.isFocusableInTouchMode = true

        val label = text(context, "", 17f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 14))
        }
        card.addView(
            label,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )
        card.tag = label
        return card
    }

    fun countBadge(context: Context): TextView = text(context, "", 11f, Color.parseColor("#FFB3B3BF")).apply {
        gravity = Gravity.CENTER
    }

    /** 半透明渐变遮罩，用于视频信息浮层可读性。 */
    fun scrim(context: Context, top: Boolean): View {
        val v = View(context)
        val colors = if (top) {
            intArrayOf(0xB3000000.toInt(), 0x00000000)
        } else {
            intArrayOf(0x00000000, 0xCC000000.toInt())
        }
        v.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
        return v
    }

    fun wrap(width: Int, height: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height)
}