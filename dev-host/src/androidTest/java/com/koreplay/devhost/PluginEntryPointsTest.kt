package com.koreplay.devhost

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class PluginEntryPointsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun registeredTabAndSettingsOpenRealCalculator() {
        app.onNodeWithText("计算器").performClick()
        app.onNodeWithText("计算").performClick()
        app.onNodeWithText("20").assertIsDisplayed()
        app.onNodeWithText("关闭").performClick()
        app.onNodeWithText("设置").performClick()
        app.onNodeWithText("计算器 Demo").performClick()
        app.onNodeWithText("返回").performClick()
        app.onNodeWithText("上次结果：20").assertIsDisplayed()
    }

    @Test fun progressMovesFromHostDetailToPluginPage() {
        app.onNodeWithText("影片详情").performClick()
        app.onNodeWithText("发送 15 秒示例进度").performClick()
        app.onNodeWithText("Demo").performClick()
        app.onNodeWithText("打开宿主整页覆盖层").performClick()
        app.onNodeWithText("关闭覆盖层").performClick()
        app.onNodeWithText("返回").performClick()
        app.onNodeWithText("计算器").performClick()
        app.onNodeWithText("最近播放：示例影片，15 秒").assertExists()
    }
}
