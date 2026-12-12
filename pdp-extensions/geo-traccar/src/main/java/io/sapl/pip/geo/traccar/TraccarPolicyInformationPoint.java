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
package io.sapl.pip.geo.traccar;

import io.sapl.api.shared.ValueKindNames;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.functions.geo.traccar.TraccarFunctionLibrary;
import lombok.RequiredArgsConstructor;
import lombok.val;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.LongFunction;

/**
 * Policy Information Point for integrating with Traccar GPS tracking servers.
 * Provides attribute finders for fetching device positions, geofences, and
 * server metadata from Traccar servers.
 */
@RequiredArgsConstructor
@PolicyInformationPoint(name = TraccarPolicyInformationPoint.NAME, description = TraccarPolicyInformationPoint.DESCRIPTION, pipDocumentation = TraccarPolicyInformationPoint.DOCUMENTATION)
public class TraccarPolicyInformationPoint {

    public static final String VARIABLE_TRACCAR = "traccar";
    public static final String NAME             = "traccar";
    public static final String DESCRIPTION      = "This policy information point can fetch device positions and geofences from a traccar server.";

    static final String ERROR_BAD_RESPONSE_EXPECTED_ARRAY     = "Bad response. Expected a non-empty array.";
    static final String ERROR_BASE_URL_WITHOUT_HOST           = "The baseUrl of a Traccar server must have a host.";
    static final String ERROR_BASE_URL_WITH_QUERY_OR_FRAGMENT = "The baseUrl of a Traccar server must not have a query or a fragment.";
    static final String ERROR_CREDENTIAL_NOT_TEXT             = "Traccar credentials must be text values.";
    static final String ERROR_INSECURE_SCHEME                 = "Traccar server '%s' baseUrl does not use https. Set 'allowInsecureTransport': true on that server entry to permit insecure transport.";
    static final String ERROR_INVALID_ENTITY_ID               = "The identifier of a device or geofence in Traccar must be a whole number greater than zero in decimal digits.";
    static final String ERROR_REQUIRED_FIELD_MISSING          = "Required field '%s' missing from traccar configuration.";
    static final String ERROR_SERVER_NOT_FOUND                = "No Traccar server named '%s' is configured in the variable traccar.";
    static final String ERROR_TRACCAR_CONFIG_NOT_OBJECT       = "The variable traccar must be an object, but was %s.";
    static final String ERROR_TRACCAR_CONFIG_UNDEFINED        = "Cannot connect to Traccar server. The variable traccar is undefined.";
    static final String ERROR_TRACCAR_CREDENTIALS_MISSING     = "No Traccar credentials found in pdpSecrets. Configure secrets.traccar.<serverName> (or flat secrets.traccar) with 'token' or 'username'/'password'.";
    static final String ERROR_UNEXPECTED_RESPONSE             = "Unexpected Traccar response. Expected a JSON object.";

    private static final String CONFIG_ALLOW_INSECURE_TRANSPORT = "allowInsecureTransport";
    private static final String CONFIG_DEFAULT_SERVER_NAME      = "defaultServerName";
    private static final String CONFIG_NAME                     = "name";
    private static final String CONFIG_SERVERS                  = "servers";
    private static final String DEFAULT_SERVER_NAME             = "default";
    private static final String HTTPS_SCHEME                    = "https";

    private static final String SECRETS_TRACCAR  = "traccar";
    private static final String SECRETS_TOKEN    = "token";
    private static final String SECRETS_USERNAME = "username";
    private static final String SECRETS_PASSWORD = "password";

