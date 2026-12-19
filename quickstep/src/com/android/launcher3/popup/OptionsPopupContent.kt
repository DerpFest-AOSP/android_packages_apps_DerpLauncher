/*
 * SPDX-FileCopyrightText: Project 404
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.launcher3.R
import com.android.launcher3.data.wallpaper.Wallpaper
import com.android.launcher3.popup.ui.PopupMenuItemDimens.popupMenuItemHeight
import com.android.launcher3.popup.ui.PopupMenuItemDimens.popupMenuItemHorizontalPadding
import com.android.launcher3.popup.ui.PopupMenuItemDimens.popupMenuItemIconSpacerWidth
import com.android.launcher3.popup.ui.PopupMenuStyles

/** A saved wallpaper shown in the long-press carousel. */
class CarouselWallpaper(
    val id: Long,
    val wallpaper: Wallpaper,
    val thumbnail: Bitmap,
    val placeholderColor: Int,
)

/**
 * The content of [OptionsPopupDialog]: a column of cards, blurred when blur is enabled. The
 * wallpaper carousel sits under "Wallpaper & style", at the same size as the previous popup.
 *
 * @param wallpaperItem The "Wallpaper & style" option, if there is one.
 * @param otherItems The other options, in order.
 * @param wallpapers The recent wallpapers, the current one first. The carousel shows when there is
 *   at least one.
 * @param selectedWallpaperId The wallpaper checked in the carousel.
 * @param isApplying Whether a wallpaper is being set, which disables the carousel.
 * @param reveal The screenshot covering the screen while a new wallpaper is revealed, if any.
 * @param isBlurEnabled Whether the cards blur what is behind them.
 * @param panelColor The color of the cards, over what they blur.
 * @param menuWidth Width of the previous homescreen options popup.
 * @param maxHeight The tallest the menu can be; it scrolls past that.
 * @param onItemClick Called with a tapped option.
 * @param onWallpaperClick Called with a tapped wallpaper other than the selected one, and its
 *   bounds in the window.
 */
@Composable
fun OptionsPopupContent(
    wallpaperItem: PopupData?,
    otherItems: List<PopupData>,
    wallpapers: List<CarouselWallpaper>,
    selectedWallpaperId: MutableState<Long?>,
    isApplying: MutableState<Boolean>,
    reveal: State<WallpaperReveal?>,
    isBlurEnabled: Boolean,
    panelColor: Color,
    menuWidth: Dp,
    maxHeight: Dp,
    onItemClick: (PopupData) -> Unit,
    onWallpaperClick: (CarouselWallpaper, Rect) -> Unit,
) {
    val cardCount = otherItems.size + if (wallpaperItem != null) 1 else 0
    fun positionOf(index: Int) =
        when {
            cardCount == 1 -> ItemPosition.ALL
            index == 0 -> ItemPosition.TOP
            index == cardCount - 1 -> ItemPosition.BOTTOM
            else -> ItemPosition.MIDDLE
        }
    Column(
        modifier =
            Modifier.width(menuWidth)
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(vertical = OptionsPopupDimens.contentSpacerHeight),
        verticalArrangement = Arrangement.spacedBy(OptionsPopupDimens.contentSpacerHeight),
    ) {
        var index = 0
        if (wallpaperItem != null) {
            OptionsItemContainer(positionOf(index++), isBlurEnabled, panelColor, reveal) {
                Column {
                    OptionsMenuItem(wallpaperItem, onItemClick)
                    if (wallpapers.isNotEmpty()) {
                        WallpaperCarousel(
                            wallpapers,
                            selectedWallpaperId,
                            isApplying.value,
                            onWallpaperClick,
                        )
                    }
                }
            }
        }
        otherItems.forEach {
            OptionsItemContainer(positionOf(index++), isBlurEnabled, panelColor, reveal) {
                OptionsMenuItem(it, onItemClick)
            }
        }
    }
}

/** Where a card is in the menu, which decides which of its corners are rounded. */
enum class ItemPosition {
    TOP,
    MIDDLE,
    BOTTOM,
    ALL,
}

