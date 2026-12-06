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

/**
 * A condition of a filter on the parts of an address, as a fixed piece of SQL
 * that a list or count appends. Its values are parameters, never part of the
 * SQL.
 */
enum FilterCondition {

    /** The name of the address is the parameter. */
    NAME_IS(" AND (a.address_parts->>'name') COLLATE \"C\" = ?"),

    /** The name of the address lies from the first parameter to before the second. */
    NAME_FROM_TO(" AND (a.address_parts->>'name') COLLATE \"C\" >= ? AND (a.address_parts->>'name') COLLATE \"C\" < ?"),

    /** The address has no entity. */
    NO_ENTITY(" AND a.address_parts IS NOT NULL AND a.address_parts->'entity' IS NULL"),

    /** The entity of the address is the parameter, as the text of a part of an address. */
    ENTITY_IS(" AND a.address_parts->'entity' = ?::jsonb"),

    /** The argument at the first parameter is the second, as the text of a part of an address. */
    ARGUMENT_IS(" AND a.address_parts->'arguments'->(?::integer) = ?::jsonb"),

    /** The address has as many arguments as the parameter. */
    ARGUMENT_COUNT_IS(" AND jsonb_array_length(a.address_parts->'arguments') = ?");

    private final String sql;

    FilterCondition(String sql) {
        this.sql = sql;
    }

    String sql() {
        return sql;
    }
}
