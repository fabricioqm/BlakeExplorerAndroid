package dev.androidstorage.explorer.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import dev.androidstorage.explorer.R
import dev.androidstorage.explorer.data.AppBackground
import dev.androidstorage.explorer.data.BackgroundMode
import dev.androidstorage.explorer.data.BackgroundPicture
import dev.androidstorage.explorer.data.BackgroundUnit
import dev.androidstorage.explorer.data.FolderStyle
import kotlin.math.roundToInt

// The illustrations and how they are placed come from BlakeView, so both apps look alike.

/** Width / height of every illustration. */
private const val ART_RATIO = 864f / 1060f

/** Free space at the top of Home where the illustration is seen whole before the storage cards start. */
val HomeHeroHeight = 128.dp

/** Below this window height (a phone on its side) that space is left out: the content needs it. */
val HomeHeroMinWindowHeight = 560.dp

/** Status bar height the illustrations are composed for; with another one they move up or down. */
private val DesignStatusBar = 45.dp

private val MaxArtWidth = 480.dp

/** Home once scrolled, so that the text stays easy to read. */
private const val DIMMED = 0.45f

/** How strongly the picture shows inside folders: file names pass right over it. */
private val FolderStyle.strength: Float
    get() = when (this) {
        FolderStyle.FAINT -> 0.12f
        FolderStyle.BLURRED -> 0.32f
        // Strong at the top, where only the title and the path are: the veil covers the rest.
        FolderStyle.VEILED -> 0.45f
    }

private val BlurRadius = 24.dp

/** Width the picture is read at to blur it where Android can't (before 12): stretched, it looks blurred. */
private const val COARSE_WIDTH = 32

/** A folder's top bar, path and the line under them, below the status bar. Measured on screen; this is until then. */
private val FolderHeader = 108.dp

/** The veil lets the picture through behind the header and covers it from a little below. */
private val VeilStartAbove = 46.dp
private val VeilEndBelow = 54.dp
private const val VEIL_TOP = 0.15f
private const val VEIL_BOTTOM = 0.82f

/** True when the picture brings its own room; the others are characters cut out over nothing. */
private val BackgroundPicture.hasRoom: Boolean get() = this == BackgroundPicture.PHOTOGRAPHER

@DrawableRes
private fun BackgroundPicture.drawable(dark: Boolean): Int = when (this) {
    BackgroundPicture.PHOTOGRAPHER -> if (dark) R.drawable.gallery_photographer_dark else R.drawable.gallery_photographer_light
    BackgroundPicture.EDITOR -> R.drawable.gallery_editor
    BackgroundPicture.FIRE -> R.drawable.gallery_fire
    BackgroundPicture.CYBER -> R.drawable.gallery_cyber
    BackgroundPicture.PASTEL -> R.drawable.gallery_pastel
    BackgroundPicture.EXPLORER -> R.drawable.gallery_explorer
}

/**
 * One illustration, read from the app itself at the size it is shown. Give it [ART_RATIO].
 * [coarse]: read tiny instead, so that stretched to that size it looks blurred.
 */
@Composable
private fun BackgroundArt(picture: BackgroundPicture, modifier: Modifier = Modifier, coarse: Boolean = false) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val drawable = picture.drawable(dark)
    val context = LocalContext.current
    val model: Any = if (!coarse) drawable else remember(drawable) {
        ImageRequest.Builder(context)
            .data(drawable)
            .size(COARSE_WIDTH, (COARSE_WIDTH / ART_RATIO).roundToInt())
            .precision(Precision.EXACT)
            .build()
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier,
    )
}

/** Behind Home: [vivid] at the top of the screen, dimmed once scrolled. */
@Composable
fun HomeBackdrop(picture: BackgroundPicture?, vivid: Boolean) = AppBackdrop(picture, if (vivid) 1f else DIMMED)

/**
 * Behind a folder's list, drawn the way [style] says so that file names stay easy to read.
 * [headerPx]: height of the top bar and path, status bar included; read while drawing, 0 if not known.
 */
