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
package io.sapl.spring.pdp.remote;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.springframework.validation.Validator;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import lombok.val;

/**
 * Settings of the remote PDP under {@code io.sapl.pdp.remote}. Validates that
 * the connection settings fit the chosen connection type.
 */
@Data
@Validated
@ConfigurationProperties(prefix = "io.sapl.pdp.remote")
public class RemotePDPProperties implements Validator {

    private static final String TYPE_HTTP                  = "http";
    private static final String TYPE_RSOCKET               = "rsocket";
    private static final String OAUTH2_CLIENT_REGISTRATION = "oauth2.clientRegistrationId";

    static final String FORMAT_AUTO     = "auto";
    static final String FORMAT_BINARY   = "binary";
    static final String FORMAT_PROTOBUF = "protobuf";

    static final String ERROR_AUTHENTICATION_REQUIRED   = "At least one authentication mechanism is needed: \"key\" and \"secret\", \"bearer-token\", \"token-relay\", or \"oauth2.client-registration-id\".";
    static final String ERROR_BACKOFF_INCOMPLETE        = "The first-backoff and the max-backoff must be set together.";
    static final String ERROR_BACKOFF_INVALID           = "The first-backoff must be at least 1 ms, and the max-backoff must be at least the first-backoff and at most %d ms.";
    static final String ERROR_CONNECTIONS_INVALID       = "The number of connections must be at least 1 for the rsocket transport.";
    static final String ERROR_FORMAT_INVALID            = "Invalid format specified, valid values are \"auto\", \"binary\" and \"protobuf\".";
    static final String ERROR_HOST_INVALID              = "The host is not a valid URL.";
    static final String ERROR_HOST_REQUIRED_HTTP        = "The host containing the http URL is required.";
    static final String ERROR_HOST_REQUIRED_RSOCKET     = "The host (hostname) is required for the rsocket transport unless socketPath is set.";
    static final String ERROR_HOST_URL_RSOCKET          = "A URL in io.sapl.pdp.remote.host requires io.sapl.pdp.remote.type=http. For RSocket, use a hostname without a scheme.";
    static final String ERROR_INSECURE_TRANSPORT        = "Refusing to connect to the remote PDP over an unencrypted channel. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Use https (or rsocket tls), or set io.sapl.pdp.remote.allow-insecure-transport=true to permit this for local development only.";
    static final String ERROR_OAUTH2_WITH_BASIC         = "The oauth2.client-registration-id cannot be combined with key/secret authentication.";
    static final String ERROR_OAUTH2_WITH_BEARER        = "The oauth2.client-registration-id cannot be combined with bearer-token authentication.";
    static final String ERROR_OAUTH2_WITH_TOKEN_RELAY   = "The oauth2.client-registration-id cannot be combined with token-relay authentication.";
    static final String ERROR_PORT_INVALID              = "The port must be between 1 and 65535 for the rsocket transport.";
    static final String ERROR_SEAL_TO_WITH_PLAINTEXT    = "The property io.sapl.pdp.remote.seal-to cannot be combined with io.sapl.pdp.remote.use-plaintext-subscription-secrets=true.";
    static final String ERROR_SECRET_EMPTY              = "The \"secret\" must not be empty.";
    static final String ERROR_SSL_BUNDLE_PLAINTEXT_HOST = "The ssl-bundle needs an https host for the http transport.";
    static final String ERROR_SSL_BUNDLE_WITH_IGNORE    = "The ssl-bundle cannot be combined with ignore-certificates.";
    static final String ERROR_TIMEOUT_INVALID           = "The timeout must be between 1 ms and %d ms.";
    static final String ERROR_TOKEN_RELAY_CONFLICT      = "The token-relay cannot be combined with key/secret or bearer-token authentication.";
    static final String ERROR_TOKEN_RELAY_RSOCKET       = "The tokenRelay is not supported on the rsocket transport. RSocket authenticates once at connection setup. Use type=http if per-request user credential forwarding is required, or oauth2.client-registration-id for service-account JWTs over RSocket.";
    static final String ERROR_TYPE_INVALID              = "Invalid type specified, valid values are \"http\" and \"rsocket\".";

