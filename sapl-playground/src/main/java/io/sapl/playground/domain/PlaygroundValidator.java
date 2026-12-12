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
package io.sapl.playground.domain;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.vaadin.Issue;
import io.sapl.vaadin.IssueSeverity;
import lombok.val;
import org.springframework.stereotype.Service;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static io.sapl.api.model.ReservedIdentifiers.RESERVED_IDENTIFIERS;

/**
 * Service for validating JSON documents in the SAPL playground. Provides
 * validation for variables documents and
 * authorization subscriptions, ensuring they conform to required structure and
 * content rules.
 * <p>
 * This service validates JSON syntax and structure. It validates that variable
 * names conform to identifier rules and that authorization subscriptions
 * contain mandatory fields.
 */
@Service
public class PlaygroundValidator implements Serializable {
    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    static final String ERROR_INVALID_AUTHORIZATION_SUBSCRIPTION = "Invalid Authorization Subscription.";
    static final String ERROR_INVALID_VARIABLES_JSON             = "Invalid JSON. Last valid will be used.";
    static final String ERROR_INVALID_VARIABLE_NAMES             = "Invalid variable names found: %d error(s).";
    static final String ERROR_MISSING_MANDATORY_FIELDS           = "Missing mandatory fields: %s.";
    static final String ERROR_NOT_A_JSON_OBJECT                  = "Must be a JSON Object.";

    /*
     * Maximum length for variable names. Prevents excessively long identifiers.
     */
    private static final int MAX_VARIABLE_NAME_LENGTH = 100;

    /*
     * Pattern for valid variable names. Must start with letter or underscore,
     * followed by word characters.
     */
    private static final Pattern VALID_VARIABLE_NAME = Pattern.compile("[a-zA-Z_]\\w*");

    /*
     * Mandatory fields required in authorization subscriptions. All authorization
     * subscriptions must contain subject,
     * action, and resource.
     */
    private static final List<String> MANDATORY_SUBSCRIPTION_FIELDS = List.of("subject", "action", "resource");

    /**
     * Validates variables JSON document structure and variable names. Ensures the
     * document is a valid JSON object and
     * all field names conform to identifier rules (start with letter/underscore,
     * followed by word characters, max 100
     * characters length).
     *
     * @param jsonContent
     * the JSON string to validate
     *
     * @return validation result with status and descriptive message
     */
    public ValidationResult validateVariablesJson(String jsonContent) {
        val objectOrError = parseAndValidateJsonObject(jsonContent, ERROR_INVALID_VARIABLES_JSON);
        if (objectOrError.isInvalid()) {
            return objectOrError.error();
        }

        val invalidNames = countInvalidVariableNames(objectOrError.object());
        if (invalidNames > 0) {
            return ValidationResult.error(ERROR_INVALID_VARIABLE_NAMES.formatted(invalidNames));
        }

        return ValidationResult.success();
    }

    /**
     * Validates authorization subscription JSON document structure and mandatory
     * fields. Ensures the document is a
     * valid JSON object containing all required fields: subject, action, and
     * resource.
     *
     * @param jsonContent
     * the JSON string to validate
     *
     * @return validation result with status and descriptive message
     */
    public ValidationResult validateAuthorizationSubscription(String jsonContent) {
        val objectOrError = parseAndValidateJsonObject(jsonContent, ERROR_INVALID_AUTHORIZATION_SUBSCRIPTION);
        if (objectOrError.isInvalid()) {
            return objectOrError.error();
        }

        val missingFields = findMissingMandatoryFields(objectOrError.object());
        if (!missingFields.isEmpty()) {
            return ValidationResult.error(ERROR_MISSING_MANDATORY_FIELDS.formatted(String.join(", ", missingFields)));
        }

        return ValidationResult.success();
    }

    /**
     * Checks if any validation issues have ERROR severity. Filters through all
     * issues and returns true if at least one
     * error exists.
     *
     * @param issues
     * array of validation issues to check
     *
     * @return true if any issue has ERROR severity, false otherwise
     */
    public static boolean hasErrorSeverityIssues(Issue[] issues) {
        return Arrays.stream(issues).anyMatch(issue -> IssueSeverity.ERROR == issue.getSeverity());
    }

    /**
     * Counts the number of validation issues with ERROR severity. Filters and
     * counts all issues marked as errors.
     *
     * @param issues
     * array of validation issues to count
     *
     * @return count of issues with ERROR severity
     */
    public static long countErrorSeverityIssues(Issue[] issues) {
        return Arrays.stream(issues).filter(issue -> IssueSeverity.ERROR == issue.getSeverity()).count();
    }

    /**
     * Checks if a variable name is valid according to identifier rules. Valid names
     * must not be null or empty and must not exceed 100 characters. They must
     * start with a letter or underscore and contain only word characters
     * (letters, digits, underscores). A reserved identifier is no valid name.
     *
     * @param name
     * the variable name to validate
     *
     * @return true if the name is valid, false otherwise
     */
    public static boolean isValidVariableName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.length() > MAX_VARIABLE_NAME_LENGTH) {
            return false;
        }
        return VALID_VARIABLE_NAME.matcher(name).matches() && !RESERVED_IDENTIFIERS.contains(name);
    }

    /*
     * Parses JSON content and validates it is an object. Returns a wrapper
     * containing either the parsed node or an
     * error result.
     */
    private ObjectOrError parseAndValidateJsonObject(String jsonContent, String errorMessage) {
        if (jsonContent == null) {
            return new ObjectOrError(ValidationResult.error(errorMessage));
        }
        return switch (Value.ofJson(jsonContent)) {
        case ObjectValue object -> new ObjectOrError(object);
        case ErrorValue ignored -> new ObjectOrError(ValidationResult.error(errorMessage));
        default                 -> new ObjectOrError(ValidationResult.error(ERROR_NOT_A_JSON_OBJECT));
        };
    }

    /*
     * Counts invalid variable names in a JSON object. A name is invalid if it
     * exceeds maximum length or doesn't match
     * the pattern.
     */
    private int countInvalidVariableNames(ObjectValue object) {
        return (int) object.keySet().stream().filter(name -> !isValidVariableName(name)).count();
    }

    /*
     * Finds missing mandatory fields in an authorization subscription. Checks for
     * presence of subject, action, and
     * resource fields.
     */
    private List<String> findMissingMandatoryFields(ObjectValue object) {
        val missingFields = new ArrayList<String>();
        for (val mandatoryField : MANDATORY_SUBSCRIPTION_FIELDS) {
            if (!object.containsKey(mandatoryField)) {
                missingFields.add(mandatoryField);
            }
        }
        return missingFields;
    }

    /*
     * Wrapper holding either a parsed JSON node or a validation error. Allows
     * returning both success and error cases
     * from parsing.
     */
    private record ObjectOrError(ObjectValue object, ValidationResult error) {

        /*
         * Creates wrapper with successful parse result.
         */
        ObjectOrError(ObjectValue object) {
            this(object, null);
        }

        /*
         * Creates wrapper with error result.
         */
        ObjectOrError(ValidationResult error) {
            this(null, error);
        }

        /*
         * Checks if parsing was successful.
         */
        boolean isInvalid() {
            return error != null;
        }
    }
}
