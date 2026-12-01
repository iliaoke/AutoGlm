package com.autoglm.app.agent

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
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
    private var pauseResumeButton: TextView? = null
    private var takeOverButton: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isShown = false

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

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E61C1B1F"))
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
                }
                elevation = dp(6).toFloat()
            }

            val statusTv = TextView(context).apply {
                text = initialStatus
                setTextColor(Color.WHITE)
                textSize = 12f
                maxLines = 1
                setPadding(0, 0, dp(8), 0)
            }

            val takeOverBtn = TextView(context).apply {
                text = "继续"
                setTextColor(Color.WHITE)
                textSize = 12f
                visibility = View.GONE
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2E7D32"))
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener { onCompleteTakeOver() }
            }

            val pauseBtn = TextView(context).apply {
                text = "暂停"
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#49454F"))
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener { onTogglePause() }
            }

            val stopBtn = TextView(context).apply {
                text = "停止"
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#B3261E"))
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener { onStop() }
            }

            container.addView(statusTv)
            container.addView(takeOverBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) })
            container.addView(pauseBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) })
            container.addView(stopBtn)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(16)
                y = dp(96)
            }

            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f

            container.setOnTouchListener { _, event ->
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
                            windowManager.updateViewLayout(container, params)
                        } catch (_: Exception) {
                        }
                        true
                    }
                    else -> false
                }
            }

            try {
                windowManager.addView(container, params)
                rootView = container
                statusView = statusTv
                pauseResumeButton = pauseBtn
                takeOverButton = takeOverBtn
                layoutParams = params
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
            pauseResumeButton = null
            takeOverButton = null
            layoutParams = null
            isShown = false
        }
    }
}