    private static final String BASIC_PREFIX         = "Basic ";
    private static final String BEARER_PREFIX        = "Bearer ";
    private static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String MEDIATYPE_JSON       = "application/json";
    public static final String  DOCUMENTATION        = """
             This policy information point fetches device positions, geofences, and server
             metadata from operator-defined [Traccar](https://www.traccar.org/) GPS tracking
             servers.

             By integrating with the geographical function library (`geo`), this allows for
             policies that enforce geographical access control and geofencing. The library
             provides both Traccar-native data (positions, geofences in Traccar schema) and
             GeoJSON-converted data for use with the `geo` function library operators.

             ## Available Attributes

             Environment attributes (no left-hand operand):

             | Attribute | Description |
             |---|---|
             | `<traccar.server>` | Traccar server metadata |
             | `<traccar.devices>` | List of all devices |
             | `<traccar.geofences>` | List of all geofences |

             Left-hand operand attributes (entity ID on the left):

             | Attribute | Description |
             |---|---|
             | `deviceId.<traccar.device>` | Single device metadata |
             | `deviceId.<traccar.traccarPosition>` | Most recent position (Traccar schema) |
             | `deviceId.<traccar.position>` | Most recent position (GeoJSON) |
             | `geofenceId.<traccar.traccarGeofence>` | Single geofence metadata (Traccar schema) |
             | `geofenceId.<traccar.geofenceGeometry>` | Single geofence geometry (any GeoJSON geometry) |

             The identifier of a device or geofence is a whole number greater than zero in decimal
             digits, as Traccar assigns it. For any other text the attribute returns an error without
             asking the server.

             Every attribute has two variations:
             * Without parameter: uses the operator's default server from `traccar`.
             * With `serverName` parameter: selects the named operator server from `traccar`.

             A policy selects a server only by name. It can never supply a `baseUrl` or any
             connection object. The destination host, transport policy, and credentials are
             bound by the operator per server.

             ## Server Configuration

             The Traccar server configuration is a JSON object provided via the `traccar`
             environment variable in `pdp.json`. It holds an operator-defined dictionary of
             named servers and never contains credentials.

             Named servers:
             ```json
             {
               "variables": {
                 "traccar": {
                   "defaultServerName": "prod",
                   "servers": [
                     { "name": "prod", "baseUrl": "https://traccar.example.com" },
                     { "name": "lab",  "baseUrl": "http://localhost:8082", "allowInsecureTransport": true }
                   ]
                 }
               }
             }
             ```

             Per-server fields:
             * `name` (required): server identifier used for selection and secrets matching.
             * `baseUrl` (required): the base URL of that Traccar server.
             * `allowInsecureTransport` (optional, default `false`): when the `baseUrl` scheme is not
               `https`, the attribute returns an error unless this is `true` for that server.

             A single server, which is the implicit default server:
             ```json
             {
               "variables": {
                 "traccar": { "baseUrl": "https://traccar.example.com" }
               }
             }
             ```

             Refresh cadence is not a configuration field. Like every streaming attribute, the
             engine re-evaluates this attribute on its own schedule via the `pollIntervalMs`
             attribute option (see Functions and Attributes).

             ## Secrets Configuration

             Credentials are sourced exclusively from the `secrets` section in `pdp.json`. They
             are never read from `traccar` or any policy-visible source.

             The server `name` is the join key. For a server named `prod`, the PDP looks up
             `secrets.traccar.prod`. A flat `secrets.traccar` (no per-server nesting) holds the
             credentials of the default server.

             Two authentication methods are supported per server:

             **API token authentication (recommended for Traccar 6.x):**
             The token is sent in an `Authorization: Bearer ...` header with every API request.
             ```json
             { "secrets": { "traccar": { "prod": { "token": "YOUR_API_TOKEN" } } } }
             ```

             **Basic authentication with email and password:**
             An `Authorization: Basic ...` header is added to every API request.
             ```json
             { "secrets": { "traccar": { "prod": { "username": "email@address.org", "password": "password" } } } }
             ```

             Per-server credential resolution:
             1. If `secrets.traccar.<name>.token` is present, use token authentication.
             2. Otherwise, if `secrets.traccar.<name>.username` is present, use basic authentication.
             3. If the server has no entry of its own and is the default server, fall back to flat `secrets.traccar`.
             4. If neither is present, the attribute returns an error.

             If both `token` and `username`/`password` are present, token authentication takes
             precedence.

             ## Attribute Invocation and Resolution

             **Without parameter** (uses the default server from `traccar`):
             ```sapl
             policy "check_server"
             permit
               <traccar.server>.version == "6.7";
             ```

             **With server name** (selects a named operator server):
             ```sapl
             policy "check_position"
             permit
               subject.device.<traccar.position("lab")[{pollIntervalMs: 250}]>;
             ```
             Resolution: looks up the `lab` server in `traccar.servers`, reads credentials
             from `secrets.traccar.lab`, makes the API call. The `[{pollIntervalMs: 250}]`
             attribute option sets how often the engine re-evaluates the attribute and is optional.

             ## Complete pdp.json Example

             ```json
             {
               "variables": {
                 "traccar": {
                   "defaultServerName": "prod",
                   "servers": [
                     { "name": "prod", "baseUrl": "https://traccar.example.com" }
                   ]
                 }
               },
               "secrets": {
                 "traccar": { "prod": { "token": "YOUR_API_TOKEN" } }
               }
             }
             ```

             With this configuration:
             * `<traccar.devices>` fetches devices from `traccar.example.com` using the `prod` token.
             * `"42".<traccar.position>` fetches the position of device 42 from the same server.
             * `"42".<traccar.position("prod")>` selects the `prod` server explicitly.

             ## Geofencing Example

             ```sapl
             policy "geofence_check"
             permit
               var position = subject.device.<traccar.position>;
               var fence    = subject.geofence.<traccar.geofenceGeometry>;
               geo.covers(fence, position);
             ```

             `geo.covers` counts a position on the edge of the fence as inside.

             ## Valid and Outdated Positions

             Traccar reports the last known position of a device, whatever its age. In a position in
             the form of Traccar, `valid` is `false` if the device had no valid fix, and `outdated` is
             `true` if the device sent no new position and the coordinates are those of an earlier one.
             `fixTime` is the time of the fix, for a limit of the age. The GeoJSON of `<traccar.position>` does not have these
             fields. A policy that depends on where a device is now checks them:

             ```sapl
             policy "geofence_check_of_a_current_position"
             permit
               var position = subject.device.<traccar.traccarPosition>;
               position.valid;
               !position.outdated;
               var fence = subject.geofence.<traccar.geofenceGeometry>;
               geo.covers(fence, traccar.traccarPositionToGeoJSON(position));
             ```

             A geofence that is a circle in Traccar is a polygon whose corners are on the
             circle. A geofence that is a line stays a line. Positions near it are tested with
             `geo.isWithinGeodesicDistance` and `traccar.traccarGeofenceDistance`.
            """;

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private final BlockingWebClient webClient;

