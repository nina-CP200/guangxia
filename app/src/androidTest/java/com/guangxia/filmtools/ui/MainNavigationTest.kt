package com.guangxia.filmtools.ui

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.rule.GrantPermissionRule
import com.guangxia.filmtools.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class MainNavigationTest {
    private val permissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissionRule).around(composeRule)

    @Test
    fun bottomNavigationOpensAllTools() {
        composeRule.onNodeWithText("闪光").performClick()
        composeRule.onNodeWithText("主体距离").assertIsDisplayed()
        composeRule.onNodeWithText("闪光功率").assertIsDisplayed()

        composeRule.onNodeWithText("倒易律").performClick()
        composeRule.onNodeWithText("测光表原始秒数").assertIsDisplayed()
        composeRule.onNodeWithText("Kodak · Portra 400").performClick()
        composeRule.onNodeWithText("Portra 160").assertIsDisplayed()
        composeRule.onNodeWithText("Portra 160").performClick()
        composeRule.onNodeWithText("Kodak · Portra 160").assertIsDisplayed()

        composeRule.onAllNodesWithText("胶卷").onLast().performClick()
        composeRule.onNodeWithText("+ 添加相机").assertIsDisplayed()

        composeRule.onNodeWithText("测光").performClick()
        composeRule.onNodeWithText("光圈").assertIsDisplayed()
        composeRule.onNodeWithText("快门").assertIsDisplayed()
    }
}
