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

import io.sapl.api.model.ObjectValue;

/**
 * Service provider interface of a database for the attribute repository. Each
 * database has its own module, which registers its provider in
 * {@code META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider}.
 * The {@link AttributeRepositoryFactory} finds the providers through the
 * {@link java.util.ServiceLoader} and selects one by its type.
 *
 * @since 4.2.0
 */
public interface AttributeRepositoryProvider {

    /**
     * @return the type of the database, as the setting {@code type} names it
     */
    String type();

    /**
     * The most bytes the text of one value can have in the database at all,
     * in UTF-8 as {@link AttributeEncoding#valueText} writes it. The setting
     * {@code maxValueBytes} of a repository on the database may not be
     * larger. A transaction the database cannot hold as a whole is still
     * rejected by {@link RepositoryStore#fits}.
     *
     * @return the most bytes of the text of a value
     */
    int mostValueBytes();

    /**
     * Creates the access to the database. It connects only when it first needs
     * the database, so that a database that cannot be reached yet does not
     * keep the application from starting.
     *
     * @param settings the settings of the database, without the type
     * @return the access to the database
     * @throws NullPointerException if a required setting is missing. The
     * message names the setting
     * @throws IllegalArgumentException if a setting is invalid. The message
     * names the setting
     */
    RepositoryStore createStore(ObjectValue settings);
}
