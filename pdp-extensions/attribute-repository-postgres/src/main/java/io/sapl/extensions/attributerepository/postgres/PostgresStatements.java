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
package io.sapl.extensions.attributerepository.postgres;

import static io.sapl.extensions.attributerepository.postgres.PostgresSchema.withPrefix;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.sapl.extensions.attributerepository.InvalidSettingsException;
import lombok.val;

/**
 * The statements of {@link PostgresSchema} for one table prefix, built once
 * when the store is created. The prefix is the only text that enters the SQL,
 * and it is checked to be a plain name before. Values are always parameters.
 * The filter conditions of a list or count come only from
 * {@link FilterCondition}.
 *
 * @param channel the channel of the notifications
 * @param commit commits the operations of a transaction
 * @param complete whether every table and function exists
 * @param countTemplate counts values, with the place for the conditions
 * @param create creates the tables and functions
 * @param endDue ends the values that are due
 * @param hasVersion whether the function that tells the version exists
 * @param listTemplate lists values, with the place for the conditions
 * @param listen listens to the channel
 * @param lockAlone holds the lock of the schema alone
 * @param point the point of the order of a PDP id
 * @param sharedLock holds the lock of the schema shared
 * @param transactionsAfter the records after a sequence number
 * @param trim deletes old records and receipts
 * @param unlisten ends listening to the channel
 * @param unlockAlone gives the lock held alone back
 * @param values the values of addresses
 * @param versionOf the version of the tables and functions
 */
record PostgresStatements(
        String channel,
        String commit,
        String complete,
        String countTemplate,
        String create,
        String endDue,
        String hasVersion,
        String listTemplate,
        String listen,
        String lockAlone,
        String point,
        String sharedLock,
        String transactionsAfter,
        String trim,
        String unlisten,
        String unlockAlone,
        String values,
        String versionOf) {

    static final String ERROR_INVALID_PREFIX = "The table prefix '%s' is not a valid name. It must match %s and have at most %d characters.";

    /** The longest prefix, so that every derived name fits the name length of PostgreSQL. */
    static final int MAX_PREFIX_LENGTH = 40;

    /** The form of a prefix, an argument of {@link #ERROR_INVALID_PREFIX}. */
    static final Pattern PREFIX_PATTERN = Pattern.compile("[a-z_][a-z0-9_]*");

    /**
     * @param prefix the prefix of every table and function name
     * @return the statements for the prefix
     * @throws InvalidSettingsException if the prefix is not a valid name
     */
    static PostgresStatements forPrefix(String prefix) {
        if (!PREFIX_PATTERN.matcher(prefix).matches() || prefix.length() > MAX_PREFIX_LENGTH) {
            throw new InvalidSettingsException(
                    ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern(), MAX_PREFIX_LENGTH));
        }
        val channel = withPrefix(PostgresSchema.CHANNEL, prefix);
        return new PostgresStatements(channel, withPrefix(PostgresSchema.COMMIT, prefix),
                withPrefix(PostgresSchema.COMPLETE, prefix), withPrefix(PostgresSchema.COUNT, prefix),
                withPrefix(PostgresSchema.CREATE, prefix), withPrefix(PostgresSchema.END_DUE, prefix),
                withPrefix(PostgresSchema.HAS_VERSION, prefix), withPrefix(PostgresSchema.LIST, prefix),
                "LISTEN " + channel, withPrefix(PostgresSchema.LOCK_ALONE, prefix),
                withPrefix(PostgresSchema.POINT, prefix), withPrefix(PostgresSchema.SHARED_LOCK, prefix),
                withPrefix(PostgresSchema.TRANSACTIONS_AFTER, prefix), withPrefix(PostgresSchema.TRIM, prefix),
                "UNLISTEN " + channel, withPrefix(PostgresSchema.UNLOCK_ALONE, prefix),
                withPrefix(PostgresSchema.VALUES, prefix), withPrefix(PostgresSchema.VERSION_OF, prefix));
    }

    /**
     * @param conditions the conditions of a filter
     * @return the statement that lists the values the conditions select
     */
    String list(List<FilterCondition> conditions) {
        return withConditions(listTemplate, conditions);
    }

    /**
     * @param conditions the conditions of a filter
     * @return the statement that counts the values the conditions select
     */
    String count(List<FilterCondition> conditions) {
        return withConditions(countTemplate, conditions);
    }

    private static String withConditions(String statement, List<FilterCondition> conditions) {
        return statement.replace(PostgresSchema.CONDITIONS,
                conditions.stream().map(FilterCondition::sql).collect(Collectors.joining()));
    }
}