    /**
     * Turns the remote PDP on or off.
     */
    private boolean enabled = false;

    /**
     * The connection type, rsocket by default. Set type=http for an HTTP or
     * HTTPS URL.
     */
    @NotEmpty
    private String type = TYPE_RSOCKET;

    /**
     * Skips the validation of the TLS certificate of the PDP server. Not for
     * production. Cannot be combined with an SSL bundle.
     */
    private boolean ignoreCertificates = false;

    /**
     * The URL of the PDP server with type http, its host name with type
     * rsocket.
     */
    private String host = "";

    /**
     * The TCP port of the PDP server. Only used with type rsocket.
     */
    private int port = 7000;

    /**
     * A Unix domain socket to connect to instead of the host and port. Only
     * used with type rsocket.
     */
    private String socketPath = "";

    /**
     * RSocket uses TLS by default over TCP and plaintext by default over a
     * Unix domain socket (socket-path). An explicit value applies to either
     * endpoint. Plaintext TCP requires allow-insecure-transport=true. The
     * HTTP transport uses TLS for HTTPS URLs.
     */
    private @Nullable Boolean tls;

    /**
     * The name of a Spring SSL bundle (spring.ssl.bundle.*) whose trust
     * material verifies the certificate of the PDP server. Applies to both
     * transports and turns on TLS for rsocket.
     */
    private String sslBundle = "";

    /**
     * How long the client waits before it tries again after the first failure.
     * Set together with the max backoff. The client default when unset.
     */
    private Duration firstBackoff;

    /**
     * The longest wait between two tries, to which the wait grows from the
     * first backoff. Set together with the first backoff. The client default
     * when unset.
     */
    private Duration maxBackoff;

    /**
     * How long the client waits for a connection and the first decision before
     * it decides INDETERMINATE. The client default when unset.
     */
    private Duration timeout;

    /**
     * How many connections the rsocket transport keeps to the PDP server. At
     * least 1. Only used with type rsocket.
     */
    private int connections = 1;

    /**
     * The payload format of the rsocket transport: auto speaks the SAPL binary
     * format and falls back to protobuf, binary and protobuf speak only that.
     * Only used with type rsocket.
     */
    private String format = FORMAT_AUTO;

    /**
     * Permits plaintext HTTP or RSocket over TCP with tls=false. This setting
     * does not disable TLS. Without TLS, subscriptions, decisions and
     * credentials can be read and decisions forged on the network. Unix
     * domain sockets need no opt-in. For development only.
     */
    private boolean allowInsecureTransport = false;

    /**
     * The interval of the RSocket keep-alive frames. Only used with type
     * rsocket.
     */
    private Duration keepAlive = Duration.ofSeconds(20);

    /**
     * The longest time without a keep-alive frame from the PDP server before
     * the connection counts as dead. Only used with type rsocket.
     */
    private Duration maxLifeTime = Duration.ofSeconds(90);

    /**
     * The user name for Basic authentication.
     */
    private String key = "";

    /**
     * The password for Basic authentication.
     */
    private String secret = "";

    /**
     * The bearer token for token authentication, either a SAPL API key or a
     * static JWT.
     */
    private String bearerToken = "";

    /**
     * Forwards the JWT of the caller with each request to the PDP. Only
     * supported with type http. Cannot be combined with other credentials.
     */
    private boolean tokenRelay = false;

    private Oauth2 oauth2 = new Oauth2();

    /**
     * The X25519 public key of the PDP as a JWK file. When set, the secrets of
     * each subscription are sealed to this key before they are sent.
     */
    private String sealTo = "";

    /**
     * Sends subscription secrets unchanged and logs a warning at startup.
     * Cannot be combined with seal-to. Without either setting, the client
     * refuses requests with secrets before sending them.
     */
    private boolean usePlaintextSubscriptionSecrets = false;