/**
 * The screenshot of the old wallpaper and home screen that covers the screen while a new wallpaper
 * is set, and is then erased from [center] outwards.
 *
 * The cards blur what is behind the menu's window, which shows the new wallpaper before the
 * screenshot is erased; so they draw a blurred copy of the screenshot too, erased in the same way.
 * They blur [blurSource], a smaller copy of the screenshot, which looks the same once blurred.
 *
 * The erase is a radial falloff of [blurPx] rather than a [android.graphics.BlurMaskFilter]: a
 * hardware canvas drops mask filters, which turns the wipe into a hard circle.
 */
class WallpaperReveal(
    val screenshot: Bitmap,
    val blurSource: Bitmap,
    val center: Point,
    val maskPaint: Paint,
    val blurPx: Float,
) {
    /** The radius of the circle erased from the screenshot, not counting the soft edge. */
    var radius by mutableFloatStateOf(0f)

    private var blurredScreenshot: RenderNode? = null

    /** Grows the erased circle. The soft edge is centered on [value]. */
    fun setRevealRadius(value: Float) {
        val outer = value + blurPx
        if (outer > 0f) {
            val innerStop = ((value - blurPx).coerceAtLeast(0f) / outer).coerceIn(0f, 0.98f)
            val feather = 1f - innerStop
            val stops =
                floatArrayOf(
                    0f,
                    innerStop,
                    innerStop + feather * 0.35f,
                    innerStop + feather * 0.7f,
                    1f,
                )
            for (i in 1 until stops.size) {
                if (stops[i] <= stops[i - 1]) {
                    stops[i] = (stops[i - 1] + 0.001f).coerceAtMost(1f)
                }
            }
            maskPaint.shader =
                RadialGradient(
                    center.x.toFloat(),
                    center.y.toFloat(),
                    outer,
                    ERASE_COLORS,
                    stops,
                    Shader.TileMode.CLAMP,
                )
        }
        radius = value
    }

    /** Erases the soft circle. [radius] is the solid edge; the falloff extends [blurPx] past it. */
    fun drawErase(canvas: Canvas) {
        if (radius <= 0f) return
        canvas.drawCircle(center.x.toFloat(), center.y.toFloat(), radius + blurPx, maskPaint)
    }

    /** Draws the screenshot blurred by [blurRadius], as the cards blur what is behind them. */
    fun drawBlurredScreenshot(canvas: Canvas, blurRadius: Float) {
        val scaleX = screenshot.width.toFloat() / blurSource.width
        val scaleY = screenshot.height.toFloat() / blurSource.height
        val node =
            blurredScreenshot
                ?: RenderNode("WallpaperRevealBlur")
                    .apply {
                        setPosition(0, 0, blurSource.width, blurSource.height)
                        setRenderEffect(
                            RenderEffect.createBlurEffect(
                                blurRadius / scaleX,
                                blurRadius / scaleY,
                                Shader.TileMode.CLAMP,
                            )
                        )
                        val recording = beginRecording()
                        recording.drawColor(android.graphics.Color.BLACK)
                        recording.drawBitmap(blurSource, 0f, 0f, null)
                        endRecording()
                    }
                    .also { blurredScreenshot = it }
        val count = canvas.save()
        canvas.scale(scaleX, scaleY)
        canvas.drawRenderNode(node)
        canvas.restoreToCount(count)
    }

    private companion object {
        val ERASE_COLORS =
            intArrayOf(
                android.graphics.Color.BLACK,
                android.graphics.Color.BLACK,
                android.graphics.Color.argb(128, 0, 0, 0),
                android.graphics.Color.argb(32, 0, 0, 0),
                android.graphics.Color.TRANSPARENT,
            )
    }
}

