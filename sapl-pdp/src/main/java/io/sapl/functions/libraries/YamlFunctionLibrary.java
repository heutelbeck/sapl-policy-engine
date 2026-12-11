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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.events.AliasEvent;
import org.snakeyaml.engine.v2.events.CollectionStartEvent;
import org.snakeyaml.engine.v2.events.Event;
import org.snakeyaml.engine.v2.events.MappingStartEvent;
import org.snakeyaml.engine.v2.events.NodeEvent;
import org.snakeyaml.engine.v2.events.ScalarEvent;
import org.snakeyaml.engine.v2.events.SequenceStartEvent;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.nodes.Tag;
import org.snakeyaml.engine.v2.resolver.CoreScalarResolver;
import org.snakeyaml.engine.v2.resolver.ScalarResolver;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Function library providing YAML marshalling and unmarshalling operations.
 */
@FunctionLibrary(name = YamlFunctionLibrary.NAME, description = YamlFunctionLibrary.DESCRIPTION, libraryDocumentation = YamlFunctionLibrary.DOCUMENTATION)
public class YamlFunctionLibrary {

    public static final String NAME        = "yaml";
    public static final String DESCRIPTION = "Function library for YAML marshalling and unmarshalling operations.";

    public static final String DOCUMENTATION = """
            # YAML Function Library

            Enables YAML processing in SAPL policies for configuration-based authorization systems
            and cloud-native environments. Parse YAML configurations into SAPL values for policy
            evaluation, or serialize authorization decisions into YAML format for integration with
            infrastructure-as-code and configuration management systems.

            ## Reading

            A text must hold exactly one document. It is read by the YAML 1.2 Core schema:
            `null`, `~` and the empty scalar are null, `true` and `false` are booleans, and
            decimal, `0o` octal and `0x` hexadecimal integers and decimals are exact numbers.
            Every other plain scalar, such as `yes`, `on` or `2001-12-14`, and every quoted scalar
            is text. Infinity and NaN are errors. The tags `!!str`, `!!null`, `!!bool`, `!!int`,
            `!!float`, `!!map` and `!!seq` are supported. Aliases resolve to their anchored values.
            Keys are the text as read, so `1: a` has the key `"1"`, and a duplicate key keeps the
            last value. Any failure makes the whole call an error.

            ## Writing

            A value is written as block YAML with two spaces of indentation and a line feed after
            every line. Every text is written in double quotes, so no text can be read as a number,
            a boolean or null. A key is written plain when it is an identifier of letters, digits
            and underscores and no word YAML reads as a boolean or null, and in double quotes
            otherwise. An empty array is `[]` and an empty object is `{}`. A number is written as
            SAPL writes it as JSON.

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - The input is limited to 1 MB.
            - Parsing is bounded to a maximum nesting depth of 500 and a maximum number length of 1000 characters.
            - At most 50 aliases may refer to collections. Recursive aliases are rejected.
            - Serialization output is limited to 10000000 characters.

            These limits apply because this input may originate from the authorization subscription or from policy information points, which are not vetted to the same degree as the policies and variables shipped with the PDP configuration.
            """;

    static final String ERROR_FAILED_TO_CONVERT = "Failed to convert value to YAML: %s";
    static final String ERROR_FAILED_TO_PARSE   = "Failed to parse YAML: %s";
    static final String ERROR_KEY_NOT_SCALAR    = "YAML object keys must be scalars.";
    static final String ERROR_NESTED_TOO_DEEPLY = "YAML documents may nest at most %d levels.";
    static final String ERROR_NOT_FINITE        = "YAML infinity and NaN are not numbers.";
    static final String ERROR_NO_DOCUMENT       = "The YAML text contains no document.";
    static final String ERROR_NUMBER_TOO_LONG   = "YAML numbers may have at most %d characters.";
    static final String ERROR_SEVERAL_DOCUMENTS = "The YAML text must contain only one document.";
    static final String ERROR_TAG_MISMATCH      = "The YAML tag '%s' does not match its node.";
    static final String ERROR_TOO_MANY_ALIASES  = "YAML documents may use at most %d aliases to collections.";
    static final String ERROR_UNRESOLVED_ALIAS  = "The YAML alias '%s' refers to no completed anchor.";

    static final int MAX_COLLECTION_ALIASES = 50;
    static final int MAX_NESTING_DEPTH      = 500;
    static final int MAX_NUMBER_LENGTH      = 1000;

