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
package io.sapl.extensions.attributerepository.mongo;

import java.util.regex.Pattern;

import io.sapl.extensions.attributerepository.InvalidSettingsException;

/**
 * The names of the collections of the repository for one prefix, built once
 * when the store is created. The prefix is checked to be a plain name before.
 *
 * @param values the collection of the attribute values
 * @param receipts the collection of the receipts of transaction ids
 * @param transactions the collection of the records of transactions
 * @param sequenceNumbers the collection of the last sequence number per PDP
 * id
 */
record MongoCollectionNames(String values, String receipts, String transactions, String sequenceNumbers) {

    static final String ERROR_INVALID_PREFIX = "The collection prefix '%s' is not a valid name. It must match %s.";

    /** The form of a prefix, an argument of {@link #ERROR_INVALID_PREFIX}. */
    static final Pattern PREFIX_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,40}");

    /**
     * @param prefix the prefix of every collection name
     * @return the names for the prefix
     * @throws InvalidSettingsException if the prefix is not a valid name
     */
    static MongoCollectionNames forPrefix(String prefix) {
        if (!PREFIX_PATTERN.matcher(prefix).matches()) {
            throw new InvalidSettingsException(ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern()));
        }
        return new MongoCollectionNames(prefix + "_values", prefix + "_receipts", prefix + "_transactions",
                prefix + "_sequence_numbers");
    }
}
