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
/**
 * A precompiled profile of JSON Schema 2020-12 for SAPL values. The README of
 * the module describes the profile.
 * <p>
 * {@link io.sapl.schema.Schema#compile} turns a schema into an immutable
 * {@link io.sapl.schema.Schema} in three steps:
 * <ol>
 * <li>{@code SchemaReader} reads the schema and the variable schemas it
 * references. Every schema in these documents becomes a node: each root, each
 * definition, the schema of each field and element, each schema of allOf, each
 * member of a union. A node is known by its index in one list.</li>
 * <li>{@code SchemaGraph} resolves the references, the schemas of allOf and
 * the unions. It refuses a node that describes a value through itself.</li>
 * <li>Each node gets a {@code Chain}: its own {@code Rule}, followed by the
 * chain of the node it refers to. A rule holds the assertions of a node, what
 * it says about fields and elements and the chains of its schemas of
 * allOf.</li>
 * </ol>
 * A compiled schema serves two uses. {@code Validator} walks a value and
 * applies the rules of the chains that hold at each part of it.
 * {@code Completion} walks the nodes and lists the paths they describe.
 * <p>
 * No step uses recursion, so a deep schema or a deep value cannot exhaust the
 * stack. {@link io.sapl.schema.SchemaLimits} bounds the size of a schema, the
 * depth of a value, the number of errors and the work of a regular expression.
 * The caller of {@link io.sapl.schema.Schema#proposals} bounds the number of
 * proposals. The width of a value is not bounded.
 */
package io.sapl.schema;
