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
package io.sapl.api.shared;

import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * Tells whether a name or an id is blank. Both engines refuse the same names
 * and ids by this rule.
 * <p>
 * A character is white space in a name or an id if Unicode or Java counts it
 * as white space. Unicode includes the spaces that do not break a line and the
 * next line control, which {@link String#isBlank()} leaves out. Java includes
 * the separators of files, groups, records and units.
 */
@UtilityClass
public class BlankText {

    private static final int NEXT_LINE = 0x85;

    /**
     * @param codePoint a character
     * @return whether the character is white space in a name or an id
     */
    public static boolean isWhiteSpace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == NEXT_LINE;
    }

    /**
     * @param text a name or an id
     * @return whether the text is empty or holds nothing but white space
     */
    public static boolean isBlank(@NonNull String text) {
        return text.codePoints().allMatch(BlankText::isWhiteSpace);
    }
}
