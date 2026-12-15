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

import static io.sapl.schema.SchemaProblem.ID_MISMATCH;
import static io.sapl.schema.SchemaProblem.INVALID_ID;
import static io.sapl.schema.SchemaProblem.INVALID_REFERENCE;
import static java.lang.Character.digit;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * The target of a reference: the root of a schema document or one definition
 * directly below its root.
 *
 * @param variable the variable whose schema is the document, or null for the
 * document that holds the reference
 * @param definition the name of the definition, or null for the root
 */
record Reference(@Nullable String variable, @Nullable String definition) {
    private static final String VARIABLE_URI_PREFIX = "sapl:variable:";
    private static final String DEFINITION_FRAGMENT_PREFIX = "#/$defs/";

    /**
     * Rejects a schema ID that is no URI reference, has a nonempty fragment or differs from the URI of the variable.
     */
    static void requireValidId(Value value, Pointer pointer, @Nullable String variable) {
        if (!(value instanceof TextValue(String id))) {
            throw pointer.problem(INVALID_ID);
        }
        val uri = uri(id);
        if (uri == null || uri.getRawFragment() != null && !uri.getRawFragment().isEmpty()) {
            throw pointer.problem(INVALID_ID);
        }
        if (variable != null && !id.equals(VARIABLE_URI_PREFIX + variable)) {
            throw pointer.problem(ID_MISMATCH);
        }
    }

    static Reference parse(Value value, Pointer pointer) {
        if (!(value instanceof TextValue(String location))) {
            throw pointer.problem(INVALID_REFERENCE);
        }
        if ("#".equals(location)) {
            return new Reference(null, null);
        }
        if (uri(location) == null) {
            throw pointer.problem(INVALID_REFERENCE);
        }
        String variable = null;
        var    fragment = location;
        if (location.startsWith(VARIABLE_URI_PREFIX)) {
            val fragmentStart = location.indexOf('#');
            variable = location.substring(VARIABLE_URI_PREFIX.length(),
                    fragmentStart < 0 ? location.length() : fragmentStart);
            if (variable.isBlank() || variable.contains("/") || variable.contains("?") || variable.contains(":")) {
                throw pointer.problem(INVALID_REFERENCE);
            }
            if (fragmentStart < 0) {
                return new Reference(variable, null);
            }
            fragment = location.substring(fragmentStart);
        }
        if (!fragment.startsWith(DEFINITION_FRAGMENT_PREFIX)) {
            throw pointer.problem(INVALID_REFERENCE);
        }
        val pointerToken = decode(fragment.substring(DEFINITION_FRAGMENT_PREFIX.length()));
        if (pointerToken == null || pointerToken.contains("/")) {
            throw pointer.problem(INVALID_REFERENCE);
        }
        val name = unescape(pointerToken);
        if (name == null) {
            throw pointer.problem(INVALID_REFERENCE);
        }
        return new Reference(variable, name);
    }

    /**
     * @return the name that the token of a JSON Pointer stands for, or null if
     * a tilde in it is not followed by 0 or 1
     */
    private static @Nullable String unescape(String token) {
        val name  = new StringBuilder(token.length());
        var index = 0;
        while (index < token.length()) {
            val character = token.charAt(index);
            if (character != '~') {
                name.append(character);
                index++;
            } else if (token.startsWith("~0", index)) {
                name.append('~');
                index += 2;
            } else if (token.startsWith("~1", index)) {
                name.append('/');
                index += 2;
            } else {
                return null;
            }
        }
        return name.toString();
    }

    /** @return the URI, or null if the text is none */
    private static @Nullable URI uri(String text) {
        try {
            return new URI(text);
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    /**
     * @return the token without percent escapes, or null if the token or the
     * bytes its escapes stand for are no UTF-8 text
     */
    private static @Nullable String decode(String token) {
        // An unpaired surrogate has no bytes of its own and would be read as another character.
        if (!UTF_8.newEncoder().canEncode(token)) {
            return null;
        }
        val bytes  = token.getBytes(UTF_8);
        var length = 0;
        // URI syntax has already established that every percent escape has two hex digits.
        var index = 0;
        while (index < bytes.length) {
            if (bytes[index] == '%') {
                val high = digit(bytes[index + 1], 16);
                val low  = digit(bytes[index + 2], 16);
                bytes[length]  = (byte) (high * 16 + low);
                index         += 3;
            } else {
                bytes[length] = bytes[index];
                index++;
            }
            length++;
        }
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString();
        } catch (CharacterCodingException ignored) {
            return null;
        }
    }
}
