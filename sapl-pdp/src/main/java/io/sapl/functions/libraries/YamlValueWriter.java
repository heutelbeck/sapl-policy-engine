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
package io.sapl.functions.libraries;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.io.IOException;
import java.io.Writer;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/** Writes SAPL values as block YAML within the limit of the text output. */
@UtilityClass
class YamlValueWriter {
    static final String ERROR_ERROR_VALUE     = "An error cannot be written as YAML: %s";
    static final String ERROR_NESTED_TOO_DEEP = "The value nests too deeply to be written as YAML.";
    static final String ERROR_UNDEFINED       = "An undefined value cannot be written as YAML.";

    private static final String      INDENT     = "  ".repeat(ValueJsonMarshaller.MAX_DEPTH);
    private static final Pattern     IDENTIFIER = Pattern.compile("[A-Za-z_]\\w*");
    private static final Set<String> RESERVED   = Set.of("y", "Y", "n", "N", "yes", "Yes", "YES", "no", "No", "NO",
            "on", "On", "ON", "off", "Off", "OFF", "true", "True", "TRUE", "false", "False", "FALSE", "null", "Null",
            "NULL");

    static String write(Value value) throws IOException {
        return TextOutputLimits.write(output -> writeNode(output, value, 0));
    }

    private static void writeNode(Writer output, Value value, int depth) throws IOException {
        val collection = value instanceof ObjectValue || value instanceof ArrayValue;
        if (depth >= ValueJsonMarshaller.MAX_DEPTH || (collection && depth + 1 >= ValueJsonMarshaller.MAX_DEPTH)) {
            throw new IllegalArgumentException(ERROR_NESTED_TOO_DEEP);
        }
        switch (value) {
        case ObjectValue object when !object.isEmpty() -> writeEntries(output, object, depth);
        case ArrayValue array when !array.isEmpty()    -> writeItems(output, array, depth);
        default                                        -> writeScalar(output, value, depth);
        }
    }

    private static void writeEntries(Writer output, ObjectValue object, int depth) throws IOException {
        if (depth > 0) {
            output.write('\n');
        }
        for (val entry : object.entrySet()) {
            output.write(INDENT, 0, 2 * depth);
            val key = entry.getKey();
            if (IDENTIFIER.matcher(key).matches() && !RESERVED.contains(key)) {
                output.write(key);
            } else {
                writeQuoted(output, key);
            }
            output.write(':');
            writeNode(output, entry.getValue(), depth + 1);
        }
    }

    private static void writeItems(Writer output, ArrayValue array, int depth) throws IOException {
        if (depth > 0) {
            output.write('\n');
        }
        for (val item : array) {
            output.write(INDENT, 0, 2 * depth);
            output.write('-');
            writeNode(output, item, depth + 1);
        }
    }

    private static void writeScalar(Writer output, Value value, int depth) throws IOException {
        if (depth > 0) {
            output.write(' ');
        }
        switch (value) {
        case ErrorValue error           ->
            throw new IllegalArgumentException(ERROR_ERROR_VALUE.formatted(error.message()));
        case UndefinedValue ignored     -> throw new IllegalArgumentException(ERROR_UNDEFINED);
        case TextValue(String text)     -> writeQuoted(output, text);
        case NullValue ignored          -> output.write("null");
        case BooleanValue(boolean flag) -> output.write(Boolean.toString(flag));
        case NumberValue(var number)    -> output.write(number.toString());
        case ArrayValue ignored         -> output.write("[]");
        case ObjectValue ignored        -> output.write("{}");
        }
        output.write('\n');
    }

    private static void writeQuoted(Writer output, String text) throws IOException {
        output.write('"');
        int start = 0;
        for (var offset = 0; offset < text.length(); offset++) {
            val c      = text.charAt(offset);
            val escape = switch (c) {
                       case '"'  -> "\\\"";
                       case '\\' -> "\\\\";
                       case '\b' -> "\\b";
                       case '\t' -> "\\t";
                       case '\n' -> "\\n";
                       case '\f' -> "\\f";
                       case '\r' -> "\\r";
                       default   -> (c < 0x20 || (c >= 0x7F && c <= 0x9F && c != 0x85) || c >= 0xFFFE)
                               ? "\\u" + HexFormat.of().toHexDigits(c)
                               : null;
                       };
            if (escape != null) {
                output.write(text, start, offset - start);
                output.write(escape);
                start = offset + 1;
            }
        }
        output.write(text, start, text.length() - start);
        output.write('"');
    }
}
