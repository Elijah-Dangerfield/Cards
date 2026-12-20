package com.dangerfield.cards.libraries.billing.impl

import com.android.billingclient.api.ProxyBillingActivity
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ProxyBillingActivityTest {
    @Test
    fun finishesWithoutPendingIntent() {
        Robolectric.buildActivity(ProxyBillingActivity::class.java).use { activity ->
            activity.create()
            assertTrue(activity.get().isFinishing)
        }
    }
}
