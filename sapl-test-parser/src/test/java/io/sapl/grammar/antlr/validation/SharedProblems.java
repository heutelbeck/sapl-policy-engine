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

import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;
import static java.util.Map.entry;

import java.util.Map;

import lombok.experimental.UtilityClass;

/** Shared diagnostic templates visible in the grammar package. */
@UtilityClass
public class SharedProblems {

    public static final Map<String, String> TEMPLATES = Map.ofEntries(
            entry(ERROR_INCOMPLETE_UNICODE_ESCAPE, "incomplete-unicode-escape"),
            entry(ERROR_INVALID_ESCAPE, "invalid-escape"), entry(ERROR_INVALID_NAME, "invalid-name-character"),
            entry(ERROR_INVISIBLE_CHARACTER, "invisible-character"),
            entry(ERROR_MISMATCHED_BRACKET, "mismatched-bracket"),
            entry(ERROR_MISSING_CLOSING_BRACKET, "unclosed-bracket"),
            entry(ERROR_TYPOGRAPHIC_QUOTE, "typographic-quotation-mark"),
            entry(ERROR_UNCLOSED_BRACKET, "unclosed-bracket"), entry(ERROR_UNCLOSED_COMMENT, "unterminated-comment"),
            entry(ERROR_UNCLOSED_STRING, "unterminated-string"), entry(ERROR_UNEXPECTED, "unexpected-token"),
            entry(ERROR_UNEXPECTED_CHARACTER, "unexpected-character"), entry(ERROR_UNEXPECTED_END, "unexpected-token"),
            entry(ERROR_UNMATCHED_CLOSING_BRACKET, "unmatched-closing-bracket"),
            entry(SAPLValidator.ERROR_ESCAPED_BIDIRECTIONAL_CONTROL, "escaped-bidirectional-control"),
            entry(SAPLValidator.ERROR_LONE_SURROGATE_ESCAPE, "lone-surrogate-escape"));

}
