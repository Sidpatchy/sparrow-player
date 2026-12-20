@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.*

// The remote belongs to the Compose scene. UIKit draws the glass and labels
// over its tab targets without adding a second focus engine or responder.
private val tabInterop = UIKitInteropProperties(
    interactionMode = null, isNativeAccessibilityEnabled = false, placedAsOverlay = true,
)

private class TheaterTabs(material: UIVisualEffect) : UIVisualEffectView(material) {
    private val labels = TheaterTab.entries.associateWith { tab ->
        UILabel().apply {
            text = tab.title
            textAlignment = NSTextAlignmentCenter
            adjustsFontSizeToFitWidth = true
            clipsToBounds = true
            contentView.addSubview(this)
        }
    }

    init {
        userInteractionEnabled = false
        accessibilityElementsHidden = true
        clipsToBounds = true
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        val height = bounds.useContents { size.height }
        val width = bounds.useContents { size.width }
        if (height <= 0.0 || width <= 0.0) return
        layer.cornerRadius = height / 2
        val inset = height * 3 / 44
        val cell = (width - 2 * inset) / labels.size
        labels.forEach { (tab, label) ->
            label.setFrame(CGRectMake(inset + tab.ordinal * cell, inset, cell, height - 2 * inset))
            label.layer.cornerRadius = height / 2 - inset
            label.font = UIFont.systemFontOfSize(height * 14 / 44, UIFontWeightSemibold)
        }
    }

    fun update(selected: TheaterTab, focused: TheaterTab?) {
        labels.forEach { (tab, label) ->
            label.textColor = if (tab == focused) UIColor.blackColor else UIColor.whiteColor
            label.backgroundColor = when (tab) {
                focused -> UIColor.whiteColor
                selected -> UIColor.whiteColor.colorWithAlphaComponent(.18)
                else -> UIColor.clearColor
            }
        }
    }
}

fun theaterViewController(tabBarMaterial: () -> UIVisualEffect): UIViewController {
    // tvOS sign-in displays the verification address and code for a second device.
    val player = ApplePlayer(TvosStorage, theater = true) {}
    return ComposeUIViewController {
        player.session()
        TheaterScreen(player.controller, nativeTabs = { selected, focused ->
            UIKitView(
                factory = { TheaterTabs(tabBarMaterial()) },
                modifier = Modifier.fillMaxSize(),
                properties = tabInterop,
                update = { it.update(selected, focused) },
            )
        })
    }
}
