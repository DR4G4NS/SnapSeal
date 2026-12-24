package org.snapseal.nativeapp

import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserControlsDeviceTest {
    @Test fun largeTypeLeavesTheBatchCountAndCollapseActionVisibleAt320dp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                with(activity) {
                    var opens = 0
                    val button = BatchDownloadButton(this, { opens++ }, {})
                    val row = button.view
                    val label = row.getChildAt(1) as TextView
                    val close = row.getChildAt(2)
                    // Approximate large display text locally, without changing device settings.
                    label.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(28).toFloat())
                    fun fit(width: Int) {
                        row.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.AT_MOST),
                            View.MeasureSpec.makeMeasureSpec(dp(48), View.MeasureSpec.EXACTLY))
                        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                        assertTrue(row.width <= dp(width))
                    }
                    button.show(12, 0)
                    val description = row.contentDescription
                    fit(420)
                    val full = label.text.toString()
                    assertTrue(full.contains("12"))
                    assertTrue(full.length > 2)
                    for (images in listOf(false, true)) {
                        if (images) button.show(0, 12)
                        val complete = row.contentDescription
                        fit(256)
                        assertEquals("Visible count", 0, label.layout.getEllipsisCount(0))
                        assertTrue(label.text.toString().contains("12"))
                        assertEquals(complete, row.contentDescription)
                        assertEquals(dp(40), close.width)
                        assertTrue(close.right <= row.width)
                        assertTrue(close.left >= label.right)
                        row.performClick()
                        fit(420)
                        if (!images) {
                            assertEquals(full, label.text.toString())
                            assertEquals(description, row.contentDescription)
                        }
                    }
                    assertEquals(2, opens)
                    close.performClick()
                    fit(256)
                    assertEquals(dp(48), row.width)
                    assertEquals(View.GONE, close.visibility)
                    assertEquals(View.GONE, label.visibility)
                    assertEquals(2, opens)
                    button.reset()
                    button.show(1, 0)
                    fit(256)
                    assertEquals(View.VISIBLE, label.visibility)
                    assertEquals(0, label.layout.getEllipsisCount(0))
                    assertEquals(View.GONE, close.visibility)
                }
            }
        }
    }
}
