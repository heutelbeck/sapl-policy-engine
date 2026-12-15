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

import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * A path the schema describes, with the kinds of value it allows there. The
 * text of the path is built when it is asked for, because the proposals of
 * one schema share the leading segments of their paths.
 */
public final class Proposal {
    private final EditorPath       path;
    private final Set<Kind>        kinds;
    private final @Nullable String description;

    Proposal(EditorPath path, Set<Kind> kinds, @Nullable String description) {
        this.path        = path;
        this.kinds       = Set.copyOf(kinds);
        this.description = description;
    }

    /**
     * Gives the text of the path as the editor shows it.
     *
     * @return the path prefix followed by the fields and elements of the path
     */
    public String path() {
        return path.text();
    }

    /**
     * Gives the kinds of value the schema allows at the path.
     *
     * @return the kinds, merged over all schemas that lead to the path. They
     * can include a kind that only the combination of several schemas
     * excludes. In a truncated result they can lack a kind that a schema
     * behind the end of the search allows.
     */
    public Set<Kind> kinds() {
        return kinds;
    }

    /**
     * Gives the description of the first schema at the path that has one.
     *
     * @return the description, or null if no schema at the path has one. In a
     * truncated result a schema behind the end of the search can have one.
     */
    public @Nullable String description() {
        return description;
    }
}
