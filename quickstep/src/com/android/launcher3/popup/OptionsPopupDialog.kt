/*
 * SPDX-FileCopyrightText: Project 404
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.app.WallpaperManager
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Insets
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Property
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceControl
import android.view.View
import android.view.View.ALPHA
import android.view.View.SCALE_X
import android.view.View.SCALE_Y
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManagerGlobal
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.Toast
import android.window.ScreenCaptureInternal
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.android.app.animation.Interpolators.EMPHASIZED_ACCELERATE
import com.android.app.animation.Interpolators.EMPHASIZED_DECELERATE
import com.android.app.animation.Interpolators.LINEAR
import com.android.internal.R as InternalR
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_OPTIONS_POPUP_DIALOG
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAppState
import com.android.launcher3.R
import com.android.launcher3.data.wallpaper.service.WallpaperService
import com.android.launcher3.display.DisplayController
import com.android.launcher3.display.LauncherDisplayInfo
import com.android.launcher3.logging.StatsLogManager.LauncherEvent.IGNORE
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.Themes
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * The workspace long press menu, shown like Pixel Launcher's: in a window of its own, with the
 * recent wallpapers above "Wallpaper & style".
 *
 * Tapping a recent wallpaper sets it while the menu stays open, and reveals it in a soft circle
 * growing from the tapped thumbnail. As the new wallpaper may change the theme colors, and the
 * launcher be recreated for that, the menu lives in an overlay window that outlasts the launcher
 * activity: it covers the change with a screenshot of the old wallpaper and home screen, and
 * follows the launcher to its new instance.
 *
 * Wallpapers come from [WallpaperService], which already keeps the ones set on this device.
 */
