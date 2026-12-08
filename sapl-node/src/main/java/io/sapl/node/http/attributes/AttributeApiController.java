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
package io.sapl.node.http.attributes;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.sapl.reactive.api.tenant.BlockingTenantResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.val;
import tools.jackson.databind.JsonNode;

/**
 * Serves the Attribute API over HTTP. Every request is a POST with a JSON
 * body, so that entities and arguments of any JSON type are sent as they are
 * and never encoded into a URL. The PDP id comes from the authenticated
 * caller.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(AttributeApiController.ROOT)
@Tag(name = "Attribute API", description = """
        Reads, writes, deletes, lists and counts the attribute values of the PDP id of the caller. \
        An address is an object with the attribute name, and the entity and the arguments if it has them. \
        An address without entity is an environment attribute.""")
public class AttributeApiController {

    /**
     * The type of the problem detail of a read whose address has no value. It
     * tells this {@code 404} apart from that of a node without the Attribute
     * API.
     */
    public static final String PROBLEM_TYPE_NO_VALUE = "https://sapl.io/problems/no-attribute-value";

    /** The path of the Attribute API. */
    static final String ROOT = "/api/attributes";

    private static final String NO_PDP_ID = "";

    private static final String DESC_HTTP_204         = "The change took effect.";
    private static final String DESC_HTTP_400         = "The request is invalid. The detail tells why.";
    private static final String DESC_HTTP_404         = "The address has no value. The type of the problem detail tells this apart from a node without the Attribute API.";
    private static final String DESC_HTTP_413         = "The body exceeds io.sapl.node.attribute-api.max-request-body-bytes, or the change is too large for the attribute repository to ever store.";
    private static final String DESC_HTTP_413_BODY    = "The body exceeds io.sapl.node.attribute-api.max-request-body-bytes.";
    private static final String DESC_HTTP_422         = "The database of the attribute repository refuses the change for its data. Sending it again does not help.";
    private static final String DESC_HTTP_503         = "The attribute repository is unavailable. Try again after the time in the Retry-After header.";
    private static final String DESC_PROBLEM          = "A problem detail of RFC 9457. Its detail tells why, its type is about:blank.";
    private static final String DESC_PROBLEM_NO_VALUE = "A problem detail of RFC 9457 with the type "
            + PROBLEM_TYPE_NO_VALUE + ".";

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
    @PostMapping("/read")
    @Operation(summary = "Read the value at an address.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_ADDRESS))), responses = {
            @ApiResponse(responseCode = "200", description = "The bare value.", content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(description = "Any JSON value."))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "404", description = DESC_HTTP_404, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM_NO_VALUE), schemaProperties = {
                    @SchemaProperty(name = "type", schema = @Schema(type = "string", format = "uri")),
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413_BODY, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })) })
    public ResponseEntity<JsonNode> read(@RequestBody String body) {
        return ResponseEntity.ok(service.read(currentPdpId(), body));
    }

    /**
     * Writes and deletes values in one transaction: all operations take
     * effect, or none.
     *
     * @param body the operations
     * @return {@code HTTP 204} once the operations took effect
     */
    @PostMapping("/write")
    @Operation(summary = "Write and delete values in one transaction. An operation without op writes. A ttl is in seconds.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_WRITE))), responses = {
            @ApiResponse(responseCode = "204", description = DESC_HTTP_204, content = @Content),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "422", description = DESC_HTTP_422, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })) })
    public ResponseEntity<Void> write(@RequestBody String body) {
        service.write(currentPdpId(), body);
        return ResponseEntity.noContent().build();
    }

    /**
     * Removes the values at addresses in one transaction. Removing where there
     * is no value is no error.
     *
     * @param body the addresses
     * @return {@code HTTP 204} once the values are removed
     */
    @PostMapping("/delete")
    @Operation(summary = "Delete the values at addresses in one transaction.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(EXAMPLE_DELETE))), responses = {
            @ApiResponse(responseCode = "204", description = DESC_HTTP_204, content = @Content),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "422", description = DESC_HTTP_422, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })) })
    public ResponseEntity<Void> delete(@RequestBody String body) {
        service.delete(currentPdpId(), body);
        return ResponseEntity.noContent().build();
    }

    /**
     * Lists one page of the values a filter selects. The repository decides
     * the order, which stays the same while the values do not change.
     *
     * @param body the filter, the limit and the offset, all optional
     * @return {@code HTTP 200} with the address and the value of each listed
     * attribute
     */
    @PostMapping("/list")
    @Operation(summary = "List one page of the values a filter selects. All conditions of a filter must hold. Without a body or a filter all values are listed.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false, content = @Content(examples = @ExampleObject(EXAMPLE_LIST))), responses = {
            @ApiResponse(responseCode = "200", description = "The listed attributes.", content = @Content(mediaType = APPLICATION_JSON_VALUE, array = @ArraySchema(schema = @Schema(type = "object", description = "The address and the value of an attribute.")), examples = @ExampleObject("""
                    [{"entity": "alice", "name": "user.role", "arguments": ["admin"], "value": true}]"""))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413_BODY, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })) })
    public ResponseEntity<List<JsonNode>> list(@RequestBody(required = false) String body) {
        return ResponseEntity.ok(service.list(currentPdpId(), body));
    }

    /**
     * Counts the values a filter selects.
     *
     * @param body the filter, optional
     * @return {@code HTTP 200} with the number of values
     */
    @PostMapping("/count")
    @Operation(summary = "Count the values a filter selects. Without a body or a filter all values are counted.", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false, content = @Content(examples = @ExampleObject("""
            {"filter": {"name": "user.role", "environment": true}}"""))), responses = {
            @ApiResponse(responseCode = "200", description = "The number of values.", content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(type = "integer", format = "int64"))),
            @ApiResponse(responseCode = "400", description = DESC_HTTP_400, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "413", description = DESC_HTTP_413_BODY, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })),
            @ApiResponse(responseCode = "503", description = DESC_HTTP_503, content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(type = "object", description = DESC_PROBLEM), schemaProperties = {
                    @SchemaProperty(name = "title", schema = @Schema(type = "string")),
                    @SchemaProperty(name = "status", schema = @Schema(type = "integer")),
                    @SchemaProperty(name = "detail", schema = @Schema(type = "string")) })) })
    public ResponseEntity<Long> count(@RequestBody(required = false) String body) {
        return ResponseEntity.ok(service.count(currentPdpId(), body));
    }

    private String currentPdpId() {
        val pdpId = tenantResolver.resolve();
        return pdpId != null ? pdpId : NO_PDP_ID;
    }
}
