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
package io.sapl.node.cli.commands;

import lombok.val;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.json.JsonMapper;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.util.concurrent.Callable;

import io.sapl.api.pdp.StreamingPolicyDecisionPoint;

import static io.sapl.node.auth.SecretGenerator.encodeWithArgon2;
import static io.sapl.node.auth.SecretGenerator.newApiKey;
import static io.sapl.node.auth.SecretGenerator.newKey;
import static io.sapl.node.auth.SecretGenerator.newSecret;
import static io.sapl.node.cli.support.ShellQuoting.posix;
import static io.sapl.node.cli.support.ShellQuoting.powerShell;

/**
 * Commands for generating authentication credentials.
 */
// @formatter:off
@Command(
    name = "generate",
    mixinStandardHelpOptions = true,
    header = "Generate authentication credentials for PDP server clients.",
    description = { """
        Creates credentials with Argon2id-encoded hashes and outputs
        ready-to-use configuration snippets for application.yml.
        Credentials can use HTTP Basic Auth or API key (Bearer token).
        """ },
    subcommands = {
        GenerateCredentialsCommand.BasicCredentials.class,
        GenerateCredentialsCommand.ApiKey.class
    }
)
// @formatter:on
public class GenerateCredentialsCommand {

    static final String ERROR_API_KEY_GENERATION     = "Error: Failed to generate API key: %s";
    static final String ERROR_CREDENTIALS_GENERATION = "Error: Failed to generate credentials: %s";

    // JSON strings are valid double-quoted YAML scalars, including escaped line breaks.
    private static final JsonMapper YAML_SCALARS = JsonMapper.builder().enable(JsonWriteFeature.ESCAPE_NON_ASCII)
            .build();

    // @formatter:off
    @Command(
        name = "basic",
        mixinStandardHelpOptions = true,
        header = "Generate HTTP Basic Auth credentials with Argon2id-encoded password.",
        description = { """
            Creates a random username and password, encodes the password
            with Argon2id, and prints the credentials along with an
            application.yml configuration snippet and ready-to-paste curl
            usage examples for the common shells (bash and PowerShell).

            Store the plaintext password securely. Only the Argon2id hash
            goes into server configuration.
            """ },
        exitCodeListHeading = "%nExit Codes:%n",
        exitCodeList = {
            " 0:Credentials generated successfully",
            " 1:Error during generation",
            " 2:Invalid command line"
        },
        footerHeading = "%nExamples:%n",
        footer = { """
              # Generate random credentials
              sapl generate basic

              # Generate with custom ID and PDP routing
              sapl generate basic --id service-a --pdp-id production

            See Also: sapl-generate-apikey(1), sapl-server(1)
            """ }
    )
    // @formatter:on
    static class BasicCredentials implements Callable<Integer> {

        @Spec
        private CommandSpec spec;

        @Option(names = { "-i", "--id" }, description = "User ID (default: generated)", defaultValue = "")
        private String userId;

        @Option(names = { "-p",
                "--pdp-id" }, description = "PDP ID for routing (default: 'default')", defaultValue = StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)
        private String pdpId;

        @Override
        public Integer call() {
            try {
                val id            = userId.isEmpty() ? "user-" + newKey() : userId;
                val username      = newKey();
                val secret        = newSecret();
                val encodedSecret = encodeWithArgon2(secret);
                val credential    = username + ":" + secret;
                val bodyJson      = """
                        {"subject":"alice","action":"read","resource":"document"}""";
                spec.commandLine().getOut().printf("""
                        %n\
                        Basic Auth Credentials%n\
                        ======================%n\
                        %n\
                        User ID:  %s%n\
                        PDP ID:   %s%n\
                        Username: %s%n\
                        Password: %s%n\
                        %n\
                        Configuration (application.yml):%n\
                        --------------------------------%n\
                        io.sapl.node:%n\
                          allowBasicAuth: true%n\
                          users:%n\
                            - id: %s%n\
                              pdpId: %s%n\
                              basic:%n\
                                username: "%s"%n\
                                secret: "%s"%n\
                        %n\
                        Usage (curl, bash/POSIX):%n\
                        -------------------------%n\
                        curl -u %s \\%n\
                          -X POST http://localhost:8080/api/pdp/decide-once \\%n\
                          -H 'Content-Type: application/json' \\%n\
                          -d %s%n\
                        %n\
                        Usage (curl, PowerShell):%n\
                        -------------------------%n\
                        curl.exe -u %s `%n\
                          -X POST http://localhost:8080/api/pdp/decide-once `%n\
                          -H 'Content-Type: application/json' `%n\
                          -d %s%n\
                        %n\
                        IMPORTANT: Store the password securely. Use the encoded value in%n\
                        server configuration. Use the plaintext password in clients.%n\
                        """, id, pdpId, username, secret, YAML_SCALARS.writeValueAsString(id),
                        YAML_SCALARS.writeValueAsString(pdpId), username, encodedSecret, posix(credential),
                        posix(bodyJson), powerShell(credential), powerShell(bodyJson));
                return 0;
            } catch (RuntimeException e) {
                spec.commandLine().getErr().println(ERROR_CREDENTIALS_GENERATION.formatted(e.getMessage()));
                return 1;
            }
        }

    }