    private static final String SCHEMA_RETURNS_TEXT = """
            {
              "type": "string"
            }
            """;

    private static final LoadSettings   LOAD_SETTINGS = LoadSettings.builder().build();
    private static final ScalarResolver CORE_SCHEMA   = new CoreScalarResolver(false);

    /**
     * Converts a well-formed YAML document into a SAPL value.
     *
     * @param yaml
     * the YAML text to parse
     *
     * @return the parsed YAML content as a Value, or an ErrorValue if parsing fails
     */
    @Function(docs = """
            ```yamlToVal(TEXT yaml)```: Converts a well-formed YAML document into a SAPL value
            representing the content of the YAML document.

            Input longer than 1 MB (1048576 characters) is rejected with an error, and nesting
            depth is bounded, so a hostile attribute value cannot exhaust the evaluation thread.

            **Example:**
            ```sapl
            policy "permit_resource_owner"
            permit
               var resourceConfig = "owner: alice\\nclassification: CONFIDENTIAL\\naccessLevel: 3";
               var parsedResource = yaml.yamlToVal(resourceConfig);
               parsedResource.owner == subject.name;
            ```
            """)
    public static Value yamlToVal(TextValue yaml) {
        if (TextParseLimits.exceedsMaxInput(yaml.value())) {
            return Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS);
        }
        try {
            return new DocumentReader(new Parse(LOAD_SETTINGS).parseString(yaml.value()).iterator()).document();
        } catch (YamlEngineException exception) {
            return Value.error(ERROR_FAILED_TO_PARSE, exception.getMessage());
        }
    }

    /**
     * Converts a SAPL value into a YAML string representation.
     *
     * @param value
     * the value to convert to YAML
     *
     * @return a TextValue containing the YAML string representation, or an
     * ErrorValue if conversion fails
     */
    @Function(docs = """
            ```valToYaml(value)```: Converts a SAPL value into block YAML. Every text is written
            in double quotes.

            **Example:**
            ```sapl
            policy "export_audit_log"
            permit
               var auditEntry = {"user":"bob","action":"READ","resource":"/api/data","timestamp":"2025-01-15T10:30:00Z"};
               var auditYaml = yaml.valToYaml(auditEntry);
               // auditYaml is "user: \\"bob\\"\\naction: \\"READ\\"\\n..."
            ```
            """, schema = SCHEMA_RETURNS_TEXT)
    public static Value valToYaml(Value value) {
        try {
            return Value.of(YamlValueWriter.write(value));
        } catch (IllegalArgumentException | IOException exception) {
            return Value.error(ERROR_FAILED_TO_CONVERT, exception.getMessage());
        }
    }

    /**
     * Reads the one document of a YAML text by the YAML 1.2 Core schema. An error
     * value as a result means the document is rejected.
     */
    @RequiredArgsConstructor
    private static final class DocumentReader {

        private final Iterator<Event> events;

        private final Map<String, Value>  anchors     = new HashMap<>();
        private final Map<String, String> scalarTexts = new HashMap<>();

        private int collectionAliases;

        Value document() {
            events.next();
            if (events.next().getEventId() != Event.ID.DocumentStart) {
                return Value.error(ERROR_NO_DOCUMENT);
            }
            val value = node(events.next(), 0);
            if (value instanceof ErrorValue) {
                return value;
            }
            events.next();
            if (events.next().getEventId() != Event.ID.StreamEnd) {
                return Value.error(ERROR_SEVERAL_DOCUMENTS);
            }
            return value;
        }

        private Value node(Event event, int depth) {
            return switch (event) {
            case AliasEvent alias         -> aliased(alias.getAlias().getValue());
            case ScalarEvent scalar       -> {
                scalar.getAnchor().ifPresent(anchor -> scalarTexts.put(anchor.getValue(), scalar.getValue()));
                yield remember(scalar, scalarOf(scalar));
            }
            case SequenceStartEvent start -> remember(start, sequence(start, depth + 1));
            case MappingStartEvent start  -> remember(start, mapping(start, depth + 1));
            default                       -> Value.error(ERROR_FAILED_TO_PARSE, event);
            };
        }

        private Value sequence(SequenceStartEvent start, int depth) {
            val problem = collectionProblem(start, Tag.SEQ, depth);
            if (problem != null) {
                return problem;
            }
            val items = ArrayValue.builder();
            for (var event = events.next(); event.getEventId() != Event.ID.SequenceEnd; event = events.next()) {
                val item = node(event, depth);
                if (item instanceof ErrorValue) {
                    return item;
                }
                items.add(item);
            }
            return items.build();
        }

        private Value mapping(MappingStartEvent start, int depth) {
            val problem = collectionProblem(start, Tag.MAP, depth);
            if (problem != null) {
                return problem;
            }
            val entries = new LinkedHashMap<String, Value>();
            for (var event = events.next(); event.getEventId() != Event.ID.MappingEnd; event = events.next()) {
                val key = keyOf(event);
                if (key == null) {
                    return Value.error(ERROR_KEY_NOT_SCALAR);
                }
                val entry = node(events.next(), depth);
                if (entry instanceof ErrorValue) {
                    return entry;
                }
                entries.put(key, entry);
            }
            return ObjectValue.builder().putAll(entries).build();
        }

        private static Value collectionProblem(CollectionStartEvent start, Tag kind, int depth) {
            if (depth > MAX_NESTING_DEPTH) {
                return Value.error(ERROR_NESTED_TOO_DEEPLY, MAX_NESTING_DEPTH);
            }
            val tag = start.getTag();
            if (tag.isPresent() && !kind.getValue().equals(tag.get())) {
                return Value.error(ERROR_TAG_MISMATCH, tag.get());
            }
            return null;
        }

        // The key is the text as read. A null result means the key is no scalar.
        private String keyOf(Event event) {
            if (event instanceof AliasEvent alias) {
                return scalarTexts.get(alias.getAlias().getValue());
            }
            if (event instanceof ScalarEvent scalar) {
                node(scalar, 0);
                return scalar.getValue();
            }
            return null;
        }

        private Value aliased(String anchor) {
            val target = anchors.get(anchor);
            if (target == null) {
                return Value.error(ERROR_UNRESOLVED_ALIAS, anchor);
            }
            if (target instanceof ArrayValue || target instanceof ObjectValue) {
                collectionAliases++;
                if (collectionAliases > MAX_COLLECTION_ALIASES) {
                    return Value.error(ERROR_TOO_MANY_ALIASES, MAX_COLLECTION_ALIASES);
                }
            }
            return target;
        }

        private Value remember(NodeEvent event, Value value) {
            if (!(value instanceof ErrorValue)) {
                event.getAnchor().ifPresent(anchor -> anchors.put(anchor.getValue(), value));
            }
            return value;
        }

        private static Value scalarOf(ScalarEvent scalar) {
            val text    = scalar.getValue();
            val content = CORE_SCHEMA.resolve(text, true);
            var tag     = Tag.STR;
            if (scalar.getTag().isPresent()) {
                tag = new Tag(scalar.getTag().get());
                if (!Tag.STR.equals(tag) && !tag.equals(content) && !isDecimalIntegerAsFloat(tag, content, text)) {
                    return Value.error(ERROR_TAG_MISMATCH, tag);
                }
            } else if (scalar.isPlain()) {
                tag = content;
            }
            if (Tag.NULL.equals(tag)) {
                return Value.NULL;
            }
            if (Tag.BOOL.equals(tag)) {
                return Value.of("true".equalsIgnoreCase(text));
            }
            if (Tag.INT.equals(tag) || Tag.FLOAT.equals(tag)) {
                return numberOf(text);
            }
            return Value.of(text);
        }

        // A decimal integer is a float of the core schema as well. Octal and hexadecimal are not.
        private static boolean isDecimalIntegerAsFloat(Tag tag, Tag content, String text) {
            return Tag.FLOAT.equals(tag) && Tag.INT.equals(content) && !text.startsWith("0o") && !text.startsWith("0x");
        }

        private static Value numberOf(String text) {
            if (text.length() > MAX_NUMBER_LENGTH) {
                return Value.error(ERROR_NUMBER_TOO_LONG, MAX_NUMBER_LENGTH);
            }
            val lowerCase = text.toLowerCase(Locale.ROOT);
            if (lowerCase.endsWith(".inf") || lowerCase.endsWith(".nan")) {
                return Value.error(ERROR_NOT_FINITE);
            }
            if (lowerCase.startsWith("0o")) {
                return NumberValueLimits.boundedNumber(new BigDecimal(new BigInteger(text.substring(2), 8)));
            }
            if (lowerCase.startsWith("0x")) {
                return NumberValueLimits.boundedNumber(new BigDecimal(new BigInteger(text.substring(2), 16)));
            }
            return NumberValueLimits.parseBoundedNumber(text);
        }
    }
}
