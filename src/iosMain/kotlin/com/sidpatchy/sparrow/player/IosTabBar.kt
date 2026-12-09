@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.*
import platform.UIKit.*
import platform.darwin.NSObject

private val tabs = listOf(
    "Home" to "house",
    "Library" to "music.note.list",
    "Search" to "magnifyingglass",
    "Downloads" to "arrow.down.circle",
    "Settings" to "gearshape",
)

private class TabSelection(val controller: PlayerController) : NSObject(), UITabBarDelegateProtocol {
    override fun tabBar(tabBar: UITabBar, didSelectItem: UITabBarItem) {
        controller.navigate(tabs[didSelectItem.tag.toInt()].first)
    }
}

@Composable
internal fun IosTabBar(c: PlayerController, modifier: Modifier, material: () -> UIVisualEffect) {
    val selection = remember(c) { TabSelection(c) } // UITabBar holds its delegate weakly.
    val labels = c.music.preferences.tabLabels
    val items = remember(labels) {
        tabs.mapIndexed { index, (name, symbol) ->
            UITabBarItem(if (labels) name else null, UIImage.systemImageNamed(symbol), index.toLong())
                .apply { accessibilityLabel = name }
        }
    }
    UIKitView(
        modifier = modifier,
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
            placedAsOverlay = true,
        ),
        factory = {
            UIVisualEffectView(material()).apply {
                layer.cornerRadius = 26.0
                clipsToBounds = true
                val bar = UITabBar().apply {
                    delegate = selection
                    tintColor = UIColor.whiteColor
                    standardAppearance = UITabBarAppearance().apply { configureWithTransparentBackground() }
                    scrollEdgeAppearance = standardAppearance
                    itemPositioning = UITabBarItemPositioning.UITabBarItemPositioningFill
                    setFrame(contentView.bounds)
                    autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
                }
                contentView.addSubview(bar)
            }
        },
        update = { view ->
            val bar = view.contentView.subviews.filterIsInstance<UITabBar>().single()
            if (bar.items != items) bar.items = items
            bar.selectedItem = items.getOrNull(tabs.indexOfFirst { it.first == c.activeTab })
            items.forEach { it.enabled = !c.busy }
        },
    )
}
