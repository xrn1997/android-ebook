package com.ebook.common.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PageFooterTest {
    @get:Rule
    val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `短列表可手动续页，失败后只能重试，到底或加载中没有操作`() {
        val refresh = mutableStateOf(RefreshSnapshot())
        var loads = 0
        var retries = 0
        ui.setContent {
            val state = rememberLazyListState()
            LazyColumn(Modifier.height(192.dp), state) {
                items(2) { Box(Modifier.fillMaxWidth().height(48.dp)) }
                pageFooter(state, refresh.value, { loads++ }, { retries++ })
            }
        }
        ui.onNode(hasClickAction()).assertIsDisplayed().performClick()
        refresh.value = RefreshSnapshot(isLoadingMore = true)
        ui.onNode(hasClickAction()).assertDoesNotExist()
        refresh.value = RefreshSnapshot(loadMoreFailed = true)
        ui.onNode(hasClickAction()).performClick()
        refresh.value = RefreshSnapshot(hasMoreData = false)
        ui.onNode(hasClickAction()).assertDoesNotExist()
        assertEquals(1, loads)
        assertEquals(1, retries)
    }

    @Test
    fun `长列表滚到底部时不重复提供手动加载入口`() {
        ui.setContent {
            val state = rememberLazyListState()
            LazyColumn(Modifier.height(192.dp), state) {
                items(20) { Box(Modifier.fillMaxWidth().height(48.dp)) }
                pageFooter(state, RefreshSnapshot(), {}, {})
            }
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
        ui.onNode(hasClickAction()).assertDoesNotExist()
    }
}
