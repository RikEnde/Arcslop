// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class AppIconTest {
    @Test
    fun rendersTheAOnBlue() {
        val icon = AppIcon.render(512)
        assertEquals(512, icon.width)
        assertEquals(0, icon.getRGB(0, 0) ushr 24, "rounded corners are transparent")
        // The A is 407 x 474 logo units, 3/4 of the height, centred.
        val unit = 512 * 0.75 / 474
        val left = (512 - 407 * unit) / 2
        val top = (512 - 474 * unit) / 2
        fun at(x: Int, y: Int) = icon.getRGB((left + x * unit).toInt(), (top + y * unit).toInt()) and 0xFFFFFF
        assertEquals(AppIcon.BLUE.rgb and 0xFFFFFF, at(100, 100), "blue above the slope")
        assertEquals(0xFFFFFF, at(390, 300), "the white bar")
        assertEquals(0xFFFFFF, at(118, 350), "the white stripe")
        assertEquals(AppIcon.RED.rgb and 0xFFFFFF, at(340, 150), "red at the top")
        assertEquals(0xFFFFFF, at(300, 220), "the white band between")
        assertEquals(AppIcon.YELLOW.rgb and 0xFFFFFF, at(300, 400), "yellow below")
        File("build/icon").mkdirs()
        ImageIO.write(icon, "png", File("build/icon/arcslop-512.png"))
        ImageIO.write(AppIcon.render(32), "png", File("build/icon/arcslop-32.png"))
    }
}
