@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import kotlinx.cinterop.useContents
import kotlin.test.*
import platform.CoreGraphics.CGRectMake
import platform.UIKit.*

class IosDockTest {
    @Test
    fun tabButtonsHaveSymbolsAndHitTargetsAfterInitialLayoutAndRotation() {
        val names = listOf("Home", "Library", "Search", "Downloads", "Settings")
        for (labels in listOf(false, true)) {
            var tapped = ""
            val tabs = GlassTabs(UIBlurEffect.effectWithStyle(UIBlurEffectStyle.UIBlurEffectStyleDark), labels) { tapped = it }
            tabs.updateSelection("Library", busy = false)
            val stack = tabs.contentView.subviews.filterIsInstance<UIStackView>().single()
            val buttons = stack.arrangedSubviews.filterIsInstance<UIButton>()
            assertEquals(names, buttons.map { it.accessibilityLabel })
            for (width in listOf(343.0, 680.0)) {
                tabs.setFrame(CGRectMake(0.0, 0.0, width, 64.0))
                tabs.layoutIfNeeded()
                for (button in buttons) {
                    assertNotNull(button.configuration?.image)
                    assertTrue(button.bounds.useContents { size.width >= 44 && size.height >= 44 })
                    button.sendActionsForControlEvents(UIControlEventTouchUpInside)
                    assertEquals(button.accessibilityLabel, tapped)
                }
            }
        }
    }
}