class OptionsPopupDialog
private constructor(private var launcher: Launcher?, private val anchor: Point?) :
    Application.ActivityLifecycleCallbacks {

    private val application = launcher!!.application
    private val context: Context =
        ContextThemeWrapper(
            application.createWindowContext(
                launcher!!.display!!,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                /* options= */ null,
            ),
            Themes.getActivityThemeRes(launcher!!),
        )
    private val handler = Handler(Looper.getMainLooper())
    private val lifecycleOwner = PopupLifecycleOwner()
    private val isApplying = mutableStateOf(false)
    private val root = RootView(context)
    private val popup = ComposeView(context)
    private val dialog = PopupWindowDialog(context)
    private var floatingView: LauncherFloatingView? = null
    private var revealView: RevealView? = null
    /** The screenshot being revealed, shared with the menu's cards. */
    private val revealState = mutableStateOf<WallpaperReveal?>(null)
    private val isBlurEnabled = mutableStateOf(false)
    /** Changes when the menu must be composed again, to pick up new wallpaper colors. */
    private val colorsGeneration = mutableIntStateOf(0)
    /** The earliest time to reveal the wallpaper being set. */
    private var revealNotBefore = 0L
    /** Watches for the theme overlays that come with the new wallpaper's colors. */
    private var colorChangeWatcher: SafeCloseable? = null
    /** The model reload for the new wallpaper's colors, which the reveal waits for. */
    private var colorReload: ColorReload? = null
    /** Whether new colors wait for the new wallpaper to be revealed. */
    private var hasPendingColors = false
    private var revealAnimator: Animator? = null
    private var pendingReveal: Runnable? = null
    private var isClosing = false
    private var openCloseAnimator: Animator? = null
    private val selectedWallpaperId = mutableStateOf<Long?>(null)

    private fun show(): Boolean {
        val launcher = launcher ?: return false
        val options = WorkspaceLongPressOptions.getAll(launcher)
        if (options.isEmpty()) return false
        val wallpaperItem = options.find { it.labelResId == R.string.styles_wallpaper_button_text }
        val otherItems = options.filter { it !== wallpaperItem }
        val wallpapers = loadCarousel(launcher)
        selectedWallpaperId.value = wallpapers.firstOrNull()?.id
        val configuration = launcher.resources.configuration
        val menuWidth = (homescreenPopupWidthPx(launcher) / launcher.resources.displayMetrics.density).dp
        val maxHeight = configuration.screenHeightDp.dp - OptionsPopupDimens.screenMargin * 2
        isBlurEnabled.value = launcher.activityComponent.getBlurBackgroundHelper().isBlurEnabled()

        popup.setContent {
            val generation = colorsGeneration.intValue
            val context = LocalContext.current
            val blur = isBlurEnabled.value
            // Fades to the new colors as the new wallpaper is revealed.
            val panelColor by
                animateColorAsState(
                    remember(generation, blur) { ComposeColor(blurPanelColor(context, blur)) },
                    tween(
                        context.resources.getInteger(android.R.integer.config_longAnimTime),
                        easing = LinearEasing,
                    ),
                    label = "PanelColor",
                )
            // Composed again with the new colors once the launcher is recreated for them.
            key(generation) {
                OptionsPopupContent(
                    wallpaperItem = wallpaperItem,
                    otherItems = otherItems,
                    wallpapers = wallpapers,
                    selectedWallpaperId = selectedWallpaperId,
                    isApplying = isApplying,
                    reveal = revealState,
                    isBlurEnabled = blur,
                    panelColor = panelColor,
                    menuWidth = menuWidth,
                    maxHeight = maxHeight,
                    onItemClick = ::onItemClick,
                    onWallpaperClick = { wallpaper, bounds ->
                        val previous = selectedWallpaperId.value
                        selectedWallpaperId.value = wallpaper.id
                        val inWindow = IntArray(2).also { root.getLocationInWindow(it) }
                        setWallpaper(
                            wallpaper,
                            Point(
                                bounds.centerX() - inWindow[0],
                                bounds.centerY() - inWindow[1],
                            ),
                            previous,
                        )
                    },
                )
            }
        }
        root.addView(
            popup,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.setViewTreeLifecycleOwner(lifecycleOwner)
        root.setViewTreeSavedStateRegistryOwner(lifecycleOwner)

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { onDismissed() }
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setFormat(PixelFormat.TRANSLUCENT)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(0)
            setDecorFitsSystemWindows(false)
            clearFlags(
                WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            )
            addFlags(
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
            attributes =
                attributes.apply {
                    type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = TAG
                    setBlurBehindRadius(0)
                }
        }

        dialog.show()
        application.registerActivityLifecycleCallbacks(this)
        attachToLauncher(launcher)
        return true
    }

    /** Closes the menu along with the launcher's floating views. */
    private fun attachToLauncher(launcher: Launcher) {
        floatingView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        floatingView =
            LauncherFloatingView(launcher).also {
                launcher.dragLayer.addView(it, 0, 0)
                it.open()
            }
    }

    private fun isLauncherRecreating() = launcher?.isChangingConfigurations == true

    /**
     * Whether the menu stays open when the launcher closes its floating views: while it is
     * recreated, or a wallpaper is set, which can recreate it more than once.
     */
    private fun isKeptOpen() = isLauncherRecreating() || isApplying.value || revealView != null

    fun close(animate: Boolean) {
        if (isClosing) return
        isClosing = true
        floatingView?.let {
            floatingView = null
            it.dismissSilently()
        }
        if (!animate || !popup.isLaidOut) {
            dialog.dismiss()
            return
        }
        // As ArrowPopup closes.
        openCloseAnimator?.cancel()
        openCloseAnimator =
            AnimatorSet().apply {
                playTogether(
                    popupAnimator(SCALE_X, CLOSE_DURATION_MS, 0, EMPHASIZED_ACCELERATE, 1f, 0.5f),
                    popupAnimator(SCALE_Y, CLOSE_DURATION_MS, 0, EMPHASIZED_ACCELERATE, 1f, 0.5f),
                    popupAnimator(ALPHA, FADE_DURATION_MS, CLOSE_FADE_DELAY_MS, LINEAR, 1f, 0f),
                )
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            dialog.dismiss()
                        }
                    }
                )
                start()
            }
    }

    /** Animates the menu as ArrowPopup animates itself, open or closed. */
    private fun popupAnimator(
        property: Property<View, Float>,
        duration: Long,
        startDelay: Long,
        interpolator: TimeInterpolator,
        vararg values: Float,
    ): Animator =
        ObjectAnimator.ofFloat(popup, property, *values).apply {
            setDuration(duration)
            setStartDelay(startDelay)
            setInterpolator(interpolator)
        }

    private fun animateOpen() {
        popup.alpha = 0f
        openCloseAnimator =
            AnimatorSet().apply {
                playTogether(
                    popupAnimator(ALPHA, FADE_DURATION_MS, 0, LINEAR, 0f, 1f),
                    popupAnimator(SCALE_X, OPEN_DURATION_MS, 0, EMPHASIZED_DECELERATE, 0.5f, 1.02f),
                    popupAnimator(SCALE_Y, OPEN_DURATION_MS, 0, EMPHASIZED_DECELERATE, 0.5f, 1.02f),
                    popupAnimator(
                        SCALE_X,
                        OPEN_OVERSHOOT_DURATION_MS,
                        OPEN_DURATION_MS,
                        OVERSHOOT_INTERPOLATOR,
                        1.02f,
                        1f,
                    ),
                    popupAnimator(
                        SCALE_Y,
                        OPEN_OVERSHOOT_DURATION_MS,
                        OPEN_DURATION_MS,
                        OVERSHOOT_INTERPOLATOR,
                        1.02f,
                        1f,
                    ),
                )
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            openCloseAnimator = null
                        }
                    }
                )
                start()
            }
    }

    private fun onDismissed() {
        isClosing = true
        application.unregisterActivityLifecycleCallbacks(this)
        floatingView?.let {
            floatingView = null
            it.dismissSilently()
        }
        pendingReveal?.let { handler.removeCallbacks(it) }
        stopWatchingColorChange()
        revealAnimator?.cancel()
        openCloseAnimator?.cancel()
        lifecycleOwner.destroy()
    }

    private fun onItemClick(item: PopupData) {
        val launcher = launcher ?: return
        if (item.eventId != IGNORE) {
            launcher.statsLogManager.logger().log(item.eventId)
        }
        item.popupAction(launcher, ItemInfo(), launcher.dragLayer)
        close(animate = true)
    }

    /**
     * Sets [wallpaper], first covering the screen with a screenshot of the current wallpaper and
     * home screen so that the new one can be revealed from [center].
     */
    private fun setWallpaper(wallpaper: CarouselWallpaper, center: Point, previousId: Long?) {
        if (isApplying.value) return
        isApplying.value = true
        pendingReveal?.let { handler.removeCallbacks(it) }
        revealAnimator?.cancel()
        watchColorChange()

        val launcherSurface = launcher?.dragLayer?.viewRootImpl?.surfaceControl
        val displayId = root.display?.displayId
        val location = IntArray(2).also { root.getLocationOnScreen(it) }
        val bounds =
            Rect(location[0], location[1], location[0] + root.width, location[1] + root.height)
        val coverWidth = root.width
        val coverHeight = root.height
        val thumbnailSettledAt = SystemClock.uptimeMillis() + THUMBNAIL_SETTLE_MS
        captureCover(launcherSurface, displayId, bounds, coverWidth, coverHeight) { cover ->
            if (isClosing) {
                cover?.recycle()
                return@captureCover
            }
            if (cover == null) {
                applyWallpaper(wallpaper, previousId)
                return@captureCover
            }
            // The cover's first frame waits for the tapped thumbnail to finish growing, so that
            // it doesn't take a frame from it; and so does the wallpaper change, set once covered.
            handler.postDelayed(
                { showCover(cover, wallpaper, center, previousId) },
                (thumbnailSettledAt - SystemClock.uptimeMillis()).coerceAtLeast(0L),
            )
        }
    }

    /** Covers the screen with [cover], and sets [wallpaper] once it is drawn. */
    private fun showCover(
        cover: Cover,
        wallpaper: CarouselWallpaper,
        center: Point,
        previousId: Long?,
    ) {
        if (isClosing) {
            cover.recycle()
            return
        }
        val state =
            WallpaperReveal(
                cover.screenshot,
                cover.blurSource,
                center,
                revealMaskPaint(),
                REVEAL_BLUR_RADIUS_DP * context.resources.displayMetrics.density,
            )
        val view = RevealView(context, state) { applyWallpaper(wallpaper, previousId) }
        revealView = view
        revealState.value = state
        root.addView(
            view,
            0,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    /**
     * Screenshot of the home screen without this menu. The surface mirror is exact when it comes
     * back opaque, and is taken off the main and render threads. Otherwise the current wallpaper
     * is drawn under a copy of the launcher window, which is transparent where the wallpaper shows
     * through.
     */
    private fun captureCover(
        launcherSurface: SurfaceControl?,
        displayId: Int?,
        bounds: Rect,
        coverWidth: Int,
        coverHeight: Int,
        onReady: (Cover?) -> Unit,
    ) {
        UI_HELPER_EXECUTOR.execute {
            val mirrored =
                mirroredCover(launcherSurface, displayId, bounds, coverWidth, coverHeight)
            MAIN_EXECUTOR.execute {
                when {
                    mirrored != null -> onReady(mirrored)
                    isClosing -> onReady(null)
                    else -> copyLauncherWindow(coverWidth, coverHeight, onReady)
                }
            }
        }
    }

    private fun mirroredCover(
        launcherSurface: SurfaceControl?,
        displayId: Int?,
        bounds: Rect,
        coverWidth: Int,
        coverHeight: Int,
    ): Cover? {
        val mirrored =
            if (launcherSurface != null && launcherSurface.isValid && displayId != null) {
                captureHomeScreen(displayId, launcherSurface, bounds)
            } else {
                null
            }
        if (mirrored == null) {
            Log.w(TAG, "Home screen capture failed; drawing the current wallpaper instead")
            return null
        }
        val blurSource =
            if (mirrored.width == coverWidth && mirrored.height == coverHeight) {
                scaledDown(mirrored)
            } else {
                null
            }
        if (blurSource == null || !coversScreen(blurSource)) {
            Log.w(TAG, "Home screen capture was empty; drawing the current wallpaper instead")
            blurSource?.recycle()
            mirrored.recycle()
            return null
        }
        return Cover(onGpu(mirrored), onGpu(blurSource))
    }

    private fun copyLauncherWindow(coverWidth: Int, coverHeight: Int, onReady: (Cover?) -> Unit) {
        val rootOnScreen = IntArray(2).also { root.getLocationOnScreen(it) }
        val window = launcher?.window
        val decor = window?.peekDecorView()
        if (window == null || decor == null || decor.width <= 0 || decor.height <= 0) {
            compositeCover(null, null, rootOnScreen, coverWidth, coverHeight, onReady)
            return
        }
        val windowCopy = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val decorOnScreen = IntArray(2).also { decor.getLocationOnScreen(it) }
        try {
            PixelCopy.request(
                window,
                windowCopy,
                { result ->
                    val icons =
                        if (result == PixelCopy.SUCCESS) {
                            windowCopy
                        } else {
                            Log.w(TAG, "Unable to copy the launcher window, result=$result")
                            windowCopy.recycle()
                            null
                        }
                    compositeCover(
                        icons,
                        decorOnScreen,
                        rootOnScreen,
                        coverWidth,
                        coverHeight,
                        onReady,
                    )
                },
                handler,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to copy the launcher window", e)
            windowCopy.recycle()
            compositeCover(null, decorOnScreen, rootOnScreen, coverWidth, coverHeight, onReady)
        }
    }

    private fun compositeCover(
        icons: Bitmap?,
        decorOnScreen: IntArray?,
        rootOnScreen: IntArray?,
        coverWidth: Int,
        coverHeight: Int,
        onReady: (Cover?) -> Unit,
    ) {
        UI_HELPER_EXECUTOR.execute {
            val screenshot =
                compositeHome(icons, decorOnScreen, rootOnScreen, coverWidth, coverHeight)
            val blurSource = screenshot?.let { scaledDown(it) }
            val cover =
                if (screenshot != null && blurSource != null) {
                    Cover(onGpu(screenshot), onGpu(blurSource))
                } else {
                    screenshot?.recycle()
                    null
                }
            MAIN_EXECUTOR.execute { onReady(cover) }
        }
    }

    /** Current wallpaper, with [icons] (the launcher window) drawn on top of its transparent pixels. */
    private fun compositeHome(
        icons: Bitmap?,
        decorOnScreen: IntArray?,
        rootOnScreen: IntArray?,
        coverWidth: Int,
        coverHeight: Int,
    ): Bitmap? {
        if (coverWidth <= 0 || coverHeight <= 0) return icons
        val bitmap = Bitmap.createBitmap(coverWidth, coverHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val wallpaper =
            try {
                WallpaperManager.getInstance(context.applicationContext).drawable
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to read the current wallpaper", e)
                null
            }
        if (wallpaper != null) {
            drawCenterCrop(canvas, wallpaper, coverWidth, coverHeight)
        } else {
            canvas.drawColor(Color.BLACK)
        }
        if (
            icons != null &&
                !icons.isRecycled &&
                decorOnScreen != null &&
                rootOnScreen != null
        ) {
            canvas.drawBitmap(
                icons,
                (decorOnScreen[0] - rootOnScreen[0]).toFloat(),
                (decorOnScreen[1] - rootOnScreen[1]).toFloat(),
                null,
            )
        }
        icons?.takeUnless { it.isRecycled }?.recycle()
        return bitmap
    }

    private fun applyWallpaper(wallpaper: CarouselWallpaper, previousId: Long?) {
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val applied =
                try {
                    runBlocking(Dispatchers.IO) {
                        WallpaperService.INSTANCE.get(appContext)
                            .applyWallpaper(wallpaper.wallpaper, WallpaperManager.getInstance(appContext))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Unable to apply wallpaper", e)
                    false
                }
            MAIN_EXECUTOR.execute {
                if (isClosing) return@execute
                if (applied) {
                    // Leaves the system time to show the new wallpaper, and the launcher to update.
                    revealNotBefore = SystemClock.uptimeMillis() + STATIC_WALLPAPER_REVEAL_DELAY_MS
                    revealWhenHomeScreenReady()
                } else {
                    isApplying.value = false
                    selectedWallpaperId.value = previousId
                    stopWatchingColorChange()
                    removeRevealView()
                    close(animate = true)
                    Toast.makeText(
                            appContext,
                            R.string.set_wallpaper_error_message,
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                }
            }
        }
    }

    private fun scheduleReveal(delay: Long) {
        pendingReveal?.let { handler.removeCallbacks(it) }
        val reveal = Runnable { reveal() }
        pendingReveal = reveal
        handler.postDelayed(reveal, delay)
    }

    /**
     * Theme overlays change with the new wallpaper's colors. The launcher is then recreated, and
     * its model reloads and rebinds the home screen with recolored icons; the screenshot stays
     * until that is done, or the icons change color in front of the new wallpaper.
     */
    private fun watchColorChange() {
        stopWatchingColorChange()
        val listenable = DisplayController.INSTANCE.get(context).listenable ?: return
        colorChangeWatcher =
            listenable.forEachChange(MAIN_EXECUTOR) { _, flags ->
                val isColorChange =
                    (flags and (LauncherDisplayInfo.CHANGE_OVERLAYS or
                        LauncherDisplayInfo.CHANGE_UI_MODE)) != 0
                if (isColorChange && isApplying.value && colorReload == null) {
                    colorReload =
                        ColorReload(
                            SystemClock.uptimeMillis(),
                            LauncherAppState.getInstance(context).model.lastLoadId,
                        )
                }
            }
    }

    private fun stopWatchingColorChange() {
        colorChangeWatcher?.close()
        colorChangeWatcher = null
        colorReload = null
    }

    /**
     * Reveals the new wallpaper once the launcher, recreated for its colors, has rebound and drawn
     * its home screen; but no sooner than the wallpaper was to be revealed anyway.
     */
    private fun revealWhenHomeScreenReady() {
        val giveUpAt = SystemClock.uptimeMillis() + MAX_HOME_SCREEN_WAIT_MS
        val waitForHomeScreen =
            object : Runnable {
                override fun run() {
                    if (pendingReveal !== this) return
                    val launcher = launcher
                    val now = SystemClock.uptimeMillis()
                    val isReady = isHomeScreenReady(launcher, now)
                    if (!isReady && now < giveUpAt) {
                        handler.postDelayed(this, FRAME_POLL_MS)
                        return
                    }
                    if (launcher == null || launcher.isDestroyed) {
                        reveal()
                        return
                    }
                    // Revealed anyway if the launcher doesn't draw.
                    val waitForDraw = Runnable { reveal() }
                    pendingReveal = waitForDraw
                    handler.postDelayed(waitForDraw, MAX_LAUNCHER_WAIT_MS)
                    val observer = launcher.dragLayer.viewTreeObserver
                    if (observer.isAlive) {
                        observer.registerFrameCommitCallback {
                            if (pendingReveal !== waitForDraw) return@registerFrameCommitCallback
                            scheduleReveal(LAUNCHER_SETTLE_DELAY_MS)
                        }
                    }
                    launcher.dragLayer.invalidate()
                }
            }
        pendingReveal?.let { handler.removeCallbacks(it) }
        pendingReveal = waitForHomeScreen
        handler.post(waitForHomeScreen)
    }

    private fun isHomeScreenReady(launcher: Launcher?, now: Long): Boolean {
        // Followed on every poll, so a reload bound before the wallpaper is due isn't missed.
        val isRecolored = colorReload?.let { isColorReloadBound(it, launcher, now) } ?: true
        if (now < revealNotBefore || launcher == null) return false
        if (launcher.isDestroyed || launcher.isChangingConfigurations) return false
        if (!launcher.dragLayer.isAttachedToWindow || launcher.isWorkspaceLoading) return false
        return isRecolored
    }

    private fun isColorReloadBound(reload: ColorReload, launcher: Launcher?, now: Long): Boolean {
        if (now - reload.since > MAX_COLOR_RELOAD_WAIT_MS) return true
        val firstPage = launcher?.workspace?.getChildAt(0)
        if (reload.boundPage == null) {
            // The reload has started; the home screen is rebound with new pages once it loads.
            if (LauncherAppState.getInstance(context).model.lastLoadId != reload.loadId) {
                reload.boundPage = firstPage
            }
            return false
        }
        return firstPage != null && firstPage !== reload.boundPage
    }

    private fun reveal() {
        pendingReveal = null
        stopWatchingColorChange()
        // The new colors come in with the new wallpaper. The menu is composed again with them
        // before the circle starts growing, so the reveal doesn't start on a long frame.
        if (hasPendingColors) {
            hasPendingColors = false
            colorsGeneration.intValue++
        }
        isApplying.value = false
        val view = revealView ?: return
        val start = Runnable { startReveal(view) }
        pendingReveal = start
        handler.postDelayed(start, MAX_POPUP_FRAME_WAIT_MS)
        val observer = popup.viewTreeObserver
        if (observer.isAlive) {
            observer.registerFrameCommitCallback {
                if (pendingReveal !== start) return@registerFrameCommitCallback
                handler.removeCallbacks(start)
                handler.post(start)
            }
        }
        popup.invalidate()
    }

    private fun startReveal(view: RevealView) {
        pendingReveal = null
        if (revealView !== view) return
        val center = view.state.center
        val corner =
            maxOf(
                hypot(center.x.toDouble(), center.y.toDouble()),
                hypot((root.width - center.x).toDouble(), center.y.toDouble()),
                hypot(center.x.toDouble(), (root.height - center.y).toDouble()),
                hypot((root.width - center.x).toDouble(), (root.height - center.y).toDouble()),
            )
        // Past the corner by the feather, so the soft edge clears the screen before the cover
        // is removed.
        val radius = corner.toFloat() + view.state.blurPx
        revealAnimator =
            ValueAnimator.ofFloat(0f, radius).apply {
                setDuration(
                    context.resources.getInteger(android.R.integer.config_longAnimTime).toLong()
                )
                interpolator = REVEAL_INTERPOLATOR
                addUpdateListener {
                    view.state.setRevealRadius(it.animatedValue as Float)
                    view.invalidate()
                    popup.invalidate()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            revealAnimator = null
                            removeRevealView()
                            // Closes now if the launcher was left while the wallpaper was set.
                            if (launcher?.isStarted != true) close(animate = false)
                        }
                    }
                )
                start()
            }
    }

    private fun removeRevealView() {
        revealView?.let { root.removeView(it) }
        revealView = null
        revealState.value = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity !is Launcher || isClosing || activity === launcher) return
        val current = launcher
        if (current == null || current.isDestroyed || current.isChangingConfigurations) {
            launcher = activity
        }
    }

    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity !is Launcher || activity !== launcher || isClosing) return
        attachToLauncher(activity)
        // The launcher is recreated when the theme changes, as with the new wallpaper's colors;
        // the menu outlives it, so it takes up the new colors itself.
        (context as ContextThemeWrapper).setTheme(Themes.getActivityThemeRes(activity))
        isBlurEnabled.value = activity.activityComponent.getBlurBackgroundHelper().isBlurEnabled()
        if (isApplying.value) {
            hasPendingColors = true
        } else {
            colorsGeneration.intValue++
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity === launcher && !isKeptOpen()) close(animate = false)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity !== launcher) return
        if (!isKeptOpen()) close(animate = false)
        launcher = null
    }

    override fun onActivityStarted(activity: Activity) {}

    override fun onActivityResumed(activity: Activity) {}

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    /** The window content: places the menu next to [anchor], and closes it on outside taps. */
    private inner class RootView(context: Context) : FrameLayout(context) {

        private var hasAnimatedOpen = false

        init {
            clipChildren = false
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (popup.parent !== this) return
            val insets =
                rootWindowInsets?.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                ) ?: Insets.NONE
            val density = resources.displayMetrics.density
            val width = popup.measuredWidth
            val height = popup.measuredHeight
            val location = IntArray(2).also { getLocationOnScreen(it) }
            val center =
                anchor?.let { Point(it.x - location[0], it.y - location[1]) }
                    ?: Point(this.width / 2, this.height / 2)

            // Same 40px box Launcher.showDefaultOptions builds around the touch.
            val inset = 20
            val targetRect =
                Rect(center.x - inset, center.y - inset, center.x + inset, center.y + inset)
            val arrowWidth = (ARROW_WIDTH_DP * density).toInt()
            val arrowOffset = (ARROW_CENTER_OFFSET_DP * density).toInt() - arrowWidth / 2
            val xOffset = targetRect.width() / 2 - arrowOffset - arrowWidth / 2
            val extraVerticalSpace = (EXTRA_VERTICAL_SPACE_DP * density).toInt()
            val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL

            val leftAlignedX = targetRect.left + xOffset
            val rightAlignedX = targetRect.right - width - xOffset
            val fitsLeftAligned = leftAlignedX + width < this.width - insets.right
            val fitsRightAligned = rightAlignedX > insets.left
            var isLeftAligned =
                if (isRtl) !fitsRightAligned && fitsLeftAligned
                else fitsLeftAligned || !fitsRightAligned
            var x = if (isLeftAligned) leftAlignedX else rightAlignedX
            var y = targetRect.top - extraVerticalSpace - height
            var isAbove = y > insets.top
            if (!isAbove) y = targetRect.bottom + extraVerticalSpace
            if (y + height > this.height - insets.bottom) {
                // Too tall to fit above or below: centered vertically, next to the target.
                y = (this.height - height) / 2
                isAbove = true
                val rightSide = targetRect.right
                val leftSide = targetRect.left - width
                isLeftAligned = if (isRtl) leftSide <= 0 else rightSide + width < this.width
                x = if (isLeftAligned) rightSide else leftSide
            }
            x = x.coerceIn(insets.left, maxOf(insets.left, this.width - insets.right - width))
            y = y.coerceIn(insets.top, maxOf(insets.top, this.height - insets.bottom - height))
            popup.layout(x, y, x + width, y + height)

            if (!hasAnimatedOpen && height > 0) {
                hasAnimatedOpen = true
                val arrowCenter = arrowOffset + arrowWidth / 2f
                popup.pivotX = if (isLeftAligned) arrowCenter else width - arrowCenter
                popup.pivotY = if (isAbove) height.toFloat() else 0f
                animateOpen()
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (
                event.actionMasked == MotionEvent.ACTION_DOWN &&
                    (event.x < popup.left ||
                        event.x > popup.right ||
                        event.y < popup.top ||
                        event.y > popup.bottom)
            ) {
                close(animate = true)
            }
            return true
        }
    }

    private inner class PopupWindowDialog(context: Context) :
        Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) {

        @Deprecated("Deprecated in Java")
        override fun onBackPressed() {
            close(animate = true)
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            super.onWindowFocusChanged(hasFocus)
            // E.g. the notification shade was pulled down.
            if (!hasFocus && !isKeptOpen()) close(animate = true)
        }
    }

    /** Lets the launcher close the menu like its own floating views, e.g. when going home. */
    private inner class LauncherFloatingView(context: Context) :
        AbstractFloatingView(context, null) {

        fun open() {
            mIsOpen = true
        }

        /** Removes this view without closing the menu. */
        fun dismissSilently() {
            mIsOpen = false
            (parent as? ViewGroup)?.removeView(this)
        }

        override fun handleClose(animate: Boolean) {
            if (!mIsOpen) return
            mIsOpen = false
            (parent as? ViewGroup)?.removeView(this)
            if (floatingView !== this) return
            if (isKeptOpen()) {
                // Stays attached to the launcher, to close with it later.
                this@OptionsPopupDialog.handler.post {
                    val launcher = launcher
                    if (
                        floatingView === this &&
                            !isClosing &&
                            launcher != null &&
                            !launcher.isDestroyed &&
                            !launcher.isChangingConfigurations
                    ) {
                        attachToLauncher(launcher)
                    }
                }
                return
            }
            floatingView = null
            this@OptionsPopupDialog.close(animate)
        }

        // Rebind safe, so that the home screen rebinding for new wallpaper colors keeps the menu.
        override fun isOfType(type: Int) = (type and TYPE_OPTIONS_POPUP_DIALOG) != 0

        override fun onControllerInterceptTouchEvent(ev: MotionEvent) = false
    }

    /** Lifecycle for the menu's Compose content, which has no activity of its own. */
    private class PopupLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle
            get() = registry

        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        init {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    /**
     * A model reload for new theme colors, seen [since] while the model's last load was [loadId].
     * [boundPage] is the home screen's first page when the reload started; it is replaced once the
     * reload is bound.
     */
    private class ColorReload(val since: Long, val loadId: Int) {
        var boundPage: View? = null
    }

    /** A [screenshot] to cover the screen with, and the smaller copy the cards blur. */
    private class Cover(val screenshot: Bitmap, val blurSource: Bitmap) {
        fun recycle() {
            screenshot.recycle()
            blurSource.recycle()
        }
    }

    /** Erases a soft circle, as the reveal erases the screenshot. */
    private fun revealMaskPaint() =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }

    /** Covers the screen with [state]'s screenshot, less the circle erased from it. */
    private class RevealView(
        context: Context,
        val state: WallpaperReveal,
        private val onShown: () -> Unit,
    ) : View(context) {

        private var isShown = false
        private val screenshotShader =
            BitmapShader(state.screenshot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        /** The screenshot over black, so its transparent pixels don't show the new wallpaper. */
        private val coverShader =
            ComposeShader(
                LinearGradient(0f, 0f, 0f, 1f, Color.BLACK, Color.BLACK, Shader.TileMode.CLAMP),
                screenshotShader,
                PorterDuff.Mode.SRC_OVER,
            )
        private val shaderMatrix = Matrix()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var eraseShader: Shader? = null

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val screenshot = state.screenshot
            if (screenshot.isRecycled) return
            shaderMatrix.setScale(
                width.toFloat() / screenshot.width,
                height.toFloat() / screenshot.height,
            )
            screenshotShader.setLocalMatrix(shaderMatrix)
            // The soft circle is erased in the same pass the screenshot is drawn in. An offscreen
            // layer for a DST_OUT erase costs full screen buffers on every frame of the wipe.
            val erase = if (state.radius > 0f) state.maskPaint.shader else null
            if (erase !== eraseShader || paint.shader == null) {
                eraseShader = erase
                paint.shader =
                    if (erase == null) coverShader
                    else ComposeShader(coverShader, erase, PorterDuff.Mode.DST_OUT)
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            if (!isShown) {
                isShown = true
                post { onShown() }
            }
        }
    }

    companion object {
        private const val TAG = "OptionsPopupDialog"

        // ArrowPopup's open and close animation.
        private const val OPEN_DURATION_MS = 200L
        private const val OPEN_OVERSHOOT_DURATION_MS = 200L
        private const val CLOSE_DURATION_MS = 233L
        private const val CLOSE_FADE_DELAY_MS = 150L
        private const val FADE_DURATION_MS = 83L
        private val OVERSHOOT_INTERPOLATOR = PathInterpolator(0.3f, 0f, 0.33f, 1f)

        // ArrowPopup's placement: popup_arrow_width, popup_arrow_horizontal_center_offset, and
        // popup_arrow_height + popup_arrow_vertical_offset + popup_vertical_padding.
        private const val ARROW_WIDTH_DP = 12
        private const val ARROW_CENTER_OFFSET_DP = 26
        private const val EXTRA_VERTICAL_SPACE_DP = 13

        /** How long a tapped thumbnail takes to grow, with the carousel's default spring. */
        private const val THUMBNAIL_SETTLE_MS = 200L
        /** Size of the screenshot the cards blur, relative to the screen. */
        private const val BLUR_SOURCE_SCALE = 4
        private const val STATIC_WALLPAPER_REVEAL_DELAY_MS = 750L
        /** How long a recreated launcher is left to settle after drawing, before it's revealed. */
        private const val LAUNCHER_SETTLE_DELAY_MS = 100L
        private const val FRAME_POLL_MS = 16L
        private const val MAX_LAUNCHER_WAIT_MS = 1000L
        /** Longest the screenshot waits for the home screen, once the wallpaper is set. */
        private const val MAX_HOME_SCREEN_WAIT_MS = 5000L
        /** Longest the screenshot waits for the home screen to rebind with new colors. */
        private const val MAX_COLOR_RELOAD_WAIT_MS = 2500L
        /** Longest the wipe waits for the menu to draw with the new colors. */
        private const val MAX_POPUP_FRAME_WAIT_MS = 100L
        /** Feather of the reveal, the same width as Pixel's blurred erase. */
        private const val REVEAL_BLUR_RADIUS_DP = 75f
        private val REVEAL_INTERPOLATOR = PathInterpolator(0f, 0f, 0.7f, 1f)

        private const val THUMBNAIL_SIZE_DP = 140

        /** Width of the previous homescreen options popup, so the carousel fills the same row. */
        private fun homescreenPopupWidthPx(launcher: Launcher): Int {
            val screenWidth = launcher.deviceProfile.deviceProperties.widthPx
            val maxWidth =
                launcher.resources.getDimensionPixelSize(R.dimen.homescreen_options_popup_max_width)
            val minWidth = launcher.resources.getDimensionPixelSize(R.dimen.bg_popup_item_width)
            val fraction = if (launcher.deviceProfile.deviceProperties.isPhone) 0.80f else 0.50f
            return (screenWidth * fraction).toInt().coerceIn(minWidth, maxWidth)
        }

        /**
         * Shows the menu for a long press at ([x], [y]) in the drag layer, or in the middle of the
         * screen when they are negative.
         *
         * @return whether the menu is shown.
         */
        @JvmStatic
        fun show(launcher: Launcher, x: Float, y: Float): Boolean {
            if (launcher.display == null) return false
            val anchor =
                if (x < 0 || y < 0) {
                    null
                } else {
                    val location = IntArray(2).also { launcher.dragLayer.getLocationOnScreen(it) }
                    Point(x.toInt() + location[0], y.toInt() + location[1])
                }
            return try {
                OptionsPopupDialog(launcher, anchor).show()
            } catch (e: RuntimeException) {
                Log.e(TAG, "Unable to show the options popup", e)
                false
            }
        }

        /** Color of a blurred card, or of an opaque one when blur is off. */
        private fun blurPanelColor(context: Context, isBlurEnabled: Boolean): Int {
            if (!isBlurEnabled) {
                return context.getColor(R.color.blur_shade_panel_fallback)
            }
            val shade =
                ColorUtils.compositeColors(
                    context.getColor(R.color.blur_shade_panel_fg),
                    context.getColor(R.color.blur_shade_panel_bg),
                )
            val surface =
                try {
                    context.getColor(InternalR.color.customColorSurfaceEffect0)
                } catch (e: RuntimeException) {
                    context.getColor(R.color.materialColorSurfaceContainer)
                }
            return ColorUtils.compositeColors(surface, shade)
        }

        /**
         * The wallpapers saved by [WallpaperService], current one first, with thumbnails decoded
         * for the carousel. Seeds the current wallpaper into the database the first time.
         */
        private fun loadCarousel(launcher: Launcher): List<CarouselWallpaper> {
            val service = WallpaperService.INSTANCE.get(launcher)
            val target =
                (THUMBNAIL_SIZE_DP * launcher.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            return runBlocking(Dispatchers.IO) {
                var wallpapers =
                    runCatching { service.getTopWallpapers() }.getOrDefault(emptyList())
                if (wallpapers.isEmpty()) {
                    runCatching { service.saveWallpaper(WallpaperManager.getInstance(launcher)) }
                    wallpapers =
                        runCatching { service.getTopWallpapers() }.getOrDefault(emptyList())
                }
                wallpapers.mapNotNull { wallpaper ->
                    val thumbnail = decodeThumbnail(wallpaper.imagePath, target) ?: return@mapNotNull null
                    CarouselWallpaper(
                        id = wallpaper.id,
                        wallpaper = wallpaper,
                        thumbnail = thumbnail,
                        placeholderColor = placeholderColor(thumbnail),
                    )
                }
            }
        }

        private fun decodeThumbnail(path: String, target: Int): Bitmap? =
            runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    var sample = 1
                    while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) {
                        sample *= 2
                    }
                    BitmapFactory.decodeFile(
                        path,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
                .getOrNull()

        private fun placeholderColor(bitmap: Bitmap): Int =
            runCatching { bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) }
                .getOrDefault(Color.TRANSPARENT)

        /** True when [bitmap] looks like a photo of the home screen, not an empty capture. */
        private fun coversScreen(bitmap: Bitmap): Boolean {
            if (bitmap.width < 2 || bitmap.height < 2) return false
            return try {
                val samples = 4
                var opaque = 0
                var minLum = 255
                var maxLum = 0
                for (iy in 1..samples) {
                    for (ix in 1..samples) {
                        val color =
                            bitmap.getPixel(
                                bitmap.width * ix / (samples + 1),
                                bitmap.height * iy / (samples + 1),
                            )
                        if (Color.alpha(color) > 240) opaque++
                        val lum = (Color.red(color) + Color.green(color) + Color.blue(color)) / 3
                        if (lum < minLum) minLum = lum
                        if (lum > maxLum) maxLum = lum
                    }
                }
                opaque >= samples * samples / 2 && maxLum - minLum > 8
            } catch (e: RuntimeException) {
                false
            }
        }

        /** A copy of [bitmap] at a [BLUR_SOURCE_SCALE] of its size, with pixels the CPU can read. */
        private fun scaledDown(bitmap: Bitmap): Bitmap? {
            val readable =
                if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, /* isMutable= */ false) ?: return null
                } else {
                    bitmap
                }
            val scaled =
                Bitmap.createScaledBitmap(
                    readable,
                    (readable.width / BLUR_SOURCE_SCALE).coerceAtLeast(1),
                    (readable.height / BLUR_SOURCE_SCALE).coerceAtLeast(1),
                    /* filter= */ true,
                )
            if (readable !== bitmap && readable !== scaled) readable.recycle()
            return scaled
        }

        /**
         * [bitmap] as a hardware bitmap, uploaded on this thread rather than on the render thread
         * the first time it's drawn.
         */
        private fun onGpu(bitmap: Bitmap): Bitmap {
            if (bitmap.config == Bitmap.Config.HARDWARE) return bitmap
            val hardware = bitmap.copy(Bitmap.Config.HARDWARE, /* isMutable= */ false)
            if (hardware == null) return bitmap
            bitmap.recycle()
            return hardware
        }

        /** Draws [drawable] center-cropped to [width] by [height], as the wallpaper is shown. */
        private fun drawCenterCrop(canvas: Canvas, drawable: Drawable, width: Int, height: Int) {
            val bitmap = (drawable as? BitmapDrawable)?.bitmap
            val sourceWidth = bitmap?.width ?: drawable.intrinsicWidth
            val sourceHeight = bitmap?.height ?: drawable.intrinsicHeight
            if (sourceWidth <= 0 || sourceHeight <= 0) {
                drawable.setBounds(0, 0, width, height)
                drawable.draw(canvas)
                return
            }
            val scale = max(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
            val dx = (width - sourceWidth * scale) / 2f
            val dy = (height - sourceHeight * scale) / 2f
            if (bitmap != null) {
                val matrix =
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(dx, dy)
                    }
                canvas.drawBitmap(bitmap, matrix, null)
                return
            }
            val save = canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            drawable.setBounds(0, 0, sourceWidth, sourceHeight)
            drawable.draw(canvas)
            canvas.restoreToCount(save)
        }

        /**
         * Captures the wallpaper and the launcher window, without this menu's window, within
         * [bounds] of the display.
         */
        private fun captureHomeScreen(
            displayId: Int,
            launcherSurface: SurfaceControl,
            bounds: Rect,
        ): Bitmap? {
            val wallpaperMirror =
                try {
                    WindowManagerGlobal.getInstance().mirrorWallpaperSurface(displayId)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Unable to mirror the wallpaper", e)
                    null
                } ?: return null
            val launcherMirror = SurfaceControl.mirrorSurface(launcherSurface)
            val container = SurfaceControl.Builder().setName("$TAG screenshot").build()
            return try {
                SurfaceControl.Transaction()
                    .reparent(wallpaperMirror, container)
                    .setLayer(wallpaperMirror, -1)
                    .reparent(launcherMirror, container)
                    .setLayer(launcherMirror, 0)
                    .apply(/* sync= */ true)
                ScreenCaptureInternal.captureLayers(container, bounds, /* frameScale= */ 1f)
                    ?.asBitmap()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to capture the home screen", e)
                null
            } finally {
                container.release()
                launcherMirror.release()
                wallpaperMirror.release()
            }
        }
    }
}
