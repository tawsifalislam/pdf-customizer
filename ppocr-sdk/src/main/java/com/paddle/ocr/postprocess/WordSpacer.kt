// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.paddle.ocr.postprocess

import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.ceil

/**
 * Word spacing for PaddleOCR recognition output.
 *
 * WHY THIS EXISTS: the bundled mobile recognition models (PP-OCRv6 tiny
 * and small) have NO ASCII space character in their dictionary — verified
 * on the real inference.yml files (tiny: 6,904 chars; small: 18,708
 * chars; neither contains ' '). The recogniser therefore outputs every
 * English line with the words joined ("Themorningwasquiet..."), even
 * though every word is recognised correctly. Swapping models cannot fix
 * it; the space has to be reconstructed from the image.
 *
 * HOW IT WORKS: the line crop is resized to the same 48px height the
 * recogniser sees, binarised with Otsu, and the runs of ink-free columns
 * are measured. Each recognised character's x-position comes from its
 * CTC time-step (peak x = (startStep + 0.5) * width / timeSteps). For
 * the gap between two characters, the widest ink-free run whose centre
 * falls between their peaks is the real blank between them; if it is at
 * least [SPACE_THRESHOLD_PX] wide, a space is inserted.
 *
 * CALIBRATION (measured on the test-book English page, 5 lines, 300 dpi
 * render): intra-word blank runs are 0–12px, word blanks are 19–29px,
 * so 15px separates them with margin on both sides. The threshold is
 * in the 48px-high resized coordinates, so it does not depend on the
 * original page DPI or font size — the recogniser input is always 48px
 * high. Very tight or very loose fonts could still misplace an occasional
 * space; the text itself (which characters) is never changed, only
 * spaces are inserted.
 */
object WordSpacer {
    private const val FIXED_HEIGHT = 48
    private const val MAX_IMG_W = 3200

    /** Minimum ink-free run (px, in 48-high resized coords) counted as a word gap. */
    private const val SPACE_THRESHOLD_PX = 15f

    /**
     * Insert word spaces into [line]'s text.
     *
     * @param crop the line image as cropped by the detector (BGR Mat, not released here).
     * @param line the decoded line (text + per-character start steps).
     * @param timeSteps the recogniser output's time dimension for this item.
     * @return the text with spaces inserted; unchanged when spacing cannot be computed.
     */
    fun spaceLine(crop: Mat, line: CTCDecoder.DecodedLine, timeSteps: Int): String {
        val chars = line.chars
        if (chars.size < 2 || timeSteps <= 0) return line.text
        if (crop.empty() || crop.rows() <= 0 || crop.cols() <= 0) return line.text

        // Resize exactly like RecPreprocessor: fixed height 48, aspect kept.
        val aspectRatio = crop.cols().toDouble() / crop.rows()
        val newW = ceil(FIXED_HEIGHT * aspectRatio).toInt().coerceAtMost(MAX_IMG_W)
        if (newW <= 0) return line.text

        val resized = Mat()
        val gray = Mat()
        val bw = Mat()
        try {
            Imgproc.resize(crop, resized, Size(newW.toDouble(), FIXED_HEIGHT.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            Imgproc.cvtColor(resized, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.threshold(gray, bw, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)

            // Column ink: true where any pixel in the column is dark (ink).
            val cols = bw.cols()
            val rows = bw.rows()
            val bytes = ByteArray((bw.total() * bw.channels()).toInt())
            bw.get(0, 0, bytes)
            val hasInk = BooleanArray(cols)
            for (x in 0 until cols) {
                var ink = false
                var y = 0
                while (y < rows) {
                    if (bytes[y * cols + x] == 0.toByte()) { ink = true; break }
                    y++
                }
                hasInk[x] = ink
            }

            // Ink-free column runs: (startX, endXInclusive).
            val runs = mutableListOf<Pair<Int, Int>>()
            var x = 0
            while (x < cols) {
                if (!hasInk[x]) {
                    val x0 = x
                    while (x < cols && !hasInk[x]) x++
                    runs.add(Pair(x0, x - 1))
                } else {
                    x++
                }
            }

            // Character peak x-positions in resized coordinates.
            val stepPx = newW.toFloat() / timeSteps
            val peaks = FloatArray(chars.size) { (chars[it].startStep + 0.5f) * stepPx }

            val sb = StringBuilder()
            for (j in chars.indices) {
                sb.append(chars[j].char)
                if (j == chars.lastIndex) break
                var widest = 0
                for ((rx0, rx1) in runs) {
                    val centre = (rx0 + rx1) / 2f
                    if (centre > peaks[j] && centre < peaks[j + 1]) {
                        val w = rx1 - rx0 + 1
                        if (w > widest) widest = w
                    }
                }
                if (widest >= SPACE_THRESHOLD_PX) sb.append(' ')
            }
            return sb.toString()
        } catch (e: Exception) {
            // Spacing is a best-effort enhancement — never lose the text over it.
            return line.text
        } finally {
            resized.release()
            gray.release()
            bw.release()
        }
    }
}
