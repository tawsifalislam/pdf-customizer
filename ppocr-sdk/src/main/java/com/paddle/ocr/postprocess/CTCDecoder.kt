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

object CTCDecoder {
    private const val BLANK_IDX = 0

    /**
     * One emitted character plus the time-step where its CTC run starts.
     * [startStep] is the first output step of the run that produced this
     * character — used by [WordSpacer] to locate the character in the
     * resized line image (peak x ≈ (startStep + 0.5) * width / timeSteps).
     */
    data class DecodedChar(val char: String, val startStep: Int, val confidence: Float)

    /** One decoded line: text, mean character confidence, per-char positions. */
    data class DecodedLine(val text: String, val confidence: Float, val chars: List<DecodedChar>)

    fun decode(output: FloatArray, shape: LongArray, characterList: List<String>): List<Pair<String, Float>> {
        return decodeWithPositions(output, shape, characterList)
            .map { Pair(it.text, it.confidence) }
    }

    /**
     * Greedy CTC decode that also records each kept character's run-start
     * time-step. Identical text/confidence to [decode]; the extra
     * positions let [WordSpacer] insert word spaces afterwards.
     * Out-of-range class indices (the rec model has one more output
     * class than the dictionary lists) are skipped, as before.
     */
    fun decodeWithPositions(
        output: FloatArray,
        shape: LongArray,
        characterList: List<String>,
    ): List<DecodedLine> {
        val batchSize = shape[0].toInt()
        val timeSteps = shape[1].toInt()
        val numClasses = shape[2].toInt()

        val results = mutableListOf<DecodedLine>()
        for (b in 0 until batchSize) {
            val baseOffset = b * timeSteps * numClasses

            val indices = IntArray(timeSteps)
            val probs = FloatArray(timeSteps)
            for (t in 0 until timeSteps) {
                val offset = baseOffset + t * numClasses
                var maxIdx = 0
                var maxVal = output[offset]
                for (c in 1 until numClasses) {
                    val v = output[offset + c]
                    if (v > maxVal) {
                        maxVal = v
                        maxIdx = c
                    }
                }
                indices[t] = maxIdx
                probs[t] = maxVal
            }

            val keptChars = mutableListOf<DecodedChar>()
            val sb = StringBuilder()
            var prevIdx = -1
            var runStart = 0
            for (t in 0 until timeSteps) {
                val idx = indices[t]
                if (idx != prevIdx) {
                    if (prevIdx != BLANK_IDX && prevIdx != -1) {
                        val charIdx = prevIdx - 1
                        if (charIdx >= 0 && charIdx < characterList.size) {
                            val ch = characterList[charIdx]
                            sb.append(ch)
                            keptChars.add(DecodedChar(ch, runStart, probs[runStart]))
                        }
                    }
                    runStart = t
                }
                prevIdx = idx
            }
            // Close the final run.
            if (prevIdx != BLANK_IDX && prevIdx != -1) {
                val charIdx = prevIdx - 1
                if (charIdx >= 0 && charIdx < characterList.size) {
                    val ch = characterList[charIdx]
                    sb.append(ch)
                    keptChars.add(DecodedChar(ch, runStart, probs[runStart]))
                }
            }

            val confidence = if (keptChars.isNotEmpty()) {
                keptChars.map { it.confidence }.average().toFloat()
            } else {
                0f
            }
            results.add(DecodedLine(sb.toString(), confidence, keptChars))
        }
        return results
    }
}
