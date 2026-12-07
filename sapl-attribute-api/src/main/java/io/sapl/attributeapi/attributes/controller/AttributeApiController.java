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
package io.sapl.attributeapi.attributes.controller;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.http.MediaType.TEXT_PLAIN_VALUE;

import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.sapl.attributeapi.attributes.service.AttributeApiService;
import io.sapl.attributeapi.attributes.service.AttributeApiService.Outcome;
import io.sapl.attributeapi.attributes.service.TransactionRefusedException;
import io.sapl.attributeapi.attributes.service.TransactionTooLargeException;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.val;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

/**
 * Serves the Attribute API over HTTP. Every request is a POST with a JSON
 * body, so that entities and arguments of any JSON type are sent as they are
 * and never encoded into a URL. The PDP id comes from the authenticated
 * caller.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/attributes")
@ConditionalOnProperty(name = "io.sapl.attribute-api.enabled", havingValue = "true")
@Tag(name = "Attribute API", description = """
        Reads, writes, deletes, lists and counts the attribute values of the PDP id of the caller. \
        An address is an object with the attribute name, and the entity and the arguments if it has them. \
        An address without entity is an environment attribute.""")
public class AttributeApiController {

    static final String ERROR_BODY_UNREADABLE = "The body of the request cannot be read.";
    static final String ERROR_UNEXPECTED      = "An unexpected error occurred.";
    static final String WARN_UNAVAILABLE      = "The attribute repository is unavailable: {}";

    /** How long a client should wait before it tries again after a 503. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    private static final String NO_PDP_ID = "";

    private static final String DESC_HTTP_202 = "The change is accepted and takes effect once the database can be reached.";
    private static final String DESC_HTTP_204 = "The change took effect.";
    private static final String DESC_HTTP_400 = "The request is invalid. The body tells why.";
    private static final String DESC_HTTP_413 = "The change is too large for the attribute repository to ever store.";
    private static final String DESC_HTTP_422 = "The database of the attribute repository refuses the change for its data. Sending it again does not help.";
    private static final String DESC_HTTP_503 = "The attribute repository is unavailable. Try again after the time in the Retry-After header.";

    private static final String EXAMPLE_ADDRESS = """
            {"entity": "alice", "name": "user.role", "arguments": ["admin"]}""";
    private static final String EXAMPLE_DELETE  = """
            {"addresses": [{"entity": "alice", "name": "user.role"}, {"name": "time.zone"}]}""";
    private static final String EXAMPLE_LIST    = """
            {"filter": {"library": "user", "entity": "alice", "arguments": {"0": "admin"}}, "limit": 100, "offset": 0}""";
    private static final String EXAMPLE_WRITE   = """
            {"operations": [{"entity": "alice", "name": "user.role", "value": "admin", "ttl": 3600},
                            {"op": "delete", "name": "time.zone"}]}""";

    private final AttributeApiService    service;
    private final BlockingTenantResolver tenantResolver;

    /**
     * Reads the value at an address.
     *
     * @param body the address
     * @return {@code HTTP 200} with the bare value, {@code HTTP 404} if the
     * address has none
     */
    @Operation(summary = "Read the value at an address.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_ADDRESS))), responses = {
            @ApiResponse(responseCode = "200", description = "The bare value.", content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(description = "Any JSON value."))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "404", description = "The address has no value.", content = @Content),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))) })
    @PostMapping("/read")
    public ResponseEntity<JsonNode> read(@RequestBody String body) {
        return ResponseEntity.ok(service.read(currentPdpId(), body));
    }

    /**
     * Writes and deletes values in one transaction: all operations take
     * effect, or none.
     *
     * @param body the operations
     * @return {@code HTTP 204} once the operations took effect, {@code HTTP 202}
     * if they are accepted and still wait for the database
     */
    @Operation(summary = "Write and delete values in one transaction. An operation without op writes. A ttl is in seconds.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_WRITE))), responses = {
            @ApiResponse(responseCode = "204", description = DESC_HTTP_204, content = @Content),
            @ApiResponse(responseCode = "202", description = DESC_HTTP_202, content = @Content),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "422", description = DESC_HTTP_422, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))) })
    @PostMapping("/write")
    public ResponseEntity<Void> write(@RequestBody String body) {
        return answer(service.write(currentPdpId(), body));
    }

    /**
     * Removes the values at addresses in one transaction. Removing where there
     * is no value is no error.
     *
     * @param body the addresses
     * @return {@code HTTP 204} once the values are removed, {@code HTTP 202}
     * if the removal is accepted and still waits for the database
     */
    @Operation(summary = "Delete the values at addresses in one transaction.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_DELETE))), responses = {
            @ApiResponse(responseCode = "204", description = DESC_HTTP_204, content = @Content),
            @ApiResponse(responseCode = "202", description = DESC_HTTP_202, content = @Content),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "422", description = DESC_HTTP_422, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))) })
    @PostMapping("/delete")
    public ResponseEntity<Void> delete(@RequestBody String body) {
        return answer(service.delete(currentPdpId(), body));
    }

    /**
     * Lists one page of the values a filter selects. The repository decides
     * the order, which stays the same while the values do not change.
     *
     * @param body the filter, the limit and the offset, all optional
     * @return {@code HTTP 200} with the address and the value of each listed
     * attribute
     */
    @Operation(summary = "List one page of the values a filter selects. All conditions of a filter must hold. Without a body or a filter all values are listed.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false, content = @Content(examples = @ExampleObject(EXAMPLE_LIST))), responses = {
            @ApiResponse(responseCode = "200", description = "The listed attributes.", content = @Content(mediaType = APPLICATION_JSON_VALUE, array = @ArraySchema(schema = @Schema(type = "object", description = "The address and the value of an attribute.")), examples = @ExampleObject("""
                    [{"entity": "alice", "name": "user.role", "arguments": ["admin"], "value": true}]"""))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))) })
    @PostMapping("/list")
    public ResponseEntity<List<JsonNode>> list(@RequestBody(required = false) String body) {
        return ResponseEntity.ok(service.list(currentPdpId(), body));
    }

    /**
     * Counts the values a filter selects.
     *
     * @param body the filter, optional
     * @return {@code HTTP 200} with the number of values
     */
    @Operation(summary = "Count the values a filter selects. Without a body or a filter all values are counted.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false, content = @Content(examples = @ExampleObject("""
            {"filter": {"name": "user.role", "environment": true}}"""))), responses = {
            @ApiResponse(responseCode = "200", description = "The number of values.", content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(type = "integer", format = "int64"))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))) })
    @PostMapping("/count")
    public ResponseEntity<Long> count(@RequestBody(required = false) String body) {
        return ResponseEntity.ok(service.count(currentPdpId(), body));
    }

    /**
     * @param e why the request is invalid
     * @return {@code HTTP 400} with the reason
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> handleInvalidArgument(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }

    /**
     * @param e the body is missing or cannot be read
     * @return {@code HTTP 400}
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<String> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(ERROR_BODY_UNREADABLE);
    }

    /**
     * @param e the address has no value
     * @return {@code HTTP 404}
     */
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Void> handleNotFound(NoSuchElementException e) {
        return ResponseEntity.notFound().build();
    }

    /**
     * @param e the database refuses the change for its data
     * @return {@code HTTP 422} with the reason
     */
    @ExceptionHandler(TransactionRefusedException.class)
    public ResponseEntity<String> handleRefused(TransactionRefusedException e) {
        return ResponseEntity.unprocessableContent().body(e.getMessage());
    }

    /**
     * @param e the change is too large to ever be stored
     * @return {@code HTTP 413} with the reason
     */
    @ExceptionHandler(TransactionTooLargeException.class)
    public ResponseEntity<String> handleTooLarge(TransactionTooLargeException e) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(e.getMessage());
    }

    /**
     * The attribute repository cannot read or does not accept a change now.
     * Its message names no internals.
     *
     * @param e why the repository is unavailable
     * @return {@code HTTP 503} with a {@code Retry-After} header, see <a href=
     * "https://datatracker.ietf.org/doc/html/rfc9110#name-503-service-unavailable">RFC
     * 9110, 503</a>
     */
    @ExceptionHandler(AttributeRepositoryUnavailableException.class)
    public ResponseEntity<String> handleBackendUnavailable(AttributeRepositoryUnavailableException e) {
        log.warn(WARN_UNAVAILABLE, e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.toSeconds())).body(e.getMessage());
    }

    /**
     * Any other failure. The answer names no internals.
     *
     * @param e the failure
     * @return {@code HTTP 500} with a generic message
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> handleUnexpected(Exception e) {
        log.error(ERROR_UNEXPECTED, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ERROR_UNEXPECTED);
    }

    private static ResponseEntity<Void> answer(Outcome outcome) {
        return switch (outcome) {
        case APPLIED -> ResponseEntity.noContent().build();
        case PENDING -> ResponseEntity.accepted().build();
        };
    }

    private String currentPdpId() {
        val pdpId = tenantResolver.resolve();
        return pdpId != null ? pdpId : NO_PDP_ID;
    }
}
