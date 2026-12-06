package com.nhom8.cineplex

import android.nfc.NfcAdapter
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nhom8.cineplex.ui.nfc.CitizenIdNfcActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CitizenIdNfcUiTest {
    @Test fun missingOrDisabledNfcShowsActionableStateWithoutCrashing() {
        ActivityScenario.launch(CitizenIdNfcActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val adapter = NfcAdapter.getDefaultAdapter(activity)
                val labels = mutableListOf<String>()
                fun collect(view: android.view.View) {
                    if (view is TextView) labels += view.text.toString()
                    if (view is android.view.ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(activity.window.decorView)
                if (adapter == null) {
                    assertTrue(labels.any { it.contains("không có NFC", ignoreCase = true) })
                    assertTrue(labels.any { it.contains("Bắt đầu quét NFC") })
                } else if (!adapter.isEnabled) {
                    assertTrue(labels.any { it.contains("bật NFC", ignoreCase = true) })
                }
            }
        }
    }
}