    /**
     * OAuth2 client_credentials grant configuration. References a Spring Security
     * OAuth2 client registration declared
     * via {@code spring.security.oauth2.client.registration.<id>.*}. Spring's
     * {@code OAuth2AuthorizedClientManager}
     * caches and refreshes the access token. On RSocket, expiry triggers a
     * reconnect with a fresh token.
     */
    @Data
    public static class Oauth2 {

        /**
         * The id of the Spring Security OAuth2 client registration. Turns on
         * the client credentials grant on both transports. Cannot be combined
         * with other credentials.
         */
        private String clientRegistrationId = "";

        /**
         * The principal name under which the authorized client is cached. The
         * client registration id when empty.
         */
        private String principalName = "";
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return RemotePDPProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        val properties = (RemotePDPProperties) target;
        if (TYPE_HTTP.equals(properties.type)) {
            validateHttpHost(properties.host, errors);
        } else if (TYPE_RSOCKET.equals(properties.type)) {
            validateRSocketEndpoint(properties, errors);
        } else {
            errors.rejectValue("type", "type-invalid", new String[] { properties.type }, ERROR_TYPE_INVALID);
        }
        if (properties.usePlaintextSubscriptionSecrets && !properties.sealTo.isEmpty()) {
            errors.rejectValue("usePlaintextSubscriptionSecrets", "seal-to-with-plaintext",
                    ERROR_SEAL_TO_WITH_PLAINTEXT);
        }
        validateAuthentication(properties, errors);
        validateTransportSecurity(properties, errors);
        validateSslBundle(properties, errors);
        validateTiming(properties, errors);
    }

    boolean useRSocketTls() {
        return tls != null ? tls : socketPath.isEmpty();
    }

    boolean isTransportProtected() {
        if (TYPE_HTTP.equals(type)) {
            return isHttpsHost(this);
        }
        // A Unix domain socket never leaves the host.
        return !socketPath.isEmpty() || useRSocketTls() || ignoreCertificates || !sslBundle.isEmpty();
    }

    private void validateSslBundle(RemotePDPProperties properties, Errors errors) {
        if (properties.sslBundle.isEmpty()) {
            return;
        }
        if (properties.ignoreCertificates) {
            errors.rejectValue("sslBundle", "ssl-bundle-with-ignore", ERROR_SSL_BUNDLE_WITH_IGNORE);
        }
        if (TYPE_HTTP.equals(properties.type) && !isHttpsHost(properties)) {
            errors.rejectValue("sslBundle", "ssl-bundle-plaintext-host", ERROR_SSL_BUNDLE_PLAINTEXT_HOST);
        }
    }

    private void validateTiming(RemotePDPProperties properties, Errors errors) {
        if ((properties.firstBackoff == null) != (properties.maxBackoff == null)) {
            errors.rejectValue("firstBackoff", "backoff-incomplete", ERROR_BACKOFF_INCOMPLETE);
        } else if (properties.firstBackoff != null
                && (!isUsableMillis(properties.firstBackoff) || !isUsableMillis(properties.maxBackoff)
                        || properties.maxBackoff.compareTo(properties.firstBackoff) < 0)) {
            errors.rejectValue("firstBackoff", "backoff-invalid", ERROR_BACKOFF_INVALID.formatted(Integer.MAX_VALUE));
        }
        if (properties.timeout != null && !isUsableMillis(properties.timeout)) {
            errors.rejectValue("timeout", "timeout-invalid", ERROR_TIMEOUT_INVALID.formatted(Integer.MAX_VALUE));
        }
    }

    // Both clients count in int milliseconds and need a positive value.
    private static boolean isUsableMillis(Duration duration) {
        return duration.compareTo(Duration.ofMillis(1)) >= 0
                && duration.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0;
    }

    static boolean isHttpsHost(RemotePDPProperties properties) {
        return properties.host.regionMatches(true, 0, "https://", 0, "https://".length());
    }