/** A card of the menu, which blurs what is behind it when blur is enabled. */
@Composable
private fun OptionsItemContainer(
    position: ItemPosition,
    isBlurEnabled: Boolean,
    panelColor: Color,
    reveal: State<WallpaperReveal?>,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val topRadius =
        if (position == ItemPosition.TOP || position == ItemPosition.ALL) {
            OptionsPopupDimens.cornerRadius
        } else {
            OptionsPopupDimens.innerCornerRadius
        }
    val bottomRadius =
        if (position == ItemPosition.BOTTOM || position == ItemPosition.ALL) {
            OptionsPopupDimens.cornerRadius
        } else {
            OptionsPopupDimens.innerCornerRadius
        }
    val topRadiusPx = with(density) { topRadius.toPx() }
    val bottomRadiusPx = with(density) { bottomRadius.toPx() }
    val blurRadius = with(density) { OptionsPopupDimens.blurRadius.toPx() }
    val blurDrawable =
        remember {
            view.getViewRootImpl()?.createBackgroundBlurDrawable()?.apply {
                setBlurRadius(blurRadius.toInt())
                setCornerRadius(topRadiusPx, topRadiusPx, bottomRadiusPx, bottomRadiusPx)
                setVisible(false, false)
            }
        }
    DisposableEffect(blurDrawable) { onDispose { blurDrawable?.setVisible(false, false) } }
    var positionInReveal by remember { mutableStateOf(Offset.Zero) }
    val blurModifier =
        if (isBlurEnabled) {
            Modifier.onGloballyPositioned { coordinates ->
                    val parentLocation = IntArray(2)
                    (view.parent as? View)?.getLocationInWindow(parentLocation)
                    val inWindow = coordinates.positionInWindow()
                    positionInReveal =
                        Offset(
                            inWindow.x - parentLocation[0],
                            inWindow.y - parentLocation[1],
                        )
                }
                .drawBehind {
                    drawIntoCanvas { canvas ->
                        val nativeCanvas = canvas.nativeCanvas
                        blurDrawable?.let {
                            it.setVisible(true, false)
                            it.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                            it.draw(nativeCanvas)
                        }
                        reveal.value?.let {
                            drawReveal(nativeCanvas, it, positionInReveal, blurRadius)
                        }
                    }
                }
        } else {
            SideEffect { blurDrawable?.setVisible(false, false) }
            Modifier
        }
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .clip(
                    RoundedCornerShape(
                        topStart = topRadius,
                        topEnd = topRadius,
                        bottomStart = bottomRadius,
                        bottomEnd = bottomRadius,
                    )
                )
                .then(blurModifier)
                .background(panelColor)
    ) {
        content()
    }
}

/** Draws what the blur would show of [reveal]'s screenshot behind a card at [cardPosition]. */
private fun DrawScope.drawReveal(
    canvas: Canvas,
    reveal: WallpaperReveal,
    cardPosition: Offset,
    blurRadius: Float,
) {
    if (!canvas.isHardwareAccelerated) return
    // Read so this draw restarts as the circle grows.
    if (reveal.radius < 0f) return
    val count = canvas.saveLayer(0f, 0f, size.width, size.height, null)
    canvas.translate(-cardPosition.x, -cardPosition.y)
    reveal.drawBlurredScreenshot(canvas, blurRadius)
    reveal.drawErase(canvas)
    canvas.restoreToCount(count)
}

