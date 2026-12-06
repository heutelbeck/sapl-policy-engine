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
package io.sapl.node.cli.options;

import java.nio.file.Path;

import org.jspecify.annotations.Nullable;

import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Option;

public class RemoteConnectionOptions {

    public static final String ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET = "Error: --host, --port and --rsocket-tls require --rsocket, --protobuf or --binary.";
    public static final String ERROR_URL_WITH_RSOCKET               = "Error: --url cannot be used with --rsocket, --protobuf or --binary.";

    static final String DEFAULT_RSOCKET_HOST = "localhost";
    static final int    DEFAULT_RSOCKET_PORT = 7000;

    @Option(names = "--remote", required = true, description = "Connect to a remote PDP server instead of evaluating locally")
    public boolean remote;

    @ArgGroup(exclusive = true)
    public TransportOptions transport;

    @Option(names = "--url", description = "Remote PDP URL for HTTP (default: http://localhost:8080, env: SAPL_URL). Not with --rsocket, --protobuf or --binary")
    public String url;

    @Option(names = "--host", description = "RSocket host (default: localhost). Requires --rsocket, --protobuf or --binary")
    public String rsocketHost;

    @Option(names = "--port", description = "RSocket port (default: 7000). Requires --rsocket, --protobuf or --binary")
    public Integer rsocketPort;

    @Option(names = "--rsocket-tls", description = "Enable TLS for the RSocket transport. Requires --rsocket, --protobuf or --binary")
    public boolean rsocketTls;

    @ArgGroup(exclusive = true)
    public AuthOptions auth;

    @Option(names = "--seal-to", description = "X25519 public key of the remote PDP (JWK file). Seals the secrets of the subscription before they are sent")
    public Path sealTo;

    @Option(names = "--insecure", description = "Accept insecure transport (skip TLS certificate verification and allow credentials over plaintext). Development only")
    public boolean insecure;

    /**
     * @return the selected transport, HTTP with JSON if none was selected
     */
    public TransportOptions transport() {
        return transport != null ? transport : new TransportOptions();
    }

    /**
     * @return the RSocket host, the default if none was given
     */
    public String rsocketHost() {
        return rsocketHost != null ? rsocketHost : DEFAULT_RSOCKET_HOST;
    }

    /**
     * @return the RSocket port, the default if none was given
     */
    public int rsocketPort() {
        return rsocketPort != null ? rsocketPort : DEFAULT_RSOCKET_PORT;
    }

    /**
     * @return the error message if options were given that do not go with the
     * selected transport, or null
     */
    public @Nullable String transportConflict() {
        if (transport().usesRsocket()) {
            return url != null ? ERROR_URL_WITH_RSOCKET : null;
        }
        if (rsocketHost != null || rsocketPort != null || rsocketTls) {
            return ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET;
        }
        return null;
    }

    public static class AuthOptions {

        @Option(names = "--basic-auth", description = "HTTP Basic credentials as user:password (env: SAPL_BASIC_AUTH)")
        public String basicAuth;

        @Option(names = "--token", description = "Bearer token for API key or JWT (env: SAPL_BEARER_TOKEN)")
        public String token;

    }

}
