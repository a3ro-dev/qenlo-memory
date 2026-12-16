package dev.a3ro.qenlomemory.bubble

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import dev.a3ro.qenlomemory.R
import dev.a3ro.qenlomemory.brain
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Memory
import dev.a3ro.qenlomemory.ui.contextBlock
import dev.a3ro.qenlomemory.ui.copy
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The bubble. What it may do is narrow on purpose (and is what the in-app disclosure promises):
 *
 *  - it only receives "which window is in front" events, from every app, to know when to show and hide the bubble
 *  - it shows the bubble only while one of [Sources.packages] is in front
 *  - it reads window content only when you tap the bubble, and then only the focused text box of that AI app
 *  - it changes that text box only when you press Add, with the memories you ticked; you send the message yourself
 *  - nothing is logged, nothing goes over the network (the app has no INTERNET permission)
 *
 * Views are plain Android views: an accessibility service has no Compose lifecycle to host Compose in.
 */
class BubbleService : AccessibilityService() {
    private val scope = MainScope()
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var bubble: View? = null
    private var panel: View? = null
    private var aiPackage: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        when {
            pkg in Sources.packages -> {
                if (pkg != aiPackage) hidePanel()
                aiPackage = pkg
                showBubble()
            }
            pkg == packageName || isKeyboard(pkg) || pkg == "com.android.systemui" -> {} // our own sheet, a keyboard, the shade
            else -> { aiPackage = null; hideAll() }
        }
    }

    override fun onInterrupt() {
        aiPackage = null
        hideAll()
    }

    override fun onDestroy() {
        hideAll()
        scope.cancel()
        super.onDestroy()
    }

    private fun isKeyboard(pkg: String) =
        getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == pkg }

    // ---------------------------------------------------------------- the bubble

    private fun showBubble() {
        if (bubble != null) return
        val view = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = font(600)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = round(INK, dp(18).toFloat())
            contentDescription = "Recall from qenlo-memory"
            setOnClickListener { recall() }
        }
        wm.addView(view, params(Gravity.END or Gravity.CENTER_VERTICAL, focusable = false).apply { x = dp(8) })
        bubble = view
    }

    private fun hideAll() {
        bubble?.let { runCatching { wm.removeView(it) } }; bubble = null
        hidePanel()
    }

    private fun hidePanel() {
        panel?.let { runCatching { wm.removeView(it) } }; panel = null
    }

    // ---------------------------------------------------------------- tap: read the message box, recall, offer

    /** the AI app's focused text box, or its first editable one. Only called after a tap on the bubble. */
    private fun messageBox(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != aiPackage) return null // only ever the AI app in front
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isEditable) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
        }
        return null
    }

    private fun typed(box: AccessibilityNodeInfo): String =
        if (box.isShowingHintText) "" else box.text?.toString().orEmpty()

    private fun recall() {
        val box = messageBox()
        val query = box?.let(::typed).orEmpty().trim()
        if (box == null || query.isEmpty()) {
            showPanel(listOf(note("Type your question in the message box first, then tap qenlo-memory again.")), null)
            return
        }
        showPanel(listOf(note("Looking through your memories.")), null)
        val loadingPanel = panel ?: return
        scope.launch {
            val hits = runCatching { brain.read { it.recall(query, k = 5) } }.getOrDefault(emptyList())
            // A dismissal, app switch, or newer tap replaces or removes this request's panel.
            if (panel !== loadingPanel) return@launch
            if (hits.isEmpty()) { showPanel(listOf(note("Nothing related saved yet.")), null); return@launch }
            val boxes = hits.map { h ->
                CheckBox(this@BubbleService).apply {
                    text = h.memory.text.take(240)
                    tag = h.memory
                    setTextColor(INK); textSize = 14f; typeface = font(400)
                    setPadding(dp(6), dp(8), 0, dp(8))
                }
            }
            showPanel(boxes, onAdd = {
                val chosen = boxes.filter { it.isChecked }.map { it.tag as Memory }
                if (chosen.isNotEmpty()) insert(chosen)
            })
        }
    }

    /** add the ticked memories under what you typed. The box is found again, in case the app redrew it. */
    private fun insert(chosen: List<Memory>) {
        val block = contextBlock(chosen)
        val box = messageBox()
        val set = box != null && box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, typed(box).trimEnd() + "\n\n" + block)
        })
        // some apps draw their own input box that accessibility can't edit: hand the memories over by clipboard instead
        if (!set) {
            copy(this, block)
            Toast.makeText(this, "Copied. Paste it into your message.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPanel(rows: List<View>, onAdd: (() -> Unit)?) {
        hidePanel()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { list.addView(it) }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
            addView(button("Close", primary = false) { hidePanel() })
            if (onAdd != null) addView(button("Add to message", primary = true) { onAdd(); hidePanel() })
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = round(Color.WHITE, dp(14).toFloat(), stroke = LINE)
            addView(TextView(context).apply {
                text = "From your memories"; setTextColor(SOFT); textSize = 12f; typeface = font(500)
            })
            addView(ScrollView(context).apply { addView(list) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(buttons)
        }
        wm.addView(card, params(Gravity.BOTTOM, focusable = false).apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            y = dp(96)
        })
        panel = card
    }

    // ---------------------------------------------------------------- small view helpers

    private fun note(s: String) = TextView(this).apply {
        text = s; setTextColor(INK); textSize = 14f; typeface = font(400); setPadding(0, dp(8), 0, dp(4))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f; typeface = font(500)
        setTextColor(if (primary) Color.WHITE else INK)
        background = if (primary) round(INK, dp(10).toFloat()) else round(Color.WHITE, dp(10).toFloat(), stroke = LINE)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        minHeight = dp(44)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun params(gravity: Int, focusable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).also { it.gravity = gravity }

    private fun round(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun font(weight: Int): Typeface {
        val base = ResourcesCompat.getFont(this, R.font.public_sans) ?: Typeface.DEFAULT
        return if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, weight, false) else base
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        val INK = Color.parseColor("#111214")
        val SOFT = Color.parseColor("#5D6168")
        val LINE = Color.parseColor("#E3E5E8")
    }
}
