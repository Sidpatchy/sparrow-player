@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import kotlinx.cinterop.useContents
import kotlin.test.*
import platform.CoreGraphics.CGRectMake
import platform.UIKit.*

class IosDockTest {
    @Test
    fun nativeTabBarPreservesLabelsSelectionAndNavigationAcrossRotation() {
        val names = listOf("Home", "Library", "Search", "Downloads", "Settings")
        for (labels in listOf(false, true)) {
            var tapped = ""
            val tabs = GlassTabs(labels, 343.0) { tapped = it }
            tabs.updateSelection("Library", busy = false)
            val items = tabs.items.orEmpty().filterIsInstance<UITabBarItem>()
            assertEquals(names, items.map { it.accessibilityLabel })
            assertEquals(items[1], tabs.selectedItem)
            tabs.updateSelection("Search", busy = true)
            assertEquals(items[1], tabs.selectedItem)
            assertTrue(items.none { it.enabled })
            tabs.updateSelection("Search", busy = false)
            for (width in listOf(343.0, 680.0)) {
                tabs.setFrame(CGRectMake(0.0, 0.0, width, iosTabHeight.value.toDouble()))
                tabs.layoutIfNeeded()
                assertTrue(tabs.bounds.useContents { size.width / items.size >= 44 && size.height >= 44 })
                assertEquals(items[2], tabs.selectedItem)
                for (item in items) {
                    assertTrue(item.enabled)
                    assertNotNull(item.image)
                    assertEquals(item.accessibilityLabel.takeIf { labels }, item.title)
                    assertNotNull(tabs.delegate).tabBar(tabs, didSelectItem = item)
                    assertEquals(item.accessibilityLabel, tapped)
                }
            }
        }
    }
}