    @EnvironmentAttribute(schema = TraccarSchemata.SERVER_SCHEMA, docs = """
            ```<traccar.server>``` is an environment attribute that retrieves server metadata from the
            [Traccar server endpoint](https://www.traccar.org/api-reference/#tag/Server/paths/~1server/get).
            It uses the value of the environment variable `traccar` to connect to the server.

            **Example:**

            ```
            <traccar.server>
            ```

            This may return a value like:

            ```json
            {
              "id": 0,
              "registration": true,
              "readonly": true,
              "deviceReadonly": true,
              "limitCommands": true,
              "map": "string",
              "bingKey": "string",
              "mapUrl": "string",
              "poiLayer": "string",
              "latitude": 0,
              "longitude": 0,
              "zoom": 0,
              "version": "string",
              "forceSettings": true,
              "coordinateFormat": "string",
              "openIdEnabled": true,
              "openIdForce": true,
              "attributes": {}
            }
            ```
            """)
    public Stream<Value> server(AttributeAccessContext ctx) {
        return withCtx(ctx, this::server);
    }

    @EnvironmentAttribute(schema = TraccarSchemata.SERVER_SCHEMA, docs = """
            ```<traccar.server(serverName)>``` is an environment attribute that retrieves server metadata from the
            [Traccar server endpoint](https://www.traccar.org/api-reference/#tag/Server/paths/~1server/get).
            It selects the named operator server from the `traccar` environment variable.

             **Parameters:**

            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            <traccar.server("prod")>
            ```

            This attribute may return a value like:

            ```json
            {
              "id": 0,
              "registration": true,
              "readonly": true,
              "deviceReadonly": true,
              "limitCommands": true,
              "map": "string",
              "bingKey": "string",
              "mapUrl": "string",
              "poiLayer": "string",
              "latitude": 0,
              "longitude": 0,
              "zoom": 0,
              "version": "string",
              "forceSettings": true,
              "coordinateFormat": "string",
              "openIdEnabled": true,
              "openIdForce": true,
              "attributes": {}
            }
            ```
            """)
    public Stream<Value> server(AttributeAccessContext ctx, TextValue serverName) {
        return withCtx(ctx, serverName, this::server);
    }

    private Stream<Value> server(ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return get("/api/server", traccarConfig, traccarSecrets);
    }

    @EnvironmentAttribute(schema = TraccarSchemata.DEVICES_SCHEMA, docs = """
            ```<traccar.devices>``` is an environment attribute that retrieves a list of devices from the
            [Traccar server endpoint](https://www.traccar.org/api-reference/#tag/Devices/paths/~1devices/get).
            It uses the value of the environment variable `traccar` to connect to the server.

             **Example:**

            ```
            <traccar.devices>
            ```

            This attribute may return a value like:
            ```json
            [
              {
                "id": 0,
                "name": "string",
                "uniqueId": "string",
                "status": "string",
                "disabled": true,
                "lastUpdate": "2019-08-24T14:15:22Z",
                "positionId": 0,
                "groupId": 0,
                "phone": "string",
                "model": "string",
                "contact": "string",
                "category": "string",
                "attributes": {}
              }
            ]
            ```
            """)
    public Stream<Value> devices(AttributeAccessContext ctx) {
        return withCtx(ctx, this::devices);
    }

    @EnvironmentAttribute(schema = TraccarSchemata.DEVICES_SCHEMA, docs = """
            ```<traccar.devices(serverName)>``` is an environment attribute that retrieves a list of devices from the
            [Traccar server endpoint](https://www.traccar.org/api-reference/#tag/Devices/paths/~1devices/get).
            It selects the named operator server from the `traccar` environment variable.

            **Parameters:**

             - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            <traccar.devices("prod")>
            ```

            This attribute may return a value like:
            ```json
            [
              {
                "id": 0,
                "name": "string",
                "uniqueId": "string",
                "status": "string",
                "disabled": true,
                "lastUpdate": "2019-08-24T14:15:22Z",
                "positionId": 0,
                "groupId": 0,
                "phone": "string",
                "model": "string",
                "contact": "string",
                "category": "string",
                "attributes": {}
              }
            ]
            ```
            """)
    public Stream<Value> devices(AttributeAccessContext ctx, TextValue serverName) {
        return withCtx(ctx, serverName, this::devices);
    }

    private Stream<Value> devices(ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return get("/api/devices", traccarConfig, traccarSecrets);
    }

