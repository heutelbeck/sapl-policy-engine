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
import io.sapl.api.model.*;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.MappingIterator;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.dataformat.csv.CsvFactory;
import tools.jackson.dataformat.csv.CsvMapper;
import tools.jackson.dataformat.csv.CsvReadFeature;
import tools.jackson.dataformat.csv.CsvSchema;

import java.io.IOException;
import java.util.Map;

/**
 * CSV parsing and generation for authorization policies.
 * <p>
 * Note: CSV parsing loads the entire document into memory. For very large CSV
 * files (100,000+ rows), consider
 * processing in chunks or using external data sources.
 */
@FunctionLibrary(name = CsvFunctionLibrary.NAME, description = CsvFunctionLibrary.DESCRIPTION, libraryDocumentation = CsvFunctionLibrary.DOCUMENTATION)
public class CsvFunctionLibrary {

    public static final String NAME          = "csv";
    public static final String DESCRIPTION   = "CSV parsing and generation for authorization policies.";
    public static final String DOCUMENTATION = """
            # CSV Operations

            Parse CSV documents into SAPL data structures for authorization decisions based on
            tabular data. Convert SAPL arrays into CSV format for audit logs and reports.
            Process user lists, permission matrices, and configuration tables stored as CSV.

            ## Core Principles

            CSV parsing treats the first row as column headers. Each subsequent row becomes an
            object with properties named after the headers. All values are parsed as strings -
            type conversion must be done explicitly in policies. Names and fields are taken as
            written, spaces included. Empty lines are skipped and a leading byte order mark is
            removed. A record with fewer fields omits the missing names, a record with more
            fields than the header is an error. Written records end with CRLF. CSV generation takes an array
            of objects and uses the first object's keys as column headers. Empty arrays produce
            empty CSV output.

            ## Access Control Patterns

            Parse allowlists from CSV files to check if users or resources are permitted.
            Compare incoming requests against lists maintained in external systems.

            ```sapl
            policy "check_allowlist"
            permit action == "access_resource";
                var allowlistCsv = resource.config.allowedUsers;
                var allowlist = csv.csvToVal(allowlistCsv);
                var usernames = allowlist.map(entry -> entry.username);
                array.containsAny(usernames, [subject.username]);
            ```

            Parse permission matrices that define which roles can perform which actions on
            which resource types. Match the current request against the matrix.

            ```sapl
            policy "permission_matrix"
            permit
                var matrixCsv = environment.permissionMatrix;
                var matrix = csv.csvToVal(matrixCsv);
                var matchingEntry = matrix.filter(row ->
                    row.role == subject.role &&
                    row.action == action.name &&
                    row.resourceType == resource.type
                );
                !array.isEmpty(matchingEntry);
            ```

            Validate bulk operations by parsing uploaded CSV files and checking each row
            against authorization rules before processing.

            ```sapl
            policy "bulk_import"
            permit action == "import_users";
                var uploadedCsv = resource.fileContent;
                var users = csv.csvToVal(uploadedCsv);
                var invalidUsers = users.filter(user ->
                    !subject.allowedDomains.contains(user.domain)
                );
                array.isEmpty(invalidUsers);
            ```

            Generate audit logs as CSV for compliance reporting. Convert policy evaluation
            results into tabular format for analysis.

            ```sapl
            policy "audit_access"
            permit
            obligation
                {
                    "type": "audit",
                    "format": "csv",
                    "data": csv.valToCsv([{
                        "user": subject.username,
                        "action": action.name,
                        "resource": resource.id,
                        "timestamp": time.now()
                    }])
                }
            ```

            Parse department hierarchies or organizational structures from CSV to determine
            authorization scope based on reporting relationships.

            ```sapl
            policy "hierarchical_access"
            permit action == "view_employee_data";
                var orgStructure = csv.csvToVal(environment.organizationCsv);
                var subordinates = orgStructure.filter(row ->
                    row.managerId == subject.employeeId
                );
                var subordinateIds = subordinates.map(row -> row.employeeId);
                array.containsAny(subordinateIds, [resource.employeeId]);
            ```

            Parse configuration tables that map resource types to required permissions.
            Look up the required permissions for the requested resource type.

            ```sapl
            policy "resource_permissions"
            permit
                var configCsv = environment.resourcePermissionConfig;
                var config = csv.csvToVal(configCsv);
                var resourceConfig = config.filter(row ->
                    row.resourceType == resource.type
                )[0];
                var requiredPermissions = resourceConfig.permissions;
                array.containsAll(subject.permissions, [requiredPermissions]);
            ```

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - The input is limited to 1 MB.
            - Parsing is bounded to a maximum nesting depth of 500 and a maximum number length of 1000 characters.
            - Serialization output is limited to 10000000 characters.

            These limits apply because this input may originate from the authorization subscription or from policy information points, which are not vetted to the same degree as the policies and variables shipped with the PDP configuration.
            """;