    private void validateTransportSecurity(RemotePDPProperties properties, Errors errors) {
        if (properties.isTransportProtected() || properties.allowInsecureTransport) {
            return;
        }
        errors.reject("insecure-transport", ERROR_INSECURE_TRANSPORT);
    }

    private void validateHttpHost(String hostValue, Errors errors) {
        ValidationUtils.rejectIfEmpty(errors, "host", "requires-host", ERROR_HOST_REQUIRED_HTTP);
        if (!hostValue.isEmpty()) {
            try {
                new URI(hostValue).toURL();
            } catch (MalformedURLException | URISyntaxException | IllegalArgumentException ex) {
                errors.rejectValue("host", "host-invalid", new String[] { hostValue }, ERROR_HOST_INVALID);
            }
        }
    }

    private void validateRSocketEndpoint(RemotePDPProperties properties, Errors errors) {
        if (properties.host.contains("://")) {
            errors.rejectValue("host", "host-url-rsocket", ERROR_HOST_URL_RSOCKET);
        }
        if (properties.socketPath.isEmpty()) {
            ValidationUtils.rejectIfEmpty(errors, "host", "requires-host", ERROR_HOST_REQUIRED_RSOCKET);
            if (properties.port <= 0 || properties.port > 65535) {
                errors.rejectValue("port", "port-invalid", new String[] { String.valueOf(properties.port) },
                        ERROR_PORT_INVALID);
            }
        }
        if (properties.tokenRelay) {
            errors.rejectValue("tokenRelay", "token-relay-rsocket", ERROR_TOKEN_RELAY_RSOCKET);
        }
        if (properties.connections < 1) {
            errors.rejectValue("connections", "connections-invalid",
                    new String[] { String.valueOf(properties.connections) }, ERROR_CONNECTIONS_INVALID);
        }
        if (!FORMAT_AUTO.equals(properties.format) && !FORMAT_BINARY.equals(properties.format)
                && !FORMAT_PROTOBUF.equals(properties.format)) {
            errors.rejectValue("format", "format-invalid", new String[] { properties.format }, ERROR_FORMAT_INVALID);
        }
    }

    private void validateAuthentication(RemotePDPProperties properties, Errors errors) {
        val oauth2Set = !properties.oauth2.clientRegistrationId.isEmpty();
        if (oauth2Set) {
            validateOauth2Combinations(properties, errors);
            return;
        }
        if (properties.tokenRelay) {
            if (!properties.key.isEmpty() || !properties.bearerToken.isEmpty()) {
                errors.rejectValue("tokenRelay", "token-relay-conflict", ERROR_TOKEN_RELAY_CONFLICT);
            }
        } else if (properties.bearerToken.isEmpty() ^ properties.key.isEmpty()) {
            if (!properties.key.isEmpty()) {
                ValidationUtils.rejectIfEmpty(errors, "secret", "requires-secret", ERROR_SECRET_EMPTY);
            }
        } else {
            errors.rejectValue("key", "key-invalid", new String[] { properties.key }, ERROR_AUTHENTICATION_REQUIRED);
        }
    }

    private void validateOauth2Combinations(RemotePDPProperties properties, Errors errors) {
        if (!properties.key.isEmpty() || !properties.secret.isEmpty()) {
            errors.rejectValue(OAUTH2_CLIENT_REGISTRATION, "oauth2-conflict-basic", ERROR_OAUTH2_WITH_BASIC);
        }
        if (!properties.bearerToken.isEmpty()) {
            errors.rejectValue(OAUTH2_CLIENT_REGISTRATION, "oauth2-conflict-bearer", ERROR_OAUTH2_WITH_BEARER);
        }
        if (properties.tokenRelay) {
            errors.rejectValue(OAUTH2_CLIENT_REGISTRATION, "oauth2-conflict-token-relay",
                    ERROR_OAUTH2_WITH_TOKEN_RELAY);
        }
    }
}
