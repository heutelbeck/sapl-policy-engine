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
package io.sapl.compiler.index;

import io.sapl.api.SaplVersion;

import java.io.Serial;

/**
 * Thrown when a decision diagram index exceeds the configured maximum
 * node count or depth during construction. Signals the index factory to
 * fall back to a simpler index strategy.
 */
public class IndexSizeLimitExceededException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    static final String ERROR_INDEX_DEPTH_LIMIT = "Index depth %d exceeds limit %d.";
    static final String ERROR_INDEX_SIZE_LIMIT  = "Index node count %d exceeds limit %d.";

    public IndexSizeLimitExceededException(int actualSize, int limit) {
        super(ERROR_INDEX_SIZE_LIMIT.formatted(actualSize, limit));
    }

    private IndexSizeLimitExceededException(String message) {
        super(message);
    }

    /**
     * The refusal of a decision diagram in which an evaluation path may be
     * longer than allowed.
     *
     * @param actualDepth the upper bound of the length of an evaluation path
     * @param limit the largest allowed length
     * @return the exception that refuses the diagram
     */
    public static IndexSizeLimitExceededException forDepth(int actualDepth, int limit) {
        return new IndexSizeLimitExceededException(ERROR_INDEX_DEPTH_LIMIT.formatted(actualDepth, limit));
    }

}
