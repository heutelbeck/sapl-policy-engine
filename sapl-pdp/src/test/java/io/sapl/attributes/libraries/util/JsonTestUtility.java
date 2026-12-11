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
package io.sapl.attributes.libraries.util;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.libraries.JWTKeyProvider;
import io.sapl.attributes.libraries.JWTPolicyInformationPoint;
import lombok.experimental.UtilityClass;
import lombok.val;
import okhttp3.mockwebserver.MockWebServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.security.KeyPair;
import java.util.Base64;
import java.util.Map;

@UtilityClass
public class JsonTestUtility {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * @return JsonNode created from source object
     */
    static JsonNode jsonNode(Object source) {

        if (source instanceof String) {
            try {
                return MAPPER.readTree((String) source);
            } catch (Exception e) {
                // expected exception
            }
        }

        return MAPPER.valueToTree(source);
    }

    /**
     * Creates JWT config variables containing a whitelist with two public keys.
     *
     * @param kid1 the ID of the first KeyPair
     * @param keyPair1 KeyPair of the first public key. Non-textual, if null
     * @param kid2 the ID of the second KeyPair
     * @param keyPair2 KeyPair of the second public key. Bogus, if null
     * @return variables map containing JWT config with whitelist
     */
    public static Map<String, Value> publicKeyWhitelistVariables(String kid1, KeyPair keyPair1, String kid2,
            KeyPair keyPair2) {

        val keyNode   = MAPPER.createObjectNode();
        val valueNode = MAPPER.createObjectNode();

        if (null != keyPair1) {
            String encodedFirstKey = Base64.getUrlEncoder().encodeToString(keyPair1.getPublic().getEncoded());
            valueNode.put(kid1, encodedFirstKey);
        } else
            valueNode.putNull(kid1);

        String encodedSecondKey = "This is Bogus";
        if (null != keyPair2)
            encodedSecondKey = Base64.getUrlEncoder().encodeToString(keyPair2.getPublic().getEncoded());
        valueNode.put(kid2, encodedSecondKey);

        keyNode.set(JWTPolicyInformationPoint.WHITELIST_VARIABLES_KEY, valueNode);
        return Map.of("jwt", ValueJsonMarshaller.fromJsonNode(keyNode));
    }

    /**
     * Creates JWT config variables containing a whitelist with a single HMAC key.
     *
     * @param kid the key ID
     * @param base64Key Base64-encoded HMAC key bytes
     * @return variables map containing JWT config with whitelist
     */
    public static Map<String, Value> publicKeyWhitelistVariablesForHmac(String kid, String base64Key) {
        val keyNode   = MAPPER.createObjectNode();
        val valueNode = MAPPER.createObjectNode();
        valueNode.put(kid, base64Key);
        keyNode.set(JWTPolicyInformationPoint.WHITELIST_VARIABLES_KEY, valueNode);
        return Map.of("jwt", ValueJsonMarshaller.fromJsonNode(keyNode));
    }

    /**
     * Creates JWT config variables containing a whitelist with additional config
     * fields.
     *
     * @param kid the key ID
     * @param keyPair the key pair (public key is Base64 encoded)
     * @param extraConfig additional config fields to add to the jwt config
     * @return variables map containing JWT config with whitelist and extra config
     */
    public static Map<String, Value> publicKeyWhitelistVariablesWithConfig(String kid, KeyPair keyPair,
            java.util.function.Consumer<ObjectNode> extraConfig) {
        val keyNode   = MAPPER.createObjectNode();
        val valueNode = MAPPER.createObjectNode();
        val encoded   = Base64.getUrlEncoder().encodeToString(keyPair.getPublic().getEncoded());
        valueNode.put(kid, encoded);
        keyNode.set(JWTPolicyInformationPoint.WHITELIST_VARIABLES_KEY, valueNode);
        if (extraConfig != null) {
            extraConfig.accept(keyNode);
        }
        return Map.of("jwt", ValueJsonMarshaller.fromJsonNode(keyNode));
    }

    /**
     * Creates JWT config variables containing a public key server configuration.
     *
     * @param server mock web server for automatically generated url, or use null to
     * omit
     * @param method request method ("GET" or "POST"), use null or empty String to
     * omit
     * @return variables map containing JWT config with public key server
     */
    public static Map<String, Value> publicKeyUrlVariables(MockWebServer server, String method) {

        val keyNode   = MAPPER.createObjectNode();
        val valueNode = serverNode(server, method, null);

        keyNode.set(JWTPolicyInformationPoint.PUBLIC_KEY_VARIABLES_KEY, valueNode);
        return Map.of("jwt", ValueJsonMarshaller.fromJsonNode(keyNode));
    }

    public static ObjectNode serverNode(MockWebServer server, String method, Object ttl) {
        val valueNode = MAPPER.createObjectNode();

        if (null != server) {
            valueNode.put(JWTKeyProvider.PUBLIC_KEY_URL_KEY, server.url("/") + "public-keys/{kid}");
            // The mock web server serves plain http, which the provider rejects
            // by default. Opt in explicitly, mirroring the local-development path.
            valueNode.put(JWTKeyProvider.ALLOW_INSECURE_TRANSPORT, true);
        }
        if (null != method && !method.isEmpty()) {
            if ("NONETEXT".equals(method)) {
                valueNode.set(JWTKeyProvider.PUBLIC_KEY_METHOD_KEY, jsonNode(Boolean.FALSE));
            } else {
                valueNode.put(JWTKeyProvider.PUBLIC_KEY_METHOD_KEY, method);
            }
        }
        putTTL(valueNode, ttl);
        return valueNode;
    }

    private static void putTTL(ObjectNode valueNode, Object ttl) {
        if (null == ttl)
            return;
        if (ttl instanceof Long)
            valueNode.put(JWTKeyProvider.KEY_CACHING_TTL_MILLIS, ((Long) ttl).longValue());
        else
            valueNode.put(JWTKeyProvider.KEY_CACHING_TTL_MILLIS, ttl.toString());
    }

}
