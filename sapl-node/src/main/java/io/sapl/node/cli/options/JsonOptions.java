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
package io.sapl.node.cli.options;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.TypeConversionException;

/**
 * Reads every command line option that takes JSON. The text must be exactly
 * one JSON value, read by the rules of the value model, so numbers keep every
 * digit. Anything else is a usage error: a text is written in quotes, as in
 * JSON, and is never guessed.
 */
public final class JsonOptions {

    static final String ERROR_NOT_AN_ARRAY  = "The JSON value must be an array.";
    static final String ERROR_NOT_AN_OBJECT = "The JSON value must be an object.";
    static final String ERROR_NOT_JSON      = "The text is no JSON: %s";

    private JsonOptions() {
    }

    private static Value json(String text) {
        val value = ValueJsonMarshaller.json(text);
        if (value instanceof ErrorValue error) {
            throw new TypeConversionException(ERROR_NOT_JSON.formatted(error.message()));
        }
        return value;
    }

    /** Reads any JSON value. */
    public static final class JsonValue implements ITypeConverter<Value> {
        @Override
        public Value convert(String text) {
            return json(text);
        }
    }

    /**
     * Reads a JSON array. The option is declared as {@link Value}, since picocli
     * takes a field of a list type for an option that is given several times.
     */
    public static final class JsonArray implements ITypeConverter<Value> {
        @Override
        public Value convert(String text) {
            val value = json(text);
            if (!(value instanceof ArrayValue)) {
                throw new TypeConversionException(ERROR_NOT_AN_ARRAY);
            }
            return value;
        }
    }

    /**
     * Reads a JSON object. The option is declared as {@link Value}, since picocli
     * takes a field of a map type for an option of key-value pairs.
     */
    public static final class JsonObject implements ITypeConverter<Value> {
        @Override
        public Value convert(String text) {
            val value = json(text);
            if (!(value instanceof ObjectValue)) {
                throw new TypeConversionException(ERROR_NOT_AN_OBJECT);
            }
            return value;
        }
    }
}
