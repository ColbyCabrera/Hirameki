// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.dialogs

import android.speech.tts.Voice
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.AndroidTtsVoice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class TtsVoicesDialogFragmentTest {
    @Test
    fun `prettyPrintGoogle extracts code from x-format voices`() {
        assertEquals("ccd", prettyPrintGoogle(googleVoice("cmn-cn-x-ccd-network", "zh-CN")))
        assertEquals("ccc", prettyPrintGoogle(googleVoice("cmn-cn-x-ccc-local", "zh-CN")))
        assertEquals("sfg", prettyPrintGoogle(googleVoice("en-us-x-sfg", "en-US")))
    }

    @Test
    fun `prettyPrintGoogle strips local and network suffixes from fallback names`() {
        assertEquals("en us sfg", prettyPrintGoogle(googleVoice("en-us-sfg-network", "en-US")))
        assertEquals("en us sfg", prettyPrintGoogle(googleVoice("en-us-sfg-local", "en-US")))
        assertEquals("local", prettyPrintGoogle(googleVoice("local", "en-US")))
        assertEquals("network", prettyPrintGoogle(googleVoice("network", "en-US")))
    }

    @Test
    fun `prettyPrintGoogle formats language-suffixed and single-token locale names`() {
        assertEquals("zh CN", prettyPrintGoogle(googleVoice("zh-CN-language", "zh-CN")))
        assertEquals("sr", prettyPrintGoogle(googleVoice("sr", "sr")))
    }

    private fun googleVoice(
        name: String,
        localeTag: String,
    ): AndroidTtsVoice =
        AndroidTtsVoice(
            voice =
                Voice(
                    name,
                    Locale.forLanguageTag(localeTag),
                    Voice.QUALITY_NORMAL,
                    Voice.LATENCY_NORMAL,
                    false,
                    emptySet(),
                ),
            engine = "com.google.android.tts",
        )
}