@Composable
fun FolderBackdrop(picture: BackgroundPicture?, style: FolderStyle, headerPx: () -> Int) = AppBackdrop(
    picture = picture,
    targetStrength = style.strength,
    blurred = style == FolderStyle.BLURRED,
    veilBelow = headerPx.takeIf { style == FolderStyle.VEILED },
)

/** Top bar that lets the illustration through when there is one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun barColorsOver(picture: BackgroundPicture?): TopAppBarColors =
    if (picture != null) TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
    else TopAppBarDefaults.topAppBarColors()

/**
 * Illustration behind a screen: the character is seen at the top right and fades out towards the
 * edges, so it blends with the theme's own background. [picture] null: plain background.
 * [targetStrength]: how strongly it shows (1 = fully). [blurred]: only a soft glow of it is left.
 * [veilBelow]: height of the header in pixels (0 if not known); below it the picture is covered.
 */
@Composable
private fun AppBackdrop(
    picture: BackgroundPicture?,
    targetStrength: Float,
    blurred: Boolean = false,
    veilBelow: (() -> Int)? = null,
) {
    val strength by animateFloatAsState(targetStrength, tween(350), label = "appBackground")
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val top = statusBar - DesignStatusBar
    val background = MaterialTheme.colorScheme.background
    val glow = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (background.luminance() < 0.5f) 0.27f else 0.18f)
    // Android 12 and later blur the drawing itself; before, the picture is read tiny and stretched.
    val realBlur = blurred && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Crossfade(
        targetState = picture,
        animationSpec = tween(600),
        label = "homePicture",
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .then(if (veilBelow != null) Modifier.veil(background, statusBar + FolderHeader, veilBelow) else Modifier)
            .graphicsLayer {
                alpha = strength
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
    ) { shown ->
        if (shown != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (realBlur) Modifier.blur(BlurRadius, BlurredEdgeTreatment.Unbounded) else Modifier)
                    .then(if (shown.hasRoom) Modifier else Modifier.artGlow(glow, top)),
            ) {
                BackgroundArt(
                    shown,
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(y = top)
                        .widthIn(max = MaxArtWidth)
                        .fillMaxWidth()
                        .aspectRatio(ART_RATIO),
                    coarse = blurred && !realBlur,
                )
            }
        }
    }
}

/**
 * Background colour over the picture, faint behind the header and nearly solid from a little below
 * it, so that the list goes over a plain background. [headerPx] is read while drawing; 0: [fallback].
 */
private fun Modifier.veil(color: Color, fallback: Dp, headerPx: () -> Int): Modifier = drawWithContent {
    drawContent()
    val header = headerPx().takeIf { it > 0 }?.toFloat() ?: fallback.toPx()
    drawRect(
        Brush.verticalGradient(
            listOf(color.copy(alpha = VEIL_TOP), color.copy(alpha = VEIL_BOTTOM)),
            startY = (header - VeilStartAbove.toPx()).coerceAtLeast(0f),
            endY = header + VeilEndBelow.toPx(),
        ),
    )
}

/** Soft light behind a character without a room of its own, so that it does not look pasted on. */
private fun Modifier.artGlow(color: Color, top: Dp): Modifier = drawBehind {
    val width = minOf(size.width, MaxArtWidth.toPx())
    val center = Offset(size.width - width * 0.45f, top.toPx() + width * 0.49f)
    drawRect(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius = width * 0.75f))
}

/** Translucent plate behind a text that sits over the illustration. */
@Composable
fun Modifier.plate(): Modifier {
    val color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f)
    return drawBehind {
        val x = 8.dp.toPx()
        val y = 3.dp.toPx()
        drawRoundRect(color, Offset(-x, -y), Size(size.width + 2 * x, size.height + 2 * y), CornerRadius(12.dp.toPx()))
    }
}

// ---------- Settings ----------

