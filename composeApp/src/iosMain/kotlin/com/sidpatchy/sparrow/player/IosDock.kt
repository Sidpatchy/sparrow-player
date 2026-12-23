@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.viewinterop.*
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSSelectorFromString
import platform.UIKit.*
import platform.darwin.NSObject

private val dockInterop = UIKitInteropProperties(
    interactionMode = UIKitInteropInteractionMode.NonCooperative,
    isNativeAccessibilityEnabled = true,
    placedAsOverlay = true,
)
private val revealingInterop = UIKitInteropProperties(
    interactionMode = null, isNativeAccessibilityEnabled = false, placedAsOverlay = true,
)

// UIKitView creates the native view before Compose gives it a size. Constrain
// the controls to the material's content view rather than copying its initial bounds.
private fun UIView.pinInside(parent: UIView, horizontal: Double = 0.0, vertical: Double = 0.0) {
    parent.addSubview(this)
    translatesAutoresizingMaskIntoConstraints = false
    NSLayoutConstraint.activateConstraints(listOf(
        leadingAnchor.constraintEqualToAnchor(parent.leadingAnchor, horizontal),
        trailingAnchor.constraintEqualToAnchor(parent.trailingAnchor, -horizontal),
        topAnchor.constraintEqualToAnchor(parent.topAnchor, vertical),
        bottomAnchor.constraintEqualToAnchor(parent.bottomAnchor, -vertical),
    ))
}

private fun Color.uiColor() = UIColor.colorWithRed(red.toDouble(), green.toDouble(), blue.toDouble(), alpha.toDouble())

private fun button(name: String, action: () -> Unit) = UIButton.buttonWithType(UIButtonTypeSystem).apply {
    accessibilityLabel = name
    tintColor = UIColor.whiteColor
    addAction(UIAction.actionWithHandler { action() }, UIControlEventTouchUpInside)
}

internal class GlassTabs(labels: Boolean, width: Double, navigate: (String) -> Unit) :
    UITabBar(frame = CGRectMake(0.0, 0.0, width, iosTabHeight.value.toDouble())) {
    private val tabs = PlayerTab.entries.mapIndexed { index, tab ->
        UITabBarItem(title = tab.label.takeIf { labels }, image = UIImage.systemImageNamed(tab.sfSymbol), tag = index.toLong()).apply {
            accessibilityLabel = tab.label
        }
    }
    // UIKit owns both the glass selection and its tracking gesture.
    private val selectionDelegate = object : NSObject(), UITabBarDelegateProtocol {
        override fun tabBar(tabBar: UITabBar, didSelectItem: UITabBarItem) {
            navigate(PlayerTab.entries[didSelectItem.tag.toInt()].label)
        }
    }

    init {
        itemPositioning = UITabBarItemPositioning.UITabBarItemPositioningFill
        setItems(tabs, animated = false)
        delegate = selectionDelegate
        tintColor = UIColor.labelColor
        unselectedItemTintColor = UIColor.secondaryLabelColor
    }

    fun updateSelection(active: String, busy: Boolean) {
        tabs.forEach { tab ->
            tab.enabled = !busy
        }
        val selected = tabs.getOrNull(PlayerTab.entries.indexOfFirst { it.label == active })
        if (selectedItem != selected && !busy) selectedItem = selected
    }
}

private data class MiniContent(val track: Track, val artist: String, val cover: UIImage?, val playing: Boolean)

private class GlassMiniPlayer(private val c: PlayerController, effect: UIVisualEffect) : UIVisualEffectView(effect) {
    private val album = button("Open album") { c.current?.let(c::openTrackAlbum) }
    private val cover = UIImageView()
    private val placeholder = UIImage.systemImageNamed("music.note")
    private val details = button("Now Playing") { c.expanded = true }
    private val artist = UILabel()
    private val title = UILabel()
    private val previous = button("Previous") { c.previous() }
    private val playPause = button("Play") { c.togglePlayback() }
    private val next = button("Next") { c.next() }
    private val playImage = UIImage.systemImageNamed("play.fill")
    private val pauseImage = UIImage.systemImageNamed("pause.fill")
    private val progress = UIView()
    private var fraction = 0.0
    private var displayed: MiniContent? = null
    var openTrackActions: () -> Unit = {}

