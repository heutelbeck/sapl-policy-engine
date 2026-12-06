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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.concurrent.Callable;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.secrets.SecretSealingException;
import io.sapl.secrets.ValueSealer;
import lombok.val;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Seals the secrets of an authorization subscription for a PDP, so that a
 * client can send them without anyone on the way being able to read them.
 */
// @formatter:off
@Command(
    name = "secrets",
    mixinStandardHelpOptions = true,
    header = "Seal the secrets of authorization subscriptions.",
    description = { """
        The secrets of an authorization subscription are credentials that
        policy information points use on behalf of the client. Sealed to the
        X25519 key of the PDP, only the PDP can read them. Their names and
        nesting stay readable, every value becomes an ENC[...] token.

        Sealing protects the secrets from being read, also on the way to the
        PDP. It does not protect the decisions from being forged: that needs
        TLS up to the PDP.
        """ },
    subcommands = { SecretsCommand.Seal.class }
)
// @formatter:on
public class SecretsCommand {

    static final String ERROR_KEY_NOT_FOUND      = "The key file %s does not exist.";
    static final String ERROR_KEY_UNUSABLE       = "The key file %s holds no key to seal with: %s";
    static final String ERROR_SECRETS_NOT_JSON   = "The secrets on standard input are no JSON.";
    static final String ERROR_SECRETS_NOT_OBJECT = "The secrets on standard input must be a JSON object.";
    static final String ERROR_SECRETS_UNREADABLE = "Cannot read the secrets from standard input: %s";

    // picocli creates the command by reflection.
    private SecretsCommand() {
    }

    // @formatter:off
    @Command(
        name = "seal",
        mixinStandardHelpOptions = true,
        header = "Seal the secrets of a subscription to the key of a PDP.",
        description = { """
            Reads the secrets of an authorization subscription as a JSON
            object from standard input and prints them sealed to the given
            X25519 public key of the PDP, as one line of JSON. The result is
            the value of the secrets of a subscription, for example in the
            body of a request with curl.

            The key is the public key that also seals the secrets of bundles
            for this PDP (sapl bundle keygen-secrets).
            """ },
        exitCodeListHeading = "%nExit Codes:%n",
        exitCodeList = {
            " 0:Secrets sealed",
            " 1:Error (key not found or unusable, secrets no JSON object)",
            " 2:Invalid command line"
        },
        footerHeading = "%nExamples:%n",
        footer = { """
              sapl secrets seal --seal-to pdp.pub.jwk < secrets.json

            See Also: sapl-bundle-keygen-secrets(1), sapl-bundle-seal(1)
            """ }
    )
    // @formatter:on
    static class Seal implements Callable<Integer> {

        @Spec
        private CommandSpec spec;

        @Option(names = { "--seal-to" }, required = true, description = "X25519 public key of the PDP (JWK file)")
        private Path recipientFile;

        @Override
        public Integer call() {
            val err = spec.commandLine().getErr();
            if (!Files.exists(recipientFile)) {
                err.println(ERROR_KEY_NOT_FOUND.formatted(recipientFile));
                return 1;
            }
            final OctetKeyPair recipient;
            try {
                recipient = OctetKeyPair.parse(Files.readString(recipientFile)).toPublicJWK();
            } catch (IOException | ParseException e) {
                err.println(ERROR_KEY_UNUSABLE.formatted(recipientFile, e.getMessage()));
                return 1;
            }
            final String input;
            try {
                input = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                err.println(ERROR_SECRETS_UNREADABLE.formatted(e.getMessage()));
                return 1;
            }
            // The message of the parser quotes the input, which may be a secret.
            val secrets = Value.ofJson(input);
            if (secrets instanceof ErrorValue) {
                err.println(ERROR_SECRETS_NOT_JSON);
                return 1;
            }
            if (!(secrets instanceof ObjectValue object)) {
                err.println(ERROR_SECRETS_NOT_OBJECT);
                return 1;
            }
            try {
                spec.commandLine().getOut()
                        .println(ValueJsonMarshaller.toJsonString(ValueSealer.seal(recipient, object)));
            } catch (SecretSealingException e) {
                err.println(ERROR_KEY_UNUSABLE.formatted(recipientFile, e.getMessage()));
                return 1;
            }
            return 0;
        }
    }
}
