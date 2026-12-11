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

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.toml.TomlFactory;
import tools.jackson.dataformat.toml.TomlMapper;

import java.io.IOException;
import java.math.BigDecimal;

/**
 * Function library providing TOML marshalling and unmarshalling operations.
 */
@FunctionLibrary(name = TomlFunctionLibrary.NAME, description = TomlFunctionLibrary.DESCRIPTION, libraryDocumentation = TomlFunctionLibrary.DOCUMENTATION)
public class TomlFunctionLibrary {

    public static final String NAME        = "toml";
    public static final String DESCRIPTION = "Function library for TOML marshalling and unmarshalling operations.";

    public static final String DOCUMENTATION = """
            # TOML Function Library

            Enables TOML configuration file processing in SAPL policies for systems using TOML-based
            configuration management. Parse TOML configuration files into SAPL values for policy
            evaluation, or serialize authorization configurations into TOML format for application
            configuration files and infrastructure management.

            ## Reading and Writing

            A text is read by TOML 1.1 into an object. Integers are signed 64-bit values and
            floats keep their digits. Dates and times are text, and a time written without
            seconds has the seconds `:00`. Infinity, NaN and integers beyond 64 bit are errors. Only an object can be written, and it must not contain null or
            whole numbers beyond 64 bit. The empty object writes the empty text.

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - The input is limited to 1 MB.
            - Parsing is bounded to a maximum nesting depth of 500 and a maximum number length of 1000 characters.
            - Serialization output is limited to 10000000 characters.

            These limits apply because this input may originate from the authorization subscription or from policy information points, which are not vetted to the same degree as the policies and variables shipped with the PDP configuration.
            """;

    static final String ERROR_DOCUMENT_NOT_OBJECT  = "TOML documents are tables. The value must be an object.";
    static final String ERROR_FAILED_TO_CONVERT    = "Failed to convert value to TOML: %s";
    static final String ERROR_FAILED_TO_PARSE      = "Failed to parse TOML: %s";
    static final String ERROR_INTEGER_OUT_OF_RANGE = "TOML integers must fit in a signed 64-bit value.";
    static final String ERROR_NOT_FINITE           = "TOML infinity and NaN are not numbers.";
    static final String ERROR_NULL                 = "TOML has no null.";

    private static final String SCHEMA_RETURNS_TEXT = """
            {
              "type": "string"
            }
            """;

    private static final BigDecimal MAX_INTEGER = BigDecimal.valueOf(Long.MAX_VALUE);
    private static final BigDecimal MIN_INTEGER = BigDecimal.valueOf(Long.MIN_VALUE);

    private static final TomlMapper TOML_MAPPER = TomlMapper
            .builder(TomlFactory.builder().streamReadConstraints(TextParseLimits.STREAM_READ_CONSTRAINTS).build())
            .build();

    /**
     * Converts a well-formed TOML document into a SAPL value.
     *
     * @param toml
     * the TOML text to parse
     *
     * @return the parsed TOML content as a Value, or an ErrorValue if parsing fails
     */
    @Function(docs = """
            ```tomlToVal(TEXT toml)```: Converts a well-formed TOML document into a SAPL value
            representing the content of the TOML document.

            Input longer than 1 MB (1048576 characters) is rejected with an error, and nesting
            depth is bounded, so a hostile attribute value cannot exhaust the evaluation thread.

            **Example:**
            ```sapl
            policy "permit_based_on_config"
            permit
               var configToml = "[resource]\\nowner = \\"alice\\"\\nclassification = \\"CONFIDENTIAL\\"\\naccessLevel = 3";
               var config = toml.tomlToVal(configToml);
               config.resource.owner == subject.name;
            ```
            """)
    public static Value tomlToVal(TextValue toml) {
        if (TextParseLimits.exceedsMaxInput(toml.value())) {
            return Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS);
        }
        try {
            val jsonNode = TOML_MAPPER.readTree(toml.value());
            val problem  = findUnreadable(jsonNode);
            if (problem != null) {
                return Value.error(problem);
            }
            return ValueJsonMarshaller.fromJsonNode(jsonNode);
        } catch (JacksonException exception) {
            return Value.error(ERROR_FAILED_TO_PARSE, exception.getOriginalMessage());
        }
    }

    /**
     * Converts a SAPL value into a TOML string representation.
     *
     * @param value
     * the value to convert to TOML
     *
     * @return a TextValue containing the TOML string representation, or an
     * ErrorValue if conversion fails
     */
    @Function(docs = """
            ```valToToml(value)```: Converts a SAPL value into a TOML string representation.

            **Example:**
            ```sapl
            policy "export_policy_config"
            permit
               var policyConfig = {"permissions":{"user":"bob","actions":["READ","WRITE"],"resources":["/api/data"]}};
               var configToml = toml.valToToml(policyConfig);
               // configToml contains TOML-formatted configuration
            ```
            """, schema = SCHEMA_RETURNS_TEXT)
    public static Value valToToml(Value value) {
        if (ValueJsonMarshaller.isJsonCompatible(value)) {
            if (!(value instanceof ObjectValue document)) {
                return Value.error(ERROR_DOCUMENT_NOT_OBJECT);
            }
            if (document.isEmpty()) {
                return Value.of("");
            }
            val problem = findUnwritable(value);
            if (problem != null) {
                return Value.error(problem);
            }
        }
        try {
            val jsonNode   = ValueJsonMarshaller.toJsonNode(value);
            val tomlString = TextOutputLimits.write(writer -> TOML_MAPPER.writeValue(writer, jsonNode));
            return Value.of(tomlString);
        } catch (JacksonException | IllegalArgumentException | IOException exception) {
            return Value.error(ERROR_FAILED_TO_CONVERT, TextOutputLimits.reason(exception));
        }
    }

    private static String findUnreadable(JsonNode node) {
        if (node.isIntegralNumber() && !node.canConvertToLong()) {
            return ERROR_INTEGER_OUT_OF_RANGE;
        }
        if (node.isDouble() && !Double.isFinite(node.doubleValue())) {
            return ERROR_NOT_FINITE;
        }
        for (val child : node) {
            val problem = findUnreadable(child);
            if (problem != null) {
                return problem;
            }
        }
        return null;
    }

    private static String findUnwritable(Value value) {
        return switch (value) {
        case NullValue ignored                                               -> ERROR_NULL;
        case NumberValue(BigDecimal number) when isIntegerOutOfRange(number) -> ERROR_INTEGER_OUT_OF_RANGE;
        case ArrayValue array                                                -> findUnwritableIn(array);
        case ObjectValue object                                              -> findUnwritableIn(object.values());
        default                                                              -> null;
        };
    }

    private static String findUnwritableIn(Iterable<Value> values) {
        for (val value : values) {
            val problem = findUnwritable(value);
            if (problem != null) {
                return problem;
            }
        }
        return null;
    }

    private static boolean isIntegerOutOfRange(BigDecimal number) {
        return number.stripTrailingZeros().scale() <= 0
                && (number.compareTo(MIN_INTEGER) < 0 || number.compareTo(MAX_INTEGER) > 0);
    }
}
