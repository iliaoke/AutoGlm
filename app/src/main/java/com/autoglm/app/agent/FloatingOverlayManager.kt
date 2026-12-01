package com.autoglm.app.agent

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class FloatingOverlayManager(
    private val context: Context,
    private val onTogglePause: () -> Unit,
    private val onCompleteTakeOver: () -> Unit,
    private val onStop: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: LinearLayout? = null
    private var statusView: TextView? = null
    private var toggleExpandButton: TextView? = null
    private var pauseResumeButton: TextView? = null
    private var takeOverButton: TextView? = null
    private var logScrollView: ScrollView? = null
    private var logTextView: TextView? = null
    private var isShown = false
    private var isExpanded = true
    private val logBuffer = StringBuilder()

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun show(initialStatus: String = "准备中...") {
        if (!Settings.canDrawOverlays(context)) return
        mainHandler.post {
            if (isShown) {
                statusView?.text = initialStatus
                return@post
            }

            logBuffer.clear()
            isExpanded = true

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E61C1B1F"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
                }
                elevation = dp(6).toFloat()
            }

            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val statusTv = TextView(context).apply {
                text = initialStatus
                setTextColor(Color.WHITE)
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            val expandBtn = TextView(context).apply {
                text = "收起"
                setTextColor(Color.parseColor("#D0BCFF"))
                textSize = 11f
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    isExpanded = !isExpanded
                    logScrollView?.visibility = if (isExpanded) View.VISIBLE else View.GONE
                    text = if (isExpanded) "收起" else "展开"
                }
            }

            val takeOverBtn = TextView(context).apply {
                text = "继续"
                setTextColor(Color.WHITE)
                textSize = 11f
                visibility = View.GONE
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2E7D32"))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener { onCompleteTakeOver() }
            }

            val pauseBtn = TextView(context).apply {
                text = "暂停"
                setTextColor(Color.WHITE)
                textSize = 11f
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#49454F"))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener { onTogglePause() }
            }

            val stopBtn = TextView(context).apply {
                text = "停止"
                setTextColor(Color.WHITE)
                textSize = 11f
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#B3261E"))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener { onStop() }
            }

            topBar.addView(
                statusTv,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
            )
            topBar.addView(expandBtn)
            topBar.addView(
                takeOverBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
            )
            topBar.addView(
                pauseBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
            )
            topBar.addView(stopBtn)

            val logTv = TextView(context).apply {
                text = "等待模型输出..."
                setTextColor(Color.parseColor("#E6E1E5"))
                textSize = 11f
                setLineSpacing(dp(2).toFloat(), 1.0f)
            }

            val scrollView = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                setPadding(0, dp(6), 0, 0)
                addView(
                    logTv,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            root.addView(
                topBar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            root.addView(
                scrollView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(110)
                )
            )

            val params = WindowManager.LayoutParams(
                dp(300),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(12)
                y = dp(84)
            }

            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f

            topBar.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Exception) {
                        }
                        true
                    }
                    else -> false
                }
            }

            try {
                windowManager.addView(root, params)
                rootView = root
                statusView = statusTv
                toggleExpandButton = expandBtn
                pauseResumeButton = pauseBtn
                takeOverButton = takeOverBtn
                logScrollView = scrollView
                logTextView = logTv
                isShown = true
            } catch (_: Exception) {
            }
        }
    }

    fun updateStatus(status: String) {
        mainHandler.post {
            statusView?.text = status
        }
    }

    fun appendProcessLog(chunk: String) {
        if (chunk.isEmpty()) return
        mainHandler.post {
            if (!isShown) return@post
            logBuffer.append(chunk)
            if (logBuffer.length > 2000) {
                logBuffer.delete(0, logBuffer.length - 1500)
            }
            logTextView?.text = logBuffer.toString().trimStart()
            logScrollView?.post {
                logScrollView?.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    fun setPaused(paused: Boolean) {
        mainHandler.post {
            pauseResumeButton?.text = if (paused) "继续" else "暂停"
        }
    }

    fun setTakeOverMode(message: String?) {
        mainHandler.post {
            if (message != null) {
                statusView?.text = "需人工接管"
                takeOverButton?.visibility = View.VISIBLE
                pauseResumeButton?.visibility = View.GONE
            } else {
                takeOverButton?.visibility = View.GONE
                pauseResumeButton?.visibility = View.VISIBLE
            }
        }
    }

    fun setVisibleForScreenshot(visible: Boolean) {
        mainHandler.post {
            rootView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    fun dismiss() {
        mainHandler.post {
            if (isShown && rootView != null) {
                try {
                    windowManager.removeView(rootView)
                } catch (_: Exception) {
                }
            }
            rootView = null
            statusView = null
            toggleExpandButton = null
            pauseResumeButton = null
            takeOverButton = null
            logScrollView = null
            logTextView = null
            logBuffer.clear()
            isShown = false
        }
    }
}