    @Attribute(schema = TraccarSchemata.DEVICE_SCHEMA, docs = """
            ```deviceEntityId.<traccar.device>``` is an attribute that fetches detailed metadata for a specific device from
            the Traccar server.
            The device is identified using the `deviceEntityId` parameter, which is the identifier of the device in Traccar,
            not the device's `uniqueId` in the database.
            This method uses the environment variable `traccar` to retrieve the server connection configuration.

             **Parameters:**
             - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.

            **Example:**

            ```
            "12345".<traccar.device>
            ```

            This may return a value like:
            ```json
            {
                "id": 0,
                "name": "string",
                "uniqueId": "string",
                "status": "string",
                "disabled": true,
                "lastUpdate": "2019-08-24T14:15:22Z",
                "positionId": 0,
                "groupId": 0,
                "phone": "string",
                "model": "string",
                "contact": "string",
                "category": "string",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> device(TextValue deviceEntityId, AttributeAccessContext ctx) {
        return withIdentifier(deviceEntityId,
                deviceId -> withCtx(ctx, (config, secrets) -> device(deviceId, config, secrets)));
    }

    @Attribute(schema = TraccarSchemata.DEVICE_SCHEMA, docs = """
            ```deviceEntityId.<traccar.device(serverName)>``` is an attribute that fetches detailed metadata for a specific device from
            the Traccar server.
            The device is identified using the `deviceEntityId` parameter, which is the identifier of the device in Traccar,
            not the device's `uniqueId` in the database.
            It selects the named operator server from the `traccar` environment variable.

             **Parameters:**
             - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.
             - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            "12345".<traccar.device("prod")>
            ```

            This may return a value like:
            ```json
            {
                "id": 0,
                "name": "string",
                "uniqueId": "string",
                "status": "string",
                "disabled": true,
                "lastUpdate": "2019-08-24T14:15:22Z",
                "positionId": 0,
                "groupId": 0,
                "phone": "string",
                "model": "string",
                "contact": "string",
                "category": "string",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> device(TextValue deviceEntityId, AttributeAccessContext ctx, TextValue serverName) {
        return withIdentifier(deviceEntityId,
                deviceId -> withCtx(ctx, serverName, (config, secrets) -> device(deviceId, config, secrets)));
    }

    private Stream<Value> device(long deviceId, ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return get("/api/devices/%s".formatted(deviceId), traccarConfig, traccarSecrets);
    }

    @EnvironmentAttribute(schema = TraccarSchemata.GEOFENCES_SCHEMA, docs = """
            ```<traccar.geofences>``` is an environment attribute that retrieves a list of all geofences from the Traccar server.
            It uses the value of the environment variable `traccar` to connect to the server.

            **Example:**

            ```
            <traccar.geofences>
            ```

            This may return a value like:
            ```json
            [
                {
                    "id": 0,
                    "name": "string",
                    "description": "string",
                    "area": "string",
                    "attributes": {}
                }
            ]
            ```
            """)
    public Stream<Value> geofences(AttributeAccessContext ctx) {
        return withCtx(ctx, this::geofences);
    }

    @EnvironmentAttribute(schema = TraccarSchemata.GEOFENCES_SCHEMA, docs = """
            ```<traccar.geofences(serverName)>``` is an environment attribute that retrieves a list of all geofences from
            the Traccar server. It selects the named operator server from the `traccar` environment variable.

            **Parameters:**

            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            <traccar.geofences("prod")>
            ```

            This may return a value like:
            ```json
            [
                {
                    "id": 0,
                    "name": "string",
                    "description": "string",
                    "area": "string",
                    "attributes": {}
                }
            ]
            ```
            """)
    public Stream<Value> geofences(AttributeAccessContext ctx, TextValue serverName) {
        return withCtx(ctx, serverName, this::geofences);
    }

    private Stream<Value> geofences(ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return get("/api/geofences", traccarConfig, traccarSecrets);
    }

    @Attribute(schema = TraccarSchemata.GEOFENCE_SCHEMA, docs = """
            ```geofenceEntityId.<traccar.traccarGeofence>``` is an attribute that retrieves metadata for a specific geofence from
            the Traccar server using the provided geofence identifier. This method uses the environment variable
            `traccar` to retrieve the server connection configuration.

            **Parameters:**
            - `geofenceEntityId` *(Text)*: The identifier of the geofence in the Traccar system.

            **Example:**

            ```
            "12345".<traccar.traccarGeofence>
            ```

            This may return a value like:
            ```json
            {
                "id": 12345,
                "name": "Geofence A",
                "area": "Polygon",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> traccarGeofence(TextValue geofenceEntityId, AttributeAccessContext ctx) {
        return withIdentifier(geofenceEntityId,
                geofenceId -> withCtx(ctx, (config, secrets) -> traccarGeofence(geofenceId, config, secrets)));
    }

    @Attribute(schema = TraccarSchemata.GEOFENCE_SCHEMA, docs = """
            ```geofenceEntityId.<traccar.traccarGeofence(serverName)>``` is an attribute that retrieves metadata for a specific
            geofence from the Traccar server using the provided geofence identifier.
            It selects the named operator server from the `traccar` environment variable.

            **Parameters:**
            - `geofenceEntityId` *(Text)*: The identifier of the geofence in the Traccar system.
            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            "12345".<traccar.traccarGeofence("prod")>
            ```

            This may return a value like:
            ```json
            {
                "id": 12345,
                "name": "Geofence A",
                "area": "Polygon",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> traccarGeofence(TextValue geofenceEntityId, AttributeAccessContext ctx, TextValue serverName) {
        return withIdentifier(geofenceEntityId, geofenceId -> withCtx(ctx, serverName,
                (config, secrets) -> traccarGeofence(geofenceId, config, secrets)));
    }

    private Stream<Value> traccarGeofence(long geofenceId, ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return get("/api/geofences/%s".formatted(geofenceId), traccarConfig, traccarSecrets);
    }

    @Attribute(schema = TraccarSchemata.GEOFENCE_GEOMETRY_SCHEMA, docs = """
            ```geofenceEntityId.<traccar.geofenceGeometry>``` is an attribute that converts geofence metadata into GeoJSON format
            for geometric representation. A circle becomes a polygon, a line stays a line, and any other area keeps its kind of geometry. This method uses the environment variable `traccar` to retrieve the
            server connection configuration.

            **Parameters:**
            - `geofenceEntityId` *(Text)*: The identifier of the geofence in the Traccar system.

            **Example:**

            ```
            "12345".<traccar.geofenceGeometry>
            ```

            This may return a value like:
            ```json
            {
                "type": "Polygon",
                "coordinates": [
                    [
                        [102.0, 2.0],
                        [103.0, 2.0],
                        [103.0, 3.0],
                        [102.0, 3.0],
                        [102.0, 2.0]
                    ]
                ]
            }
            ```
            """)
    public Stream<Value> geofenceGeometry(TextValue geofenceEntityId, AttributeAccessContext ctx) {
        return geofenceGeometry(traccarGeofence(geofenceEntityId, ctx));
    }

    @Attribute(schema = TraccarSchemata.GEOFENCE_GEOMETRY_SCHEMA, docs = """
            ```geofenceEntityId.<traccar.geofenceGeometry(serverName)>``` is an attribute that converts geofence metadata into
            GeoJSON format for geometric representation. A circle becomes a polygon, a line stays a line, and any other area keeps its kind of geometry.
            It selects the named operator server from the `traccar` environment variable.

            **Parameters:**

            - `geofenceEntityId` *(Text)*: The identifier of the geofence in the Traccar system.
            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            "12345".<traccar.geofenceGeometry("prod")>
            ```

            This may return a value like:
            ```json
            {
                "type": "Polygon",
                "coordinates": [
                    [
                        [102.0, 2.0],
                        [103.0, 2.0],
                        [103.0, 3.0],
                        [102.0, 3.0],
                        [102.0, 2.0]
                    ]
                ]
            }
            ```
            """)
    public Stream<Value> geofenceGeometry(TextValue geofenceEntityId, AttributeAccessContext ctx,
            TextValue serverName) {
        return geofenceGeometry(traccarGeofence(geofenceEntityId, ctx, serverName));
    }

    private static Stream<Value> geofenceGeometry(Stream<Value> traccarGeofence) {
        return Streams.distinctUntilChanged(Streams.map(traccarGeofence,
                value -> toGeoJsonOrError(value, TraccarFunctionLibrary::traccarGeofenceToGeoJson)));
    }

    @Attribute(schema = TraccarSchemata.POSITION_SCHEMA, docs = """
            ```deviceEntityId.<traccar.traccarPosition>``` is an attribute that retrieves the most recent position of a specific
            device from the Traccar server. This method uses the environment variable `traccar` to retrieve the
            server connection configuration.

            **Parameters:**
            - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.

            **Example:**

            ```
            "12345".<traccar.traccarPosition>
            ```

            This may return a value like:
            ```json
            {
                "id": 0,
                "protocol": "string",
                "deviceId": 12345,
                "serverTime": "2019-08-24T14:15:22Z",
                "deviceTime": "2019-08-24T14:15:22Z",
                "fixTime": "2019-08-24T14:15:22Z",
                "valid": true,
                "latitude": 0,
                "longitude": 0,
                "altitude": 0,
                "speed": 0,
                "course": 0,
                "address": "string",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> traccarPosition(TextValue deviceEntityId, AttributeAccessContext ctx) {
        return withIdentifier(deviceEntityId,
                deviceId -> withCtx(ctx, (config, secrets) -> traccarPosition(deviceId, config, secrets)));
    }

    @Attribute(schema = TraccarSchemata.POSITION_SCHEMA, docs = """
            ```deviceEntityId.<traccar.traccarPosition(serverName)>``` is an attribute that retrieves the most recent position of
            a specific device from the Traccar server.
            It selects the named operator server from the `traccar` environment variable.

            **Parameters:**

            - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.
            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            "12345".<traccar.traccarPosition("prod")>
            ```

            This may return a value like:
            ```json
            {
                "id": 0,
                "protocol": "string",
                "deviceId": 12345,
                "serverTime": "2019-08-24T14:15:22Z",
                "deviceTime": "2019-08-24T14:15:22Z",
                "fixTime": "2019-08-24T14:15:22Z",
                "valid": true,
                "latitude": 0,
                "longitude": 0,
                "altitude": 0,
                "speed": 0,
                "course": 0,
                "address": "string",
                "attributes": {}
            }
            ```
            """)
    public Stream<Value> traccarPosition(TextValue deviceEntityId, AttributeAccessContext ctx, TextValue serverName) {
        return withIdentifier(deviceEntityId,
                deviceId -> withCtx(ctx, serverName, (config, secrets) -> traccarPosition(deviceId, config, secrets)));
    }

    private Stream<Value> traccarPosition(long deviceId, ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        val settingsOrError = requestSettingsFromTraccarConfig("/api/positions", traccarConfig, traccarSecrets,
                Map.of("deviceId", JSON.stringNode(Long.toString(deviceId))));
        if (settingsOrError instanceof ErrorValue) {
            return Streams.just(settingsOrError);
        }
        return Streams.distinctUntilChanged(Streams.map(webClient.httpRequest("GET", (ObjectValue) settingsOrError),
                TraccarPolicyInformationPoint::takeFirstElementFromArray));
    }

    private static Value takeFirstElementFromArray(Value maybeArray) {
        if (maybeArray instanceof ErrorValue) {
            return maybeArray;
        }
        if (!(maybeArray instanceof ArrayValue array) || array.isEmpty()) {
            return Value.error(ERROR_BAD_RESPONSE_EXPECTED_ARRAY);
        }
        return array.getFirst();
    }

    @Attribute(schema = TraccarSchemata.POINT_SCHEMA, docs = """
            ```deviceEntityId.<traccar.position>``` is an attribute that converts the most recent position of a specific device
            from the Traccar server into GeoJSON format. This method uses the environment variable `traccar`
            to retrieve the server connection configuration.

            **Parameters:**
            - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.

            **Example:**

            ```
            "12345".<traccar.position>
            ```

            This may return a value like:
            ```json
            {
                "type": "Point",
                "coordinates": [102.0, 0.5]
            }
            ```
            """)
    public Stream<Value> position(TextValue deviceEntityId, AttributeAccessContext ctx) {
        return position(traccarPosition(deviceEntityId, ctx));
    }

    @Attribute(schema = TraccarSchemata.POINT_SCHEMA, docs = """
            ```deviceEntityId.<traccar.position(serverName)>``` is an attribute that converts the most recent position of a
            specific device from the Traccar server into GeoJSON format.
            It selects the named operator server from the `traccar` environment variable.

            **Parameters:**
            - `deviceEntityId` *(Text)*: The identifier of the device in the Traccar system.
            - `serverName` *(Text)*: The name of the operator-configured Traccar server.

            **Example:**

            ```
            "12345".<traccar.position("prod")>
            ```

            This may return a value like:
            ```json
            {
                "type": "Point",
                "coordinates": [102.0, 0.5]
            }
            ```
            """)
    public Stream<Value> position(TextValue deviceEntityId, AttributeAccessContext ctx, TextValue serverName) {
        return position(traccarPosition(deviceEntityId, ctx, serverName));
    }

    private static Stream<Value> position(Stream<Value> traccarPosition) {
        return Streams.distinctUntilChanged(Streams.map(traccarPosition,
                value -> toGeoJsonOrError(value, TraccarFunctionLibrary::traccarPositionToGeoJSON)));
    }

    private static Stream<Value> withIdentifier(TextValue entityId, LongFunction<Stream<Value>> attributeOfIdentifier) {
        val identifier = identifierOf(entityId.value());
        if (identifier.isEmpty()) {
            return Streams.just(Value.error(ERROR_INVALID_ENTITY_ID));
        }
        return attributeOfIdentifier.apply(identifier.getAsLong());
    }

    /**
     * Reads the identifier Traccar assigns to a device or a geofence: a whole
     * number greater than zero in decimal digits.
     * <p>
     * Traccar answers the request for the position of the device 0 or -1, and
     * the request for the device, the geofence or the position of no identifier
     * at all, with those of every device and geofence the user of the
     * credentials may see. So an entity is sent only as the number it is, which
     * also keeps it from being read as anything else of a URL.
     *
     * @param entityId the entity of an attribute
     * @return the identifier, or empty when the entity is none
     */
    private static OptionalLong identifierOf(String entityId) {
        var identifier = 0L;
        for (var i = 0; i < entityId.length(); i++) {
            val digit = entityId.charAt(i) - '0';
            if (digit < 0 || digit > 9 || identifier > (Long.MAX_VALUE - digit) / 10) {
                return OptionalLong.empty();
            }
            identifier = identifier * 10 + digit;
        }
        return identifier > 0 ? OptionalLong.of(identifier) : OptionalLong.empty();
    }

    private Stream<Value> get(String path, ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        val settingsOrError = requestSettingsFromTraccarConfig(path, traccarConfig, traccarSecrets);
        if (settingsOrError instanceof ErrorValue) {
            return Streams.just(settingsOrError);
        }
        return Streams.distinctUntilChanged(webClient.httpRequest("GET", (ObjectValue) settingsOrError));
    }

    private Value requestSettingsFromTraccarConfig(String path, ObjectValue traccarConfig, ObjectValue traccarSecrets) {
        return requestSettingsFromTraccarConfig(path, traccarConfig, traccarSecrets, Map.of());
    }

    private Value requestSettingsFromTraccarConfig(String path, ObjectValue traccarConfig, ObjectValue traccarSecrets,
            Map<String, JsonNode> queryParameters) {
        val baseUrl = getRequiredProperty(BlockingWebClient.BASE_URL, traccarConfig);
        if (baseUrl instanceof ErrorValue) {
            return baseUrl;
        }

        val schemeGate = enforceTransportSecurity(baseUrl, traccarConfig);
        if (schemeGate instanceof ErrorValue) {
            return schemeGate;
        }

        val authorizationOrError = createAuthorizationHeader(traccarSecrets);
        if (authorizationOrError instanceof ErrorValue) {
            return authorizationOrError;
        }

        val requestBaseUrlOrError = requestBaseUrl(baseUrl, path);
        if (requestBaseUrlOrError instanceof ErrorValue) {
            return requestBaseUrlOrError;
        }

        val headers = JSON.objectNode();
        headers.set(HEADER_AUTHORIZATION, toJsonNode(authorizationOrError));

        val requestSettings = JSON.objectNode();
        requestSettings.set(BlockingWebClient.BASE_URL, toJsonNode(requestBaseUrlOrError));
        requestSettings.set(BlockingWebClient.ACCEPT_MEDIATYPE, JSON.stringNode(MEDIATYPE_JSON));
        requestSettings.set(BlockingWebClient.HEADERS, headers);
        requestSettings.set(BlockingWebClient.PATH, JSON.stringNode(path));
        if (!queryParameters.isEmpty()) {
            requestSettings.set(BlockingWebClient.URL_PARAMS, JSON.objectNode().setAll(queryParameters));
        }

        return ValueJsonMarshaller.fromJsonNode(requestSettings);
    }

    /**
     * Resolves the credentials of a server in the secrets of the PDP: the entry
     * of its name, or for the default server alone the credentials that stand
     * under no name.
     * <p>
     * A policy chooses the server. Credentials without a name that went to any
     * server without an entry of its own would go to a server of the choice of
     * a policy.
     *
     * @param serverConfig the entry of the server
     * @param isDefaultServer whether the server is the one an attribute without
     * a server name asks
     * @param pdpSecrets the secrets of the PDP
     * @return the credentials of the server, or an empty object when it has
     * none
     */
    private static ObjectValue resolveTraccarSecrets(ObjectValue serverConfig, boolean isDefaultServer,
            ObjectValue pdpSecrets) {
        if (pdpSecrets == null || pdpSecrets.isEmpty()) {
            return Value.EMPTY_OBJECT;
        }
        if (!(pdpSecrets.get(SECRETS_TRACCAR) instanceof ObjectValue traccarSecrets)) {
            return Value.EMPTY_OBJECT;
        }
        if (serverConfig.get(CONFIG_NAME) instanceof TextValue(var serverName)
                && traccarSecrets.get(serverName) instanceof ObjectValue perServerSecrets) {
            return perServerSecrets;
        }
        if (isDefaultServer
                && (traccarSecrets.containsKey(SECRETS_TOKEN) || traccarSecrets.containsKey(SECRETS_USERNAME))) {
            return traccarSecrets;
        }
        return Value.EMPTY_OBJECT;
    }

    // A secret is sent in the header alone, never in the URL, which servers and
    // proxies log and which a message of the client may name.
    private static Value createAuthorizationHeader(ObjectValue traccarSecrets) {
        if (traccarSecrets.get(SECRETS_TOKEN) instanceof TextValue(var token)) {
            return Value.of(BEARER_PREFIX + token);
        }
        if (traccarSecrets.containsKey(SECRETS_USERNAME)) {
            return createBasicAuthHeader(traccarSecrets);
        }
        return Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING);
    }

    /**
     * Determines the base URL that the path of a request follows: the base URL
     * of the server without one trailing slash, so that the slash the path
     * starts with is the only one between them.
     * <p>
     * The base URL has to be the URL of the server by itself. Its host must not
     * come from the path, and it has neither a query nor a fragment, which the
     * path would end up in. The client refuses a base URL that is no text and a
     * URL without a host.
     *
     * @param baseUrl the base URL of the server as it is configured
     * @param path the path of the request
     * @return the base URL for the client, or an error
     */
    private static Value requestBaseUrl(Value baseUrl, String path) {
        if (!(baseUrl instanceof TextValue(var configured))) {
            return baseUrl;
        }
        val hasHostOfItsOwn = namesHost(configured);
        if (hasHostOfItsOwn && (configured.contains("?") || configured.contains("#"))) {
            return Value.error(ERROR_BASE_URL_WITH_QUERY_OR_FRAGMENT);
        }
        val withoutTrailingSlash = configured.endsWith("/") ? configured.substring(0, configured.length() - 1)
                : configured;
        if (!hasHostOfItsOwn && namesHost(withoutTrailingSlash + path)) {
            return Value.error(ERROR_BASE_URL_WITHOUT_HOST);
        }
        return Value.of(withoutTrailingSlash);
    }

    private static boolean namesHost(String url) {
        try {
            return URI.create(url).getHost() != null;
        } catch (IllegalArgumentException e) {
            // What is no URI names no host. The message of the failure repeats
            // the URL, so it is not kept.
            return false;
        }
    }

    private static Value enforceTransportSecurity(Value baseUrl, ObjectValue serverConfig) {
        // Fail closed: only a secure-scheme text baseUrl passes without the opt-in.
        if (baseUrl instanceof TextValue(var baseUrlText) && isSecureScheme(baseUrlText)) {
            return Value.UNDEFINED;
        }
        if (serverConfig.get(CONFIG_ALLOW_INSECURE_TRANSPORT) instanceof BooleanValue(var allow) && allow) {
            return Value.UNDEFINED;
        }
        val serverName = serverConfig.get(CONFIG_NAME) instanceof TextValue(var name) ? name : DEFAULT_SERVER_NAME;
        return Value.error(ERROR_INSECURE_SCHEME.formatted(serverName));
    }

    // A baseUrl that names https and is no URL of a server is refused as the
    // malformed URL it is, not as one of an insecure transport.
    private static boolean isSecureScheme(String uri) {
        val schemeEnd = uri.indexOf(':');
        return schemeEnd >= 0 && HTTPS_SCHEME.equalsIgnoreCase(uri.substring(0, schemeEnd));
    }

    /**
     * Creates a Basic Authentication header value from the traccar secrets.
     *
     * @param traccarSecrets the traccar secrets containing username and password
     * @return the Base64-encoded Basic Auth header as TextValue, or ErrorValue if
     * required fields are missing
     */
    static Value createBasicAuthHeader(ObjectValue traccarSecrets) {
        val username = getRequiredProperty(SECRETS_USERNAME, traccarSecrets);
        if (username instanceof ErrorValue) {
            return username;
        }
        val password = getRequiredProperty(SECRETS_PASSWORD, traccarSecrets);
        if (password instanceof ErrorValue) {
            return password;
        }
        if (!(username instanceof TextValue(var usernameText)) || !(password instanceof TextValue(var passwordText))) {
            return Value.error(ERROR_CREDENTIAL_NOT_TEXT);
        }
        val credentials        = usernameText + ':' + passwordText;
        val encodedCredentials = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return Value.of(BASIC_PREFIX + encodedCredentials);
    }

    private static Value toGeoJsonOrError(Value value, Function<ObjectValue, Value> converter) {
        if (value instanceof ObjectValue object) {
            return converter.apply(object);
        }
        return value instanceof ErrorValue ? value : Value.error(ERROR_UNEXPECTED_RESPONSE);
    }

    private static Value getRequiredProperty(String fieldName, ObjectValue traccarConfig) {
        if (!traccarConfig.containsKey(fieldName)) {
            return Value.error(ERROR_REQUIRED_FIELD_MISSING.formatted(fieldName));
        }
        return traccarConfig.get(fieldName);
    }

    private static JsonNode toJsonNode(Value value) {
        if (value instanceof TextValue(String textValue)) {
            return JSON.stringNode(textValue);
        } else if (value instanceof NumberValue(BigDecimal numberValue)) {
            return JSON.numberNode(numberValue);
        }
        return ValueJsonMarshaller.toJsonNode(value);
    }

    private Stream<Value> withCtx(AttributeAccessContext ctx,
            BiFunction<ObjectValue, ObjectValue, Stream<Value>> withResolvedServer) {
        return withCtx(ctx, null, withResolvedServer);
    }

    private Stream<Value> withCtx(AttributeAccessContext ctx, TextValue serverName,
            BiFunction<ObjectValue, ObjectValue, Stream<Value>> withResolvedServer) {
        val serverOrError = resolveServer(ctx.variables(), serverName);
        if (serverOrError instanceof ErrorValue) {
            return Streams.just(serverOrError);
        }
        val server         = (ObjectValue) serverOrError;
        val traccarSecrets = resolveTraccarSecrets(server, isDefaultServer(ctx.variables(), serverName),
                ctx.pdpSecrets().expose());
        return withResolvedServer.apply(server, traccarSecrets);
    }

    // The default server is the one an attribute without a server name asks.
    private static boolean isDefaultServer(ObjectValue variables, TextValue requestedName) {
        if (requestedName == null) {
            return true;
        }
        return variables.get(VARIABLE_TRACCAR) instanceof ObjectValue traccarConfig
                && requestedName.value().equals(defaultServerName(traccarConfig));
    }

    private static Value resolveServer(ObjectValue variables, TextValue requestedName) {
        val config = variables.get(VARIABLE_TRACCAR);
        if (config == null || config instanceof UndefinedValue) {
            return Value.error(ERROR_TRACCAR_CONFIG_UNDEFINED);
        }
        if (!(config instanceof ObjectValue traccarConfig)) {
            return Value.error(ERROR_TRACCAR_CONFIG_NOT_OBJECT.formatted(ValueKindNames.of(config)));
        }
        val targetName = requestedName == null ? null : requestedName.value();
        if (traccarConfig.get(CONFIG_SERVERS) instanceof ArrayValue servers) {
            return findNamedServer(traccarConfig, servers, targetName);
        }
        return resolveSingleObjectServer(traccarConfig, targetName);
    }

    private static Value findNamedServer(ObjectValue traccarConfig, ArrayValue servers, String requestedName) {
        val targetName = requestedName != null ? requestedName : defaultServerName(traccarConfig);
        for (val entry : servers) {
            if (entry instanceof ObjectValue server && server.get(CONFIG_NAME) instanceof TextValue(var name)
                    && name.equals(targetName)) {
                return server;
            }
        }
        return Value.error(ERROR_SERVER_NOT_FOUND.formatted(targetName));
    }

    // Back-compat: a flat single-object config is the implicit default server.
    private static Value resolveSingleObjectServer(ObjectValue traccarConfig, String requestedName) {
        if (requestedName != null && !requestedName.equals(defaultServerName(traccarConfig))) {
            return Value.error(ERROR_SERVER_NOT_FOUND.formatted(requestedName));
        }
        return traccarConfig;
    }

    private static String defaultServerName(ObjectValue traccarConfig) {
        return traccarConfig.get(CONFIG_DEFAULT_SERVER_NAME) instanceof TextValue(var name) ? name
                : DEFAULT_SERVER_NAME;
    }

}