    init {
        layer.cornerRadius = 24.0
        clipsToBounds = true
        progress.apply {
            isAccessibilityElement = false
            userInteractionEnabled = false
            layer.cornerRadius = 1.0
            contentView.addSubview(this)
        }
        cover.apply {
            contentMode = UIViewContentMode.UIViewContentModeScaleAspectFill
            clipsToBounds = true
            layer.cornerRadius = 5.0
            tintColor = UIColor.whiteColor
            translatesAutoresizingMaskIntoConstraints = false
        }
        album.addSubview(cover)
        NSLayoutConstraint.activateConstraints(listOf(
            cover.centerXAnchor.constraintEqualToAnchor(album.centerXAnchor),
            cover.centerYAnchor.constraintEqualToAnchor(album.centerYAnchor),
            cover.widthAnchor.constraintEqualToConstant(iosMiniCoverSize.value.toDouble()),
            cover.heightAnchor.constraintEqualToConstant(iosMiniCoverSize.value.toDouble()),
        ))
        artist.font = UIFont.fontWithName("Inter-Regular", 12.0) ?: UIFont.systemFontOfSize(12.0)
        artist.textColor = UIColor.secondaryLabelColor
        title.font = UIFont.fontWithName("Inter-Bold", 15.0) ?: UIFont.boldSystemFontOfSize(15.0)
        title.textColor = UIColor.labelColor
        for (label in listOf(artist, title)) {
            label.lineBreakMode = NSLineBreakByTruncatingTail
            label.setContentCompressionResistancePriority(UILayoutPriorityDefaultLow, UILayoutConstraintAxisHorizontal)
        }
        UIStackView(arrangedSubviews = listOf(artist, title)).apply {
            axis = UILayoutConstraintAxisVertical
            distribution = UIStackViewDistributionFillProportionally
            userInteractionEnabled = false
            pinInside(details, horizontal = 4.0, vertical = 7.0)
        }
        details.addGestureRecognizer(UISwipeGestureRecognizer(this, NSSelectorFromString("expandPlayer")).apply {
            direction = UISwipeGestureRecognizerDirectionUp
        })
        details.addGestureRecognizer(UILongPressGestureRecognizer(this, NSSelectorFromString("showTrackActions:")))
        previous.setImage(UIImage.systemImageNamed("backward.end.fill"), UIControlStateNormal)
        next.setImage(UIImage.systemImageNamed("forward.end.fill"), UIControlStateNormal)
        for (control in listOf(album, previous, playPause, next)) {
            control.widthAnchor.constraintEqualToConstant(iosMiniAlbumWidth.value.toDouble()).apply {
                // Keep transport targets at 44 points, allowing temporary zero-size layouts.
                if (control != album) priority = 999f
                active = true
            }
        }
        UIStackView(arrangedSubviews = listOf(album, details, previous, playPause, next)).apply {
            pinInside(contentView, horizontal = iosMiniInset.value.toDouble())
        }
    }

    @ObjCAction
    fun expandPlayer() {
        c.expanded = true
    }

    @ObjCAction
    fun showTrackActions(gesture: UILongPressGestureRecognizer) {
        if (gesture.state == UIGestureRecognizerStateBegan) openTrackActions()
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        layoutProgress()
    }

    private fun layoutProgress() {
        contentView.bounds.useContents {
            val width = (size.width - 40.0).coerceAtLeast(0.0)
            val rtl = effectiveUserInterfaceLayoutDirection == UIUserInterfaceLayoutDirection.UIUserInterfaceLayoutDirectionRightToLeft
            val left = if (rtl) 20.0 + width * (1.0 - fraction) else 20.0
            progress.setFrame(CGRectMake(left, size.height - 5.0, width * fraction, 2.0))
        }
    }

    private var accent = Color.Unspecified

    fun update(content: MiniContent, position: Double, appearance: DockAppearance, accent: Color) {
        if (this.accent != accent) {
            this.accent = accent
            val tint = accent.uiColor()
            playPause.tintColor = tint
            progress.backgroundColor = tint
        }
        alpha = appearance.opacity.toDouble()
        cover.hidden = !appearance.showCover
        userInteractionEnabled = appearance.interactive
        val track = content.track
        val nextFraction = if (track.duration > 0) (position / (track.duration * 1000.0)).coerceIn(0.0, 1.0) else 0.0
        if (fraction != nextFraction) {
            fraction = nextFraction
            layoutProgress()
        }
        if (displayed == content) return
        displayed = content
        title.text = track.title
        artist.text = content.artist
        details.accessibilityLabel = "${track.title}, ${content.artist}. Open Now Playing"
        album.accessibilityLabel = track.album?.let { "Open $it" } ?: "Open album"
        album.enabled = track.albumId != null
        cover.image = content.cover ?: placeholder
        playPause.setImage(if (content.playing) pauseImage else playImage, UIControlStateNormal)
        playPause.accessibilityLabel = if (content.playing) "Pause" else "Play"
    }
}

@Composable
internal fun IosDock(
    c: PlayerController, modifier: Modifier, appearance: DockAppearance, cover: UIImage?,
    material: () -> UIVisualEffect, openTrackActions: () -> Unit,
) {
    val properties = if (appearance.interactive) dockInterop else revealingInterop
    Column(modifier, verticalArrangement = Arrangement.spacedBy(iosDockSpacing)) {
        c.current?.let { track ->
            val position = rememberPlaybackPosition(c)
            val running by remember(c) { derivedStateOf { c.playbackClock.running } }
            Box(
                Modifier.fillMaxWidth().padding(horizontal = iosDockInset).height(iosMiniHeight)
                    .preferredFrameRate(if (running) FrameRateCategory.High else FrameRateCategory.Default)
            ) {
                val content = MiniContent(track, track.displayArtist, cover, c.playing)
                val accent = LocalPalette.current.accent
                UIKitView(
                    factory = { GlassMiniPlayer(c, material()) },
                    modifier = Modifier.fillMaxSize(),
                    properties = properties,
                    update = {
                        it.openTrackActions = openTrackActions
                        it.update(content, position.value, appearance, accent)
                    },
                )
            }
        }
        val labels = c.music.preferences.tabLabels
        // UIKit already insets the floating platter horizontally.
        BoxWithConstraints(Modifier.fillMaxWidth().height(iosTabHeight)) {
            val width = maxWidth.value.toDouble()
            key(labels) {
                UIKitView(
                    factory = { GlassTabs(labels, width, c::navigate) },
                    modifier = Modifier.fillMaxSize(),
                    properties = properties,
                    update = {
                        it.alpha = appearance.opacity.toDouble()
                        it.userInteractionEnabled = appearance.interactive
                        it.updateSelection(c.activeTab, c.busy)
                    },
                )
            }
        }
    }
}
