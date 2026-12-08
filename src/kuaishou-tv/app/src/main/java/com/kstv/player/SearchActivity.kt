package com.kstv.player

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.kstv.player.data.KsApi
import com.kstv.player.ui.Views
import kotlinx.coroutines.launch

/**
 * 手动入口：粘贴快手作品链接 / 分享短链 / photoId，直接在大屏播。
 * 电视上不方便打字时，可以用 adb 输入：
 *   adb shell input text "https://v.kuaishou.com/xxxxx"
 */
class SearchActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildRoot())
        input.requestFocus()
    }

    private fun buildRoot(): View {
        val ctx = this
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FF0F0F12"))
            setPadding(Views.dp(ctx, 120), Views.dp(ctx, 60), Views.dp(ctx, 120), Views.dp(ctx, 60))
        }

        root.addView(
            Views.text(ctx, "输入作品链接或 ID", 30f, Color.WHITE, true),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            Views.text(
                ctx,
                "支持：photoId、www.kuaishou.com/short-video/xxx、v.kuaishou.com 分享短链",
                14f,
                Color.parseColor("#FF9A9AA6")
            ).apply { setPadding(0, Views.dp(ctx, 10), 0, Views.dp(ctx, 26)) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        input = EditText(ctx).apply {
            hint = "3xabcdefghijklmn"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#FF5A5A66"))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setPadding(Views.dp(ctx, 20), Views.dp(ctx, 16), Views.dp(ctx, 20), Views.dp(ctx, 16))
            setBackgroundColor(Color.parseColor("#FF1C1C22"))
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER
                ) {
                    resolveAndPlay()
                    true
                } else {
                    false
                }
            }
        }
        root.addView(
            input,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Views.dp(ctx, 60))
        )

        hint = Views.text(ctx, "输入后按「确认键」或回车开始播放", 14f, Color.parseColor("#FF6E6E7A"))
            .apply { setPadding(0, Views.dp(ctx, 20), 0, 0) }
        root.addView(hint)

        return root
    }

    private fun resolveAndPlay() {
        val raw = input.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) {
            hint.text = "先输入内容"
            return
        }
        hint.text = "解析中…"
        lifecycleScope.launch {
            val photoId = KsApi.extractPhotoId(raw)
            if (photoId.isNullOrBlank()) {
                hint.text = "没认出 photoId，请换成作品链接或纯 ID"
                return@launch
            }
            hint.text = "photoId = $photoId"
            startActivity(
                Intent(this@SearchActivity, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_PHOTO_IDS, arrayOf(photoId))
            )
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            resolveAndPlay()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            // 电视遥控器上没有方便的输入法时，用一个示例 id 快速验证链路
            input.setText("3xzibjusiv4d78w")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}