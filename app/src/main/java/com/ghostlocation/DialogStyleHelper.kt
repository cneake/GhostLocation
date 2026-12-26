package com.ghostlocation

import android.app.AlertDialog as PlatformAlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/**
 * 统一美化 AlertDialog 按钮，与摇杆弹窗保持一致的「实体彩色按钮」风格：
 *   - 确定/主操作：青底 + 白色加粗
 *   - 取消/中性：灰底描边 + 灰字加粗
 *
 * 说明：主题层已通过 buttonBar{Positive,Negative,Neutral}ButtonStyle 全局覆盖，
 * 这里作为双保险，兼容 platform AlertDialog 与个别不吃主题属性的场景。
 * 禁止再把按钮还原成 Material3 默认文字按钮（深色下渲染成深紫，几乎不可见）。
 */
object DialogStyleHelper {

    fun styleDialog(dialog: AlertDialog) {
        applyStyle(dialog)
    }

    fun styleDialogPlatform(dialog: PlatformAlertDialog) {
        applyStylePlatform(dialog)
    }

    fun styleDialogAny(obj: Any?) {
        try {
            when (obj) {
                is AlertDialog -> applyStyle(obj)
                is PlatformAlertDialog -> applyStylePlatform(obj)
            }
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun applyStyle(dialog: AlertDialog) {
        try {
            dialog.window?.decorView?.post {
                setButtonStyle(dialog.getButton(AlertDialog.BUTTON_POSITIVE), dialog, primary = true)
                setButtonStyle(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), dialog, primary = false)
                setButtonStyle(dialog.getButton(AlertDialog.BUTTON_NEUTRAL), dialog, primary = false)
            }
        } catch (e: Exception) { /* ignore */ }
    }

    private fun applyStylePlatform(dialog: PlatformAlertDialog) {
        try {
            dialog.window?.decorView?.post {
                setButtonStyle(dialog.getButton(PlatformAlertDialog.BUTTON_POSITIVE), dialog, primary = true)
                setButtonStyle(dialog.getButton(PlatformAlertDialog.BUTTON_NEGATIVE), dialog, primary = false)
                setButtonStyle(dialog.getButton(PlatformAlertDialog.BUTTON_NEUTRAL), dialog, primary = false)
            }
        } catch (e: Exception) { /* ignore */ }
    }

    private fun setButtonStyle(btn: Button?, dialog: android.app.Dialog, primary: Boolean) {
        btn ?: return
        val ctx = dialog.context

        // 背景：主操作青底，次要/中性灰底描边
        btn.setBackgroundResource(
            if (primary) R.drawable.bg_dialog_btn_primary else R.drawable.bg_dialog_btn_secondary
        )
        // 文字色：青底配纯白，灰底配次级文本色（保证任何深浅模式下都清晰可读）
        btn.setTextColor(
            if (primary) Color.WHITE else ContextCompat.getColor(ctx, R.color.text_secondary)
        )
        btn.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        btn.textSize = 14f
        btn.isAllCaps = false
        // 不留阴影，避免文字发虚
        btn.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)

        val padH = dp(ctx, 14f)
        val minW = dp(ctx, 64f)
        val minH = dp(ctx, 38f)
        btn.setPadding(padH, btn.paddingTop, padH, btn.paddingBottom)
        btn.minWidth = minW
        btn.minimumWidth = minW
        btn.minHeight = minH
        btn.minimumHeight = minH

        // 按钮之间留间距，避免两个实体按钮贴在一起
        (btn.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.marginStart = dp(ctx, 6f)
            btn.layoutParams = lp
        }
    }

    private fun dp(ctx: android.content.Context, v: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics
        ).toInt()
}
