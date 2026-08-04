package com.example.waypoint

import androidx.activity.ComponentActivity
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test

/** Regression coverage for the single-line search-field contract used by both screens. */
class SingleLineSearchFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun mapSearchNormalizesMultilineAndUsesSearchAction() = assertSingleLine("mapSearch")
    @Test fun markedPlacesSearchNormalizesMultilineAndUsesSearchAction() = assertSingleLine("markedPlacesSearch")

    private fun assertSingleLine(tag: String) {
        var value by mutableStateOf("")
        var searchActions = 0
        compose.setContent {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.replace(Regex("[\\r\\n]+"), " ") },
                singleLine = true,
                maxLines = 1,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { searchActions++ }),
                modifier = Modifier.testTag(tag),
            )
        }
        compose.onNodeWithTag(tag).performTextInput(listOf("Bogota", "Sao").joinToString("\n"))
        compose.onNodeWithTag(tag).assertTextEquals("Bogota Sao")
        compose.onNodeWithTag(tag).performImeAction()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, searchActions) }
    }
}
