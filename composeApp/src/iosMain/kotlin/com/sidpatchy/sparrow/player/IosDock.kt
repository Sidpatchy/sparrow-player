@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.*
import com.sidpatchy.sparrow.opensubsonic.Track
import platform.Foundation.NSAttributedString
import platform.Foundation.create
import platform.UIKit.*

private val destinations = listOf(
    "Home" to "house",
    "Library" to "music.note.list",
    "Search" to "magnifyingglass",
    "Downloads" to "arrow.down.circle",
    "Settings" to "gearshape",
)

private val dockInterop = UIKitInteropProperties(
    interactionMode = UIKitInteropInteractionMode.NonCooperative,
    isNativeAccessibilityEnabled = true,
    placedAsOverlay = true,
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

private fun button(name: String, action: () -> Unit) = UIButton.buttonWithType(UIButtonTypeSystem).apply {
    accessibilityLabel = name
    tintColor = UIColor.whiteColor
    addAction(UIAction.actionWithHandler { action() }, UIControlEventTouchUpInside)
}

internal class GlassTabs(effect: UIVisualEffect, labels: Boolean, navigate: (String) -> Unit) : UIVisualEffectView(effect) {
    private val buttons = destinations.map { (name, symbol) ->
        button(name) { navigate(name) }.apply {
            configuration = UIButtonConfiguration.plainButtonConfiguration().apply {
                image = UIImage.systemImageNamed(symbol)
                baseForegroundColor = UIColor.whiteColor
                if (labels) {
                    attributedTitle = NSAttributedString.create(string = name, attributes = mapOf(NSFontAttributeName to UIFont.systemFontOfSize(10.0)))
                    imagePlacement = NSDirectionalRectEdgeTop
                    imagePadding = 2.0
                }
                contentInsets = NSDirectionalEdgeInsetsMake(0.0, 0.0, 0.0, 0.0)
            }
            layer.cornerRadius = 25.0
        }
    }

    init {
        layer.cornerRadius = 32.0
        clipsToBounds = true
        UIStackView(arrangedSubviews = buttons).apply {
            distribution = UIStackViewDistributionFillEqually
            pinInside(contentView, horizontal = 5.0, vertical = 6.0)
        }
    }

    fun updateSelection(active: String, busy: Boolean) {
        buttons.forEachIndexed { i, tab ->
            val current = destinations[i].first == active
            tab.accessibilityTraits = UIAccessibilityTraitButton or (if (current) UIAccessibilityTraitSelected else 0uL)
            tab.backgroundColor = if (current) UIColor.blackColor.colorWithAlphaComponent(.32) else UIColor.clearColor
            tab.enabled = !busy
        }
    }
}

private data class MiniContent(val track: Track, val artist: String, val cover: UIImage?, val playing: Boolean, val wide: Boolean)

private class GlassMiniPlayer(c: PlayerController, effect: UIVisualEffect) : UIVisualEffectView(effect) {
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
    private val progress = UIProgressView()
    private var displayed: MiniContent? = null

    init {
        layer.cornerRadius = 24.0
        clipsToBounds = true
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
            cover.widthAnchor.constraintEqualToConstant(36.0),
            cover.heightAnchor.constraintEqualToConstant(36.0),
        ))
        artist.font = UIFont.systemFontOfSize(12.0)
        artist.textColor = UIColor.secondaryLabelColor
        title.font = UIFont.boldSystemFontOfSize(15.0)
        title.textColor = UIColor.labelColor
        UIStackView(arrangedSubviews = listOf(artist, title)).apply {
            axis = UILayoutConstraintAxisVertical
            distribution = UIStackViewDistributionFillProportionally
            userInteractionEnabled = false
            pinInside(details, horizontal = 4.0, vertical = 7.0)
        }
        previous.setImage(UIImage.systemImageNamed("backward.end.fill"), UIControlStateNormal)
        next.setImage(UIImage.systemImageNamed("forward.end.fill"), UIControlStateNormal)
        for (control in listOf(album, previous, playPause, next)) {
            // UIStackView collapses the Previous button on narrow screens.
            control.widthAnchor.constraintEqualToConstant(44.0).apply { priority = 999f; active = true }
        }
        UIStackView(arrangedSubviews = listOf(album, details, previous, playPause, next)).apply {
            pinInside(contentView, horizontal = 8.0)
        }
        progress.apply {
            isAccessibilityElement = false
            userInteractionEnabled = false
            trackTintColor = UIColor.clearColor
            progressTintColor = UIColor.whiteColor.colorWithAlphaComponent(.7)
            contentView.addSubview(this)
            translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activateConstraints(listOf(
                topAnchor.constraintEqualToAnchor(contentView.topAnchor, 2.0),
                leadingAnchor.constraintEqualToAnchor(contentView.leadingAnchor, 24.0),
                trailingAnchor.constraintEqualToAnchor(contentView.trailingAnchor, -24.0),
            ))
        }
    }

    fun update(content: MiniContent, position: Long) {
        val track = content.track
        progress.progress = (position.toFloat() / (track.duration * 1000L).coerceAtLeast(1)).coerceIn(0f, 1f)
        if (displayed == content) return
        displayed = content
        title.text = track.title
        artist.text = content.artist
        details.accessibilityLabel = "${track.title}, ${content.artist}. Open Now Playing"
        album.accessibilityLabel = track.album?.let { "Open $it" } ?: "Open album"
        album.enabled = track.albumId != null
        cover.image = content.cover ?: placeholder
        previous.hidden = !content.wide
        playPause.setImage(if (content.playing) pauseImage else playImage, UIControlStateNormal)
        playPause.accessibilityLabel = if (content.playing) "Pause" else "Play"
    }
}

@Composable
internal fun IosDock(c: PlayerController, modifier: Modifier, cover: UIImage?, material: () -> UIVisualEffect) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(iosDockSpacing)) {
        c.current?.let { track ->
            BoxWithConstraints(Modifier.fillMaxWidth().height(iosMiniHeight)) {
                val content = MiniContent(track, track.displayArtist, cover, c.playing, maxWidth >= 500.dp)
                UIKitView(
                    factory = { GlassMiniPlayer(c, material()) },
                    modifier = Modifier.fillMaxSize(),
                    properties = dockInterop,
                    update = { it.update(content, c.position) },
                )
            }
        }
        val labels = c.music.preferences.tabLabels
        key(labels) {
            UIKitView(
                factory = { GlassTabs(material(), labels, c::navigate) },
                modifier = Modifier.fillMaxWidth().height(iosTabHeight),
                properties = dockInterop,
                update = { it.updateSelection(c.activeTab, c.busy) },
            )
        }
    }
}
