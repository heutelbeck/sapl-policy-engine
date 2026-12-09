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
package io.sapl.extensions.attributerepository;

import java.nio.charset.StandardCharsets;
import java.util.List;

import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * The largest value an attribute repository lets in. A value counts with the
 * bytes of its text for the database in UTF-8, as
 * {@link AttributeEncoding#valueText} writes it, in
 * every repository, also in one that holds its values in memory. The address
 * does not count.
 *
 * @since 5.0.0
 */
@UtilityClass
public class ValueLimit {

    /** The largest value a repository lets in by default, one MiB. */
    static final int DEFAULT_MAX_VALUE_BYTES = 1024 * 1024;

    /** The most bytes in UTF-8 one character of a text takes. */
    private static final int MOST_BYTES_PER_CHARACTER = 3;

    /**
     * @param operations the operations of a transaction
     * @param maxValueBytes the most bytes of the text of a value
     * @return whether the text of the value of every put has at most so many
     * bytes
     */
    static boolean fits(List<AttributeOperation> operations, int maxValueBytes) {
        for (val operation : operations) {
            if (operation instanceof Put(var address, var value, var timeToLive)
                    && !fitsIn(AttributeEncoding.valueText(value), maxValueBytes)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Tells whether the text of the operations of a transaction, as
     * {@link RecordEncoding#operationsText} writes it for the database, has at
     * most so many bytes in UTF-8.
     *
     * @param operations the operations of a transaction
     * @param maxBytes the most bytes of the text of the operations
     * @return whether the text of the operations has at most so many bytes
     */
    public static boolean operationsFit(List<AttributeOperation> operations, long maxBytes) {
        return fitsIn(RecordEncoding.operationsText(operations), maxBytes);
    }

    /**
     * Whether a text has at most so many bytes in UTF-8. A character takes one
     * to three bytes, a pair of surrogates four, so a text that fits or does
     * not fit in any case is not encoded.
     */
    private static boolean fitsIn(String text, long maxBytes) {
        if (text.length() > maxBytes) {
            return false;
        }
        if ((long) text.length() * MOST_BYTES_PER_CHARACTER <= maxBytes) {
            return true;
        }
        return text.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }
}