/** Picture behind Home (and folders): none, one chosen for good, or a random one among those marked. */
@Composable
fun BackgroundSection(
    background: AppBackground,
    onModeChange: (BackgroundMode) -> Unit,
    onChoose: (BackgroundPicture) -> Unit,
    onToggle: (BackgroundPicture) -> Unit,
    onOpenChange: (Boolean) -> Unit,
    onIntervalChange: (Int, BackgroundUnit) -> Unit,
    onInFoldersChange: (Boolean) -> Unit,
    onFolderStyleChange: (FolderStyle) -> Unit,
) {
    val random = background.mode == BackgroundMode.RANDOM
    // Room for text: what matters is the width of the screen compared with the size of the letters.
    val room = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() / fontScale }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (room >= 300.dp) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                BackgroundMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = background.mode == mode,
                        onClick = { onModeChange(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, BackgroundMode.entries.size),
                        icon = { if (room >= 370.dp) SegmentedButtonDefaults.Icon(background.mode == mode) },
                    ) {
                        Text(stringResource(mode.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackgroundMode.entries.forEach { mode ->
                    FilterChip(background.mode == mode, { onModeChange(mode) }, { Text(stringResource(mode.labelRes())) })
                }
            }
        }
        Text(
            when {
                background.mode == BackgroundMode.NONE -> stringResource(R.string.background_none_hint)
                !random -> stringResource(R.string.background_fixed_hint)
                background.pool.size == 1 -> stringResource(R.string.background_last_hint)
                else -> stringResource(R.string.background_random_hint, background.pool.size, BackgroundPicture.entries.size)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        if (background.mode == BackgroundMode.NONE) return@Column
        val columns = if (room >= 300.dp) 3 else 2
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .padding(vertical = 8.dp)
                .then(if (random) Modifier else Modifier.selectableGroup()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BackgroundPicture.entries.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { picture ->
                        val chosen = if (random) picture in background.pool else picture == background.fixed
                        PictureTile(
                            picture = picture,
                            chosen = chosen,
                            dimmed = random && !chosen,
                            modifier = Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.medium)
                                .then(
                                    if (random) {
                                        Modifier.toggleable(chosen, role = Role.Checkbox) { onToggle(picture) }
                                    } else {
                                        Modifier.selectable(chosen, role = Role.RadioButton) { onChoose(picture) }
                                    },
                                ),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (random) IntervalPicker(background, onOpenChange, onIntervalChange)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .toggleable(background.inFolders, role = Role.Switch) { onInFoldersChange(it) }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(stringResource(R.string.background_in_folders), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.background_in_folders_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = background.inFolders, onCheckedChange = null)
        }
        val picture = background.picture
        if (background.inFolders && picture != null) {
            FolderStylePicker(picture, background.folderStyle, columns, onFolderStyleChange)
        }
    }
}

/** One small folder screen per style, each with the picture in use behind it. */
@Composable
private fun FolderStylePicker(
    picture: BackgroundPicture,
    chosen: FolderStyle,
    columns: Int,
    onChange: (FolderStyle) -> Unit,
) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .padding(vertical = 4.dp)
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FolderStyle.entries.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { style ->
                        FolderStyleTile(
                            picture = picture,
                            style = style,
                            chosen = style == chosen,
                            modifier = Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.medium)
                                .selectable(style == chosen, role = Role.RadioButton) { onChange(style) },
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Text(
            stringResource(chosen.hintRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FolderStyleTile(picture: BackgroundPicture, style: FolderStyle, chosen: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(PREVIEW_RATIO)
                .clip(shape)
                .border(if (chosen) 3.dp else 1.dp, if (chosen) scheme.primary else scheme.outlineVariant, shape),
        ) {
            MiniFolder(picture, style)
            if (chosen) ChosenMark(Modifier.align(Alignment.TopEnd))
        }
        Text(
            stringResource(style.labelRes()),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
            color = if (chosen) scheme.onSurface else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

/** Phone width the small folder screens are laid out at before they are shrunk into their tile. */
private val PreviewWidth = 360.dp

/** Width / height of those tiles: the header and about five files. */
private const val PREVIEW_RATIO = 0.75f

/** A folder screen as it looks with [style]: laid out at phone size, then shrunk to fit. */
@Composable
private fun MiniFolder(picture: BackgroundPicture, style: FolderStyle) {
    Box(
        Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val full = PreviewWidth.roundToPx()
                val scale = constraints.maxWidth.toFloat() / full
                val screen = measurable.measure(Constraints.fixed(full, (constraints.maxHeight / scale).roundToInt()))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    screen.placeWithLayer(0, 0) {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
                }
            },
    ) {
        // Header not measured: the one drawn below has the usual size.
        FolderBackdrop(picture, style) { 0 }
        FakeFolder()
    }
}

/** Shapes in place of the title, the path and the files, which at this size could not be read anyway. */
@Composable
private fun FakeFolder() {
    val scheme = MaterialTheme.colorScheme
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Canvas(Modifier.fillMaxSize()) {
        val top = statusBar.toPx()
        fun bar(x: Dp, y: Dp, width: Dp, height: Dp, color: Color) = drawRoundRect(
            color,
            Offset(x.toPx(), top + y.toPx()),
            Size(width.toPx(), height.toPx()),
            CornerRadius(height.toPx() / 2),
        )
        // Title in the top bar, then the path under it.
        bar(64.dp, 21.dp, 120.dp, 22.dp, scheme.onSurface)
        bar(16.dp, 77.dp, 56.dp, 14.dp, scheme.onSurfaceVariant)
        bar(88.dp, 77.dp, 64.dp, 14.dp, scheme.onSurfaceVariant)
        bar(168.dp, 77.dp, 52.dp, 14.dp, scheme.primary)
        // Folders: the icon in its bubble, the name and the line under it.
        var y = FolderHeader + 14.dp
        listOf(110.dp, 150.dp, 90.dp, 130.dp, 100.dp, 140.dp).forEach { name ->
            drawRoundRect(scheme.primary.copy(alpha = 0.15f), Offset(16.dp.toPx(), top + y.toPx()), Size(44.dp.toPx(), 44.dp.toPx()), CornerRadius(12.dp.toPx()))
            drawRoundRect(scheme.primary, Offset(28.dp.toPx(), top + (y + 15.dp).toPx()), Size(20.dp.toPx(), 15.dp.toPx()), CornerRadius(3.dp.toPx()))
            bar(76.dp, y + 6.dp, name, 16.dp, scheme.onSurface)
            bar(76.dp, y + 29.dp, 170.dp, 11.dp, scheme.onSurfaceVariant)
            y += 72.dp
        }
    }
}

/** Tick at the corner of the chosen tile. */
@Composable
private fun ChosenMark(modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .padding(8.dp)
            .size(24.dp)
            .background(scheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Check, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
    }
}

/** When the random picture changes: at every opening, or after a time that is typed or adjusted one by one. */
@Composable
private fun IntervalPicker(
    background: AppBackground,
    onOpenChange: (Boolean) -> Unit,
    onIntervalChange: (Int, BackgroundUnit) -> Unit,
) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(stringResource(R.string.background_interval), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(background.onOpen, { onOpenChange(true) }, { Text(stringResource(R.string.background_on_open)) })
            FilterChip(!background.onOpen, { onOpenChange(false) }, { Text(stringResource(R.string.background_timed)) })
        }
        if (background.onOpen) return@Column
        var typed by remember { mutableStateOf(TextFieldValue(background.every.toString())) }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(background.every, focused) {
            if (!focused) typed = TextFieldValue(background.every.toString())
        }
        LaunchedEffect(focused) {
            if (focused) {
                // Once the tap has placed the cursor: what is typed replaces the old number.
                withFrameNanos { }
                typed = typed.copy(selection = TextRange(0, typed.text.length))
            }
        }
        fun step(by: Int) {
            val every = ((typed.text.toIntOrNull() ?: background.every) + by).coerceIn(AppBackground.EVERY)
            typed = TextFieldValue(every.toString(), TextRange(every.toString().length))
            onIntervalChange(every, background.unit)
        }
        val focusManager = LocalFocusManager.current
        // Takes the focus that Android may give to the screen: otherwise it would go to the number and open the keyboard.
        Spacer(Modifier.size(1.dp).focusable())
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.background_every), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
            FilledTonalIconButton(onClick = { step(-1) }) {
                Icon(Icons.Rounded.Remove, stringResource(R.string.background_less))
            }
            val amount = stringResource(R.string.background_amount)
            OutlinedTextField(
                value = typed,
                onValueChange = { new ->
                    val digits = new.text.filter { it in '0'..'9' }.take(3)
                    typed = if (digits == new.text) new else TextFieldValue(digits, TextRange(digits.length))
                    digits.toIntOrNull()?.takeIf { it in AppBackground.EVERY && it != background.every }
                        ?.let { onIntervalChange(it, background.unit) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = TextAlign.Center, fontFeatureSettings = "tnum"),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(96.dp)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = amount },
            )
            FilledTonalIconButton(onClick = { step(1) }) {
                Icon(Icons.Rounded.Add, stringResource(R.string.background_more))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackgroundUnit.entries.forEach { unit ->
                FilterChip(
                    selected = background.unit == unit,
                    onClick = { onIntervalChange(background.every, unit) },
                    label = { Text(pluralStringResource(unit.labelRes(), background.every)) },
                )
            }
        }
    }
}

@Composable
private fun PictureTile(picture: BackgroundPicture, chosen: Boolean, dimmed: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .clip(shape)
                .background(
                    Brush.radialGradient(
                        listOf(lerp(scheme.background, scheme.primaryContainer, 0.45f), lerp(scheme.background, scheme.primaryContainer, 0.12f)),
                    ),
                )
                .then(if (chosen) Modifier.border(3.dp, scheme.primary, shape) else Modifier),
        ) {
            BackgroundArt(picture, Modifier.alpha(if (dimmed) 0.4f else 1f).portrait())
            if (chosen) ChosenMark(Modifier.align(Alignment.TopEnd))
        }
        Text(
            stringResource(picture.labelRes()),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
            color = if (chosen) scheme.onSurface else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

/** Square crop around the face, which every illustration has at about the same place. */
private fun Modifier.portrait(): Modifier = layout { measurable, constraints ->
    val side = constraints.maxWidth
    val width = side * PORTRAIT_ZOOM
    val art = measurable.measure(Constraints.fixed(width.roundToInt(), (width / ART_RATIO).roundToInt()))
    layout(side, side) {
        art.place((side / 2f - width * FACE_X).roundToInt(), (side / 2f - width * FACE_Y).roundToInt())
    }
}

/** Width of the illustration compared with the tile, and place of the face in it (in widths). */
private const val PORTRAIT_ZOOM = 1.6f
private const val FACE_X = 0.55f
private const val FACE_Y = 0.40f

@StringRes
private fun BackgroundMode.labelRes(): Int = when (this) {
    BackgroundMode.NONE -> R.string.background_none
    BackgroundMode.FIXED -> R.string.background_fixed
    BackgroundMode.RANDOM -> R.string.background_random
}

@StringRes
private fun BackgroundPicture.labelRes(): Int = when (this) {
    BackgroundPicture.PHOTOGRAPHER -> R.string.picture_photographer
    BackgroundPicture.EDITOR -> R.string.picture_editor
    BackgroundPicture.FIRE -> R.string.picture_fire
    BackgroundPicture.CYBER -> R.string.picture_cyber
    BackgroundPicture.PASTEL -> R.string.picture_pastel
    BackgroundPicture.EXPLORER -> R.string.picture_explorer
}

@StringRes
private fun FolderStyle.labelRes(): Int = when (this) {
    FolderStyle.FAINT -> R.string.folder_style_faint
    FolderStyle.BLURRED -> R.string.folder_style_blurred
    FolderStyle.VEILED -> R.string.folder_style_veiled
}

@StringRes
private fun FolderStyle.hintRes(): Int = when (this) {
    FolderStyle.FAINT -> R.string.folder_style_faint_hint
    FolderStyle.BLURRED -> R.string.folder_style_blurred_hint
    FolderStyle.VEILED -> R.string.folder_style_veiled_hint
}

@PluralsRes
private fun BackgroundUnit.labelRes(): Int = when (this) {
    BackgroundUnit.SECONDS -> R.plurals.unit_seconds
    BackgroundUnit.MINUTES -> R.plurals.unit_minutes
    BackgroundUnit.HOURS -> R.plurals.unit_hours
    BackgroundUnit.DAYS -> R.plurals.unit_days
}