    private static final String BYTE_ORDER_MARK = "\uFEFF";
    private static final String LINE_END        = "\r\n";

    private static final CsvMapper CSV_MAPPER = CsvMapper
            .builder(CsvFactory.builder().streamReadConstraints(TextParseLimits.STREAM_READ_CONSTRAINTS).build())
            .disable(CsvReadFeature.TRIM_HEADER_SPACES).build();

    static final String ERROR_ARRAY_ELEMENT_NOT_OBJECT   = "CSV array element at index %d is not an object.";
    static final String ERROR_ARRAY_MUST_CONTAIN_OBJECTS = "CSV array must contain objects.";
    static final String ERROR_CELL_MUST_BE_SCALAR        = "Failed to generate CSV: CSV fields must be texts, numbers, booleans or null.";
    static final String ERROR_DUPLICATE_HEADER_WRITTEN   = "Failed to generate CSV: Duplicate CSV header.";
    static final String ERROR_FAILED_TO_GENERATE_CSV     = "Failed to generate CSV: %s";
    static final String ERROR_FAILED_TO_PARSE_CSV        = "Failed to parse CSV: %s";

    /**
     * Parses a CSV document with headers into a SAPL array of objects.
     *
     * @param csv
     * CSV text with headers in first row
     *
     * @return Array of objects, one per data row, or an ErrorValue if parsing fails
     */
    @Function(docs = """
            ```csv.csvToVal(TEXT csv)```

            Parses a CSV document with headers into a SAPL array of objects. The first row is
            treated as column headers, and each subsequent row becomes an object with properties
            named after those headers. All values are parsed as strings. Duplicate headers are
            rejected.

            Input longer than 1 MB (1048576 characters) is rejected with an error, so a hostile
            attribute value cannot exhaust the evaluation thread.

            Parameters:
            - csv: CSV text with headers in first row

            Returns: Array of objects, one per data row

            Example - parse user allowlist:
            ```sapl
            policy "example"
            permit
                var csvText = "username,department\\nalice,engineering\\nbob,sales";
                var users = csv.csvToVal(csvText);
                var usernames = users.map(u -> u.username);
                array.containsAny(usernames, [subject.username]);
            ```
            """, schema = """
            {
              "type": "array"
            }""")
    public static Value csvToVal(TextValue csv) {
        if (TextParseLimits.exceedsMaxInput(csv.value())) {
            return Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS);
        }
        val schema = CsvSchema.emptySchema().withHeader();
        var text   = csv.value();
        if (text.startsWith(BYTE_ORDER_MARK)) {
            text = text.substring(1);
        }
        try (MappingIterator<Map<String, String>> iterator = CSV_MAPPER.readerFor(Map.class).with(schema)
                .readValues(text)) {
            val rows          = iterator.readAll();
            val resultBuilder = ArrayValue.builder();
            for (val row : rows) {
                if (isEmptyLine(row)) {
                    continue;
                }
                val objectBuilder = ObjectValue.builder();
                for (val entry : row.entrySet()) {
                    objectBuilder.put(entry.getKey(), Value.of(entry.getValue()));
                }
                resultBuilder.add(objectBuilder.build());
            }
            return resultBuilder.build();
        } catch (JacksonException exception) {
            return Value.error(ERROR_FAILED_TO_PARSE_CSV, exception.getOriginalMessage());
        }
    }

    // The parser reports an empty line as a record with one empty field.
    private static boolean isEmptyLine(Map<String, String> row) {
        return row.size() == 1 && row.values().iterator().next().isEmpty();
    }

    /**
     * Converts a SAPL array of objects into a CSV string with headers.
     *
     * @param array
     * Array of objects to convert
     *
     * @return CSV string with headers, or an ErrorValue if conversion fails
     */
    @Function(docs = """
            ```csv.valToCsv(ARRAY array)```

            Converts a SAPL array of objects into a CSV string with headers. The keys of the
            first object determine the column headers. Subsequent objects should have the same
            keys for consistent output. Returns an empty string for empty arrays. Cells must be text,
            numbers, booleans or null. If two distinct field names in any object become the same
            header after formula escaping, the entire export is rejected.

            To prevent CSV formula injection, a cell whose text begins with =, +, -, @, a tab,
            or a carriage return is prefixed with a single quote, so a spreadsheet that opens
            the output treats it as text rather than a formula.

            Parameters:
            - array: Array of objects to convert

            Returns: CSV string with headers

            Example - generate audit log:
            ```sapl
            policy "example"
            permit
            obligation
                {
                    "type": "audit",
                    "log": csv.valToCsv([{
                        "user": subject.username,
                        "action": action.name,
                        "resource": resource.id
                    }])
                }
            ```
            """, schema = """
            {
              "type": "string"
            }""")
    public static Value valToCsv(ArrayValue array) {
        if (array.isEmpty()) {
            return Value.EMPTY_TEXT;
        }

        val firstElement = array.getFirst();
        if (!(firstElement instanceof ObjectValue)) {
            return Value.error(ERROR_ARRAY_MUST_CONTAIN_OBJECTS);
        }

        for (int i = 0; i < array.size(); i++) {
            if (!(array.get(i) instanceof ObjectValue)) {
                return Value.error(ERROR_ARRAY_ELEMENT_NOT_OBJECT, i);
            }
        }

        if (!(sanitizeAgainstFormulaInjection(array) instanceof ArrayValue sanitized)) {
            return Value.error(ERROR_CELL_MUST_BE_SCALAR);
        }
        if (hasCollidingHeaders(array, sanitized)) {
            return Value.error(ERROR_DUPLICATE_HEADER_WRITTEN);
        }
        val schemaBuilder = CsvSchema.builder();
        for (val key : ((ObjectValue) sanitized.getFirst()).keySet()) {
            schemaBuilder.addColumn(key);
        }
        val schema = schemaBuilder.build().withHeader().withLineSeparator(LINE_END);

        try {
            val arrayNode = convertToJacksonArrayNode(sanitized);
            val csvText   = TextOutputLimits.write(writer -> CSV_MAPPER.writer(schema).writeValue(writer, arrayNode));
            return Value.of(csvText);
        } catch (JacksonException | IOException exception) {
            return Value.error(ERROR_FAILED_TO_GENERATE_CSV, TextOutputLimits.reason(exception));
        }
    }

    private static ArrayNode convertToJacksonArrayNode(ArrayValue array) {
        return (ArrayNode) ValueJsonMarshaller.toJsonNode(array);
    }

    /**
     * Neutralizes CSV formula injection. A cell whose text starts with a
     * formula trigger is prefixed with a single quote so a spreadsheet that
     * later opens the generated CSV treats it as text, not an expression. The
     * same neutralization is applied to object keys, since they become the
     * header-row cells of the generated CSV.
     */
    /**
     * Escapes formula prefixes in the field names and text cells of each row.
     *
     * @param array the rows to write
     * @return the escaped rows, or {@link Value#UNDEFINED} if a cell is not text,
     * a number, a boolean or null
     */
    private static Value sanitizeAgainstFormulaInjection(ArrayValue array) {
        val builder = ArrayValue.builder();
        for (int i = 0; i < array.size(); i++) {
            if (array.get(i) instanceof ObjectValue object) {
                val objectBuilder = ObjectValue.builder();
                for (val entry : object.entrySet()) {
                    if (!isScalarCell(entry.getValue())) {
                        return Value.UNDEFINED;
                    }
                    objectBuilder.put(escapeFormula(entry.getKey()), escapeFormulaCell(entry.getValue()));
                }
                builder.add(objectBuilder.build());
            } else {
                builder.add(array.get(i));
            }
        }
        return builder.build();
    }

    private static boolean isScalarCell(Value cell) {
        return cell instanceof TextValue || cell instanceof NumberValue || cell instanceof BooleanValue
                || cell instanceof NullValue;
    }

    private static boolean hasCollidingHeaders(ArrayValue original, ArrayValue sanitized) {
        for (int i = 0; i < original.size(); i++) {
            if (original.get(i) instanceof ObjectValue row && sanitized.get(i) instanceof ObjectValue escaped
                    && row.size() != escaped.size()) {
                return true;
            }
        }
        return false;
    }

    private static Value escapeFormulaCell(Value cell) {
        if (cell instanceof TextValue(String text)) {
            return Value.of(escapeFormula(text));
        }
        return cell;
    }

    private static String escapeFormula(String text) {
        if (startsWithFormulaCharacter(text)) {
            return "'" + text;
        }
        return text;
    }

    private static boolean startsWithFormulaCharacter(String text) {
        if (text.isEmpty()) {
            return false;
        }
        val first = text.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }
}
