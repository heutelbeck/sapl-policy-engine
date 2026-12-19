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
package io.sapl.grammar.antlr.validation;

/** A problem in a SAPL or SAPLtest document. */
public sealed interface DocumentError permits SyntaxError, ValidationError {

    /** @return the kebab-case problem code */
    String code();

    /** @return the inclusive start of the marked region */
    SourcePosition start();

    /** @return the exclusive end of the marked region */
    SourcePosition end();

    /** @return the explanation for the author */
    String message();

}
