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

import java.util.List;

/**
 * The paths a schema describes, or the first of them if their number was limited.
 *
 * @param entries the proposals in schema order
 * @param isTruncated whether the limit left paths out
 */
public record Proposals(List<Proposal> entries, boolean isTruncated) {
    /**
     * Takes an immutable copy.
     *
     * @param entries the proposals in schema order
     * @param isTruncated whether the limit left paths out
     * @throws NullPointerException if the list or an entry is null
     */
    public Proposals {
        entries = List.copyOf(entries);
    }
}
