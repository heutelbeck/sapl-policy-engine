/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.schema;

import static io.sapl.schema.Ascii.isHexDigit;

import lombok.experimental.UtilityClass;
import lombok.val;

/** Checks a string against the text form of a UUID: groups of hexadecimal digits joined by hyphens. */
@UtilityClass
class Uuid {
    private static final int[] GROUP_LENGTHS = { 8, 4, 4, 4, 12 };
    // The digits of all groups and the hyphens between them.
    private static final int LENGTH = 36;

    static boolean accepts(String text) {
        if (text.length() != LENGTH) {
            return false;
        }
        var index = 0;
        for (var group = 0; group < GROUP_LENGTHS.length; group++) {
            if (group > 0) {
                if (text.charAt(index) != '-') {
                    return false;
                }
                index++;
            }
            val groupEnd = index + GROUP_LENGTHS[group];
            while (index < groupEnd) {
                if (!isHexDigit(text.charAt(index))) {
                    return false;
                }
                index++;
            }
        }
        return true;
    }
}
