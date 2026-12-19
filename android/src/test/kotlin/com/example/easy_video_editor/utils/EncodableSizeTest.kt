package com.example.easy_video_editor.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class EncodableSizeTest {
  /** The Galaxy A17's c2.mtk.avc.encoder: 160x128 and up, 2x2 aligned, 80+ 16x16 blocks. */
  private fun a17(width: Int, height: Int): Boolean =
    width in 160..2560 && height in 128..1440 &&
      width % 2 == 0 && height % 2 == 0 &&
      ((width + 15) / 16) * ((height + 15) / 16) >= 80

  @Test
  fun `a size the encoder takes is kept`() {
    assertEquals(VideoDimensions(640, 480), smallestEncodableSize(640, 480, 2, 2, ::a17))
  }

  @Test
  fun `a 160x120 clip the A17 refuses is raised to the smallest 4x3 it takes`() {
    assertEquals(VideoDimensions(172, 128), smallestEncodableSize(160, 120, 2, 2, ::a17))
  }

  @Test
  fun `so is a portrait one, from its width`() {
    // 120 wide is under the 160 floor: 212 tall makes it 159, aligned up to 160.
    assertEquals(VideoDimensions(160, 212), smallestEncodableSize(120, 160, 2, 2, ::a17))
  }

  @Test
  fun `a raise keeps to the encoder's alignment`() {
    val fit = smallestEncodableSize(150, 100, 16, 16, { w, h -> w >= 160 && h >= 128 && w % 16 == 0 && h % 16 == 0 })
    assertEquals(VideoDimensions(192, 128), fit)
  }

  @Test
  fun `nothing within reach keeps the caller's size`() {
    assertNull(smallestEncodableSize(16, 16, 2, 2, ::a17))
  }
}
