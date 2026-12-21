package com.example.bandoora

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

object ResponsiveUi {

    fun setupSystemBars(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.isNavigationBarContrastEnforced = false

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = true
        controller.isAppearanceLightNavigationBars = true
    }

    fun configureMenuTransitions(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                0,
                0
            )
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_CLOSE,
                0,
                0
            )
        }
    }

    fun configurePageTransitions(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                R.anim.page_enter,
                R.anim.page_exit
            )
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_CLOSE,
                R.anim.page_pop_enter,
                R.anim.page_pop_exit
            )
        }
    }

    @Suppress("DEPRECATION")
    fun applyMenuTransition(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overridePendingTransition(R.anim.menu_enter, R.anim.menu_exit)
        }
    }

    @Suppress("DEPRECATION")
    fun applyTabTransition(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overridePendingTransition(0, 0)
        }
    }

    @Suppress("DEPRECATION")
    fun applyPageTransition(activity: Activity, isClosing: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (isClosing) {
                activity.overridePendingTransition(R.anim.page_pop_enter, R.anim.page_pop_exit)
            } else {
                activity.overridePendingTransition(R.anim.page_enter, R.anim.page_exit)
            }
        }
    }

    fun applyCardTouchFeedback(view: View) {
        view.isClickable = true
        view.isFocusable = true
        val outValue = TypedValue()
        if (view.context.theme.resolveAttribute(
                android.R.attr.selectableItemBackground,
                outValue,
                true
            )
        ) {
            view.foreground = ContextCompat.getDrawable(view.context, outValue.resourceId)
        }
    }

    fun fadeInView(view: View, durationMs: Long = 160L) {
        view.animate().cancel()
        view.alpha = 0f
        view.animate()
            .alpha(1f)
            .setDuration(durationMs)
            .start()
    }

    fun applyEdgeToEdge(
        activity: Activity,
        scrollOrRootView: View,
        paddedTarget: View = scrollOrRootView,
        maxWidthDp: Int = 560
    ) {
        setupSystemBars(activity)

        if (scrollOrRootView is ViewGroup && scrollOrRootView === paddedTarget) {
            scrollOrRootView.clipToPadding = false
        }

        val baseLeft = paddedTarget.paddingLeft
        val baseTop = paddedTarget.paddingTop
        val baseRight = paddedTarget.paddingRight
        val baseBottom = paddedTarget.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(scrollOrRootView) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val extraH = extraHorizontalPaddingPx(activity, maxWidthDp)
            val bottomInset = maxOf(systemBars.bottom, ime.bottom)

            setPaddingIfChanged(
                paddedTarget,
                baseLeft + systemBars.left + extraH,
                baseTop + systemBars.top,
                baseRight + systemBars.right + extraH,
                baseBottom + bottomInset
            )

            insets
        }

        ViewCompat.requestApplyInsets(scrollOrRootView)
    }

    fun applyEdgeToEdgeWithBottomNav(
        activity: Activity,
        scrollView: View,
        bottomNav: View,
        maxContentWidthDp: Int = 960,
        maxBottomNavWidthDp: Int = 640
    ) {
        setupSystemBars(activity)

        if (scrollView is ViewGroup) {
            scrollView.clipToPadding = false
        }

        val baseScrollLeft = scrollView.paddingLeft
        val baseScrollTop = scrollView.paddingTop
        val baseScrollRight = scrollView.paddingRight
        val baseScrollBottom = scrollView.paddingBottom

        val baseNavLeft = bottomNav.paddingLeft
        val baseNavTop = bottomNav.paddingTop
        val baseNavRight = bottomNav.paddingRight
        val baseNavBottom = bottomNav.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = ime.bottom > systemBars.bottom

            val extraContentH = extraHorizontalPaddingPx(activity, maxContentWidthDp)
            val extraNavH = extraHorizontalPaddingPx(activity, maxBottomNavWidthDp)

            setPaddingIfChanged(
                scrollView,
                baseScrollLeft + systemBars.left + extraContentH,
                baseScrollTop + systemBars.top,
                baseScrollRight + systemBars.right + extraContentH,
                baseScrollBottom + if (imeVisible) ime.bottom else 0
            )

            if (imeVisible) {
                if (bottomNav.visibility != View.GONE) {
                    bottomNav.visibility = View.GONE
                }
            } else {
                if (bottomNav.visibility != View.VISIBLE) {
                    bottomNav.visibility = View.VISIBLE
                }
                setPaddingIfChanged(
                    bottomNav,
                    baseNavLeft + systemBars.left + extraNavH,
                    baseNavTop,
                    baseNavRight + systemBars.right + extraNavH,
                    baseNavBottom + systemBars.bottom
                )
            }

            insets
        }

        ViewCompat.requestApplyInsets(scrollView)
    }

    fun getListColumns(context: Context): Int {
        val widthDp = context.resources.configuration.screenWidthDp
        return if (widthDp >= 600) 2 else 1
    }

    fun getRegionColumns(context: Context): Int {
        val widthDp = context.resources.configuration.screenWidthDp
        return if (widthDp >= 600) 4 else 2
    }

    fun getCategoryColumns(context: Context): Int {
        val widthDp = context.resources.configuration.screenWidthDp
        return if (widthDp >= 600) 3 else 2
    }

    fun <T> renderResponsiveRows(
        context: Context,
        container: LinearLayout,
        items: List<T>,
        columns: Int,
        rowSpacingDp: Int = 12,
        columnSpacingDp: Int = 12,
        topMarginFirstRowDp: Int = 0,
        cardFactory: (index: Int, item: T) -> View
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        if (columns <= 1) {
            items.forEachIndexed { index, item ->
                val card = cardFactory(index, item)
                val params = (card.layoutParams as? LinearLayout.LayoutParams)
                    ?: LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                params.width = LinearLayout.LayoutParams.MATCH_PARENT
                if (index == 0 && topMarginFirstRowDp > 0) {
                    params.topMargin = dp(topMarginFirstRowDp)
                }
                params.bottomMargin = dp(rowSpacingDp)
                container.addView(card, params)
            }
            return
        }

        val halfGap = dp(columnSpacingDp / 2)
        var globalIndex = 0

        items.chunked(columns).forEachIndexed { rowIndex, rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val rowParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (rowIndex == 0 && topMarginFirstRowDp > 0) {
                    topMargin = dp(topMarginFirstRowDp)
                }
                bottomMargin = dp(rowSpacingDp)
            }
            container.addView(row, rowParams)

            for (colIndex in 0 until columns) {
                if (colIndex < rowItems.size) {
                    val card = cardFactory(globalIndex, rowItems[colIndex])
                    val existingHeight = card.layoutParams?.height
                        ?: LinearLayout.LayoutParams.WRAP_CONTENT
                    val cellParams = LinearLayout.LayoutParams(0, existingHeight, 1f).apply {
                        marginStart = if (colIndex == 0) 0 else halfGap
                        marginEnd = if (colIndex == columns - 1) 0 else halfGap
                    }
                    row.addView(card, cellParams)
                    globalIndex++
                } else {
                    val spacer = Space(context)
                    val spacerParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                        marginStart = if (colIndex == 0) 0 else halfGap
                        marginEnd = if (colIndex == columns - 1) 0 else halfGap
                    }
                    row.addView(spacer, spacerParams)
                }
            }
        }
    }

    private fun setPaddingIfChanged(
        view: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        if (view.paddingLeft != left ||
            view.paddingTop != top ||
            view.paddingRight != right ||
            view.paddingBottom != bottom
        ) {
            view.setPadding(left, top, right, bottom)
        }
    }

    private fun extraHorizontalPaddingPx(context: Context, maxWidthDp: Int): Int {
        val density = context.resources.displayMetrics.density
        val screenWidthPx = context.resources.displayMetrics.widthPixels
        val maxWidthPx = (maxWidthDp * density).toInt()
        return if (screenWidthPx > maxWidthPx) (screenWidthPx - maxWidthPx) / 2 else 0
    }
}
