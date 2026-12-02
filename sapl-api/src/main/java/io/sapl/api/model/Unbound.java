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
package io.sapl.api.model;

/**
 * The result of an evaluation pass that could not finish: at least one
 * attribute the expression reads has no value in the attribute bindings yet. The
 * attribute dependencies of the pass name what to subscribe to before the
 * expression is evaluated again.
 *
 * @since 5.0.0
 */
public enum Unbound implements StreamResult {
    /** The only instance. */
    INSTANCE
}