    // @formatter:off
    @Command(
        name = "apikey",
        mixinStandardHelpOptions = true,
        header = "Generate a Bearer token API key with Argon2id-encoded hash.",
        description = { """
            Creates an API key with the format sapl_<id>_<secret> and encodes
            it with Argon2id. Prints the key along with an application.yml
            configuration snippet and a curl usage example.

            The API key is used as a Bearer token in the Authorization
            header.
            """ },
        exitCodeListHeading = "%nExit Codes:%n",
        exitCodeList = {
            " 0:API key generated successfully",
            " 1:Error during generation",
            " 2:Invalid command line"
        },
        footerHeading = "%nExamples:%n",
        footer = { """
              # Generate a random API key
              sapl generate apikey

              # Generate with custom ID and PDP routing
              sapl generate apikey --id my-service --pdp-id production

            See Also: sapl-generate-basic(1), sapl-server(1)
            """ }
    )
    // @formatter:on
    static class ApiKey implements Callable<Integer> {

        @Spec
        private CommandSpec spec;

        @Option(names = { "-i", "--id" }, description = "User ID (default: generated)", defaultValue = "")
        private String userId;

        @Option(names = { "-p",
                "--pdp-id" }, description = "PDP ID for routing (default: 'default')", defaultValue = StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)
        private String pdpId;

        @Override
        public Integer call() {
            try {
                val id         = userId.isEmpty() ? "user-" + newKey() : userId;
                val apiKeyId   = newKey();
                val secret     = newApiKey();
                val apiKey     = "sapl_" + apiKeyId + "_" + secret;
                val encodedKey = encodeWithArgon2(apiKey);
                spec.commandLine().getOut().printf("""
                        %n\
                        API Key%n\
                        =======%n\
                        %n\
                        User ID:    %s%n\
                        PDP ID:     %s%n\
                        Key:        %s%n\
                        API Key ID: %s%n\
                        %n\
                        Configuration (application.yml):%n\
                        --------------------------------%n\
                        io.sapl.node:%n\
                          allowApiKeyAuth: true%n\
                          users:%n\
                            - id: %s%n\
                              pdpId: %s%n\
                              apiKeyId: "%s"%n\
                              apiKey: "%s"%n\
                        %n\
                        The 'apiKeyId' field is the public middle segment of the key%n\
                        (between the 'sapl_' prefix and the secret). The server uses it%n\
                        to find the matching user on incoming requests.%n\
                        The server requires both 'apiKeyId' and 'apiKey'.%n\
                        Configure and rotate them together.%n\
                        %n\
                        Usage (curl):%n\
                        -------------%n\
                        curl -H 'Authorization: Bearer %s' \\%n\
                          -X POST http://localhost:8080/api/pdp/decide-once \\%n\
                          -H 'Content-Type: application/json' \\%n\
                          -d '{"subject":"alice","action":"read","resource":"document"}'%n\
                        %n\
                        IMPORTANT: This key grants full PDP access. Store securely and%n\
                        rotate periodically. Multiple users with API keys can be configured.%n\
                        """, id, pdpId, apiKey, apiKeyId, YAML_SCALARS.writeValueAsString(id),
                        YAML_SCALARS.writeValueAsString(pdpId), apiKeyId, encodedKey, apiKey);
                return 0;
            } catch (RuntimeException e) {
                spec.commandLine().getErr().println(ERROR_API_KEY_GENERATION.formatted(e.getMessage()));
                return 1;
            }
        }

    }

}
