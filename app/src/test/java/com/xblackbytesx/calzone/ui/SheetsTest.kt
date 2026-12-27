package com.xblackbytesx.calzone.ui

import android.app.Application
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The screenshots draw what is in the sheets, not the sheets: a wrong set of values only shows when one opens. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SheetsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSheetOpens() {
        compose.setContent { ModalBottomSheet(onDismissRequest = {}, sheetState = rememberFullSheetState()) { Text("inside") } }
        compose.onNodeWithText("inside").assertIsDisplayed()
    }
}
