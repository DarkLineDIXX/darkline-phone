// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class MediaPhotoPolicyTest {
    @Test fun photoDimensionsAreBounded() {
        assertEquals(640 to 480, PhotoDecodePolicy.target(640, 480))
        assertEquals(720 to 1440, PhotoDecodePolicy.target(2000, 4000))
        assertEquals(1440 to 810, PhotoDecodePolicy.target(3840, 2160))
        assertNull(PhotoDecodePolicy.target(1, Int.MAX_VALUE))
        assertNull(PhotoDecodePolicy.target(0, 300))
        assertNull(PhotoDecodePolicy.target(15000, 15000))
    }
}