/** An option, as PopupMenuItem shows them on a blurred menu. */
@Composable
private fun OptionsMenuItem(item: PopupData, onClick: (PopupData) -> Unit) {
    val title = stringResource(item.labelResId)
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    Surface(
        modifier = Modifier.fillMaxWidth().height(popupMenuItemHeight),
        shape = RoundedCornerShape(OptionsPopupDimens.itemCornerRadius),
        color =
            if (!isHovered) Color.Transparent
            else colorResource(R.color.materialColorSurfaceVariant),
        border =
            if (isFocused) BorderStroke(3.dp, colorResource(R.color.materialColorSecondary))
            else null,
    ) {
        Row(
            modifier =
                Modifier.fillMaxSize()
                    .hoverable(interactionSource)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                    ) {
                        onClick(item)
                    }
                    .padding(horizontal = popupMenuItemHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(item.iconResId),
                contentDescription = null,
                modifier = Modifier.size(OptionsPopupDimens.itemIconSize),
                tint = colorResource(R.color.materialColorOnSurface),
            )
            Spacer(modifier = Modifier.width(popupMenuItemIconSpacerWidth))
            Text(
                text = title,
                color = colorResource(R.color.materialColorOnSurface),
                style = PopupMenuStyles.popupMenuItemTextStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The recent wallpapers; the selected one is wider and checked. */
@Composable
private fun WallpaperCarousel(
    wallpapers: List<CarouselWallpaper>,
    selectedId: MutableState<Long?>,
    isApplying: Boolean,
    onClick: (CarouselWallpaper, Rect) -> Unit,
) {
    // Same row as WallpaperCarouselView: 72dp chips in an 84dp row, selected landscape tile and
    // round pills scaled to the menu width.
    val selectedWidth = dimensionResource(R.dimen.wallpaper_carousel_selected_width)
    val pillWidth = dimensionResource(R.dimen.wallpaper_carousel_pill_width)
    val selectedRadius = dimensionResource(R.dimen.wallpaper_carousel_selected_radius)
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .height(dimensionResource(R.dimen.wallpaper_carousel_height))
                .padding(
                    horizontal = dimensionResource(R.dimen.wallpaper_carousel_horizontal_padding),
                    vertical = dimensionResource(R.dimen.wallpaper_carousel_vertical_padding),
                ),
        horizontalArrangement =
            Arrangement.spacedBy(dimensionResource(R.dimen.wallpaper_carousel_item_gap)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        wallpapers.forEachIndexed { index, wallpaper ->
            val isSelected = wallpaper.id == selectedId.value
            val weight by
                animateFloatAsState(
                    if (isSelected) selectedWidth.value else pillWidth.value,
                    label = "WallpaperTileWeight",
                )
            val selectedFraction =
                ((weight - pillWidth.value) / (selectedWidth.value - pillWidth.value))
                    .coerceIn(0f, 1f)
            var bounds by remember { mutableStateOf(Rect()) }
            WallpaperTile(
                wallpaper = wallpaper,
                description =
                    stringResource(
                        R.string.recent_wallpaper_content_description,
                        index + 1,
                        wallpapers.size,
                    ),
                isSelected = isSelected,
                isApplying = isSelected && isApplying,
                enabled = !isApplying,
                tileShape = carouselTileShape(selectedFraction, selectedRadius),
                onClick = {
                    if (!isSelected) {
                        selectedId.value = wallpaper.id
                        onClick(wallpaper, bounds)
                    }
                },
                modifier =
                    Modifier.weight(weight)
                        .height(dimensionResource(R.dimen.wallpaper_carousel_selected_height))
                        .onGloballyPositioned {
                            val r = it.boundsInWindow()
                            bounds =
                                Rect(
                                    r.left.toInt(),
                                    r.top.toInt(),
                                    r.right.toInt(),
                                    r.bottom.toInt(),
                                )
                        },
            )
        }
    }
}

/** Selected tiles use the fixed radius; the others are pills (radius half their width). */
private fun carouselTileShape(selectedFraction: Float, selectedRadius: Dp): Shape =
    object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
            Outline.Rounded(
                RoundRect(
                    0f,
                    0f,
                    size.width,
                    size.height,
                    CornerRadius(
                        with(density) {
                            val selectedPx = selectedRadius.toPx()
                            val pillPx = size.width / 2f
                            (pillPx + (selectedPx - pillPx) * selectedFraction)
                                .coerceIn(0f, minOf(size.width, size.height) / 2f)
                        }
                    ),
                )
            )
    }

@Composable
private fun WallpaperTile(
    wallpaper: CarouselWallpaper,
    description: String,
    isSelected: Boolean,
    isApplying: Boolean,
    enabled: Boolean,
    tileShape: Shape,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val checkSize = dimensionResource(R.dimen.wallpaper_carousel_check_size)
    Box(
        modifier =
            modifier
                .semantics { selected = isSelected }
                .clip(tileShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .background(Color(wallpaper.placeholderColor)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = remember(wallpaper) { wallpaper.thumbnail.asImageBitmap() },
            contentDescription = description,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (isSelected) {
            Box(
                modifier =
                    Modifier.size(checkSize)
                        .background(colorResource(android.R.color.system_accent1_300), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isApplying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(checkSize),
                        color = colorResource(android.R.color.system_accent1_900),
                        strokeWidth = OptionsPopupDimens.progressStrokeWidth,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_wallpaper_selected),
                        contentDescription = null,
                        modifier = Modifier.size(checkSize * 0.56f),
                        tint = colorResource(android.R.color.system_accent1_900),
                    )
                }
            }
        }
    }
}

/** Sizes of the options popup cards. The carousel uses the wallpaper_carousel_* dimens. */
object OptionsPopupDimens {
    val cornerRadius = 32.dp
    val innerCornerRadius = 4.dp
    val blurRadius = 34.dp
    val contentSpacerHeight = 2.dp
    val itemCornerRadius = 24.dp
    val itemIconSize = 24.dp
    val progressStrokeWidth = 2.dp
    /** Space kept free above and below the menu. */
    val screenMargin = 40.dp
}
