package pl.jardol.e2stream

import android.app.Activity
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UpdateProgressTest {
    @Test fun updatesOneIndicatorAndRemovesItBeforeNextScreen() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val root = activity.findViewById<FrameLayout>(android.R.id.content)
        val indicator = UpdateProgress(activity)
        val label = root.findViewWithTag<TextView>("update-progress")
        assertEquals(activity.getString(R.string.update_downloading_unknown), label.text.toString())
        indicator.update(20)
        assertSame(label, root.findViewWithTag<TextView>("update-progress"))
        assertEquals(activity.getString(R.string.update_downloading, 20), label.text.toString())
        indicator.update(73)
        assertEquals(activity.getString(R.string.update_downloading, 73), label.text.toString())
        indicator.update(null)
        assertEquals(activity.getString(R.string.update_downloading_unknown), label.text.toString())
        indicator.close()
        assertNull(root.findViewWithTag<TextView>("update-progress"))
        indicator.update(100)
        assertNull(root.findViewWithTag<TextView>("update-progress"))
        controller.destroy()
    }
}
