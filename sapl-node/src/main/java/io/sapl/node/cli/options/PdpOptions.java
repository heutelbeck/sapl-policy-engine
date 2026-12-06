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

import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Option;

import java.nio.file.Path;

/**
 * Shared CLI options for commands that evaluate authorization subscriptions.
 * Used as a picocli {@code @Mixin} on each command.
 */
public class PdpOptions {

    @ArgGroup(exclusive = false, heading = "%nRemote Connection:%n")
    public RemoteConnectionOptions remoteConnection;

    @ArgGroup(exclusive = true, heading = "%nPolicy Source:%n")
    public PolicySourceOptions policySource;

    @ArgGroup(exclusive = true, heading = "%nBundle Verification:%n")
    public BundleVerificationOptions bundleVerification;

    @ArgGroup(exclusive = true, multiplicity = "0..1", heading = "%nSubscription Input:%n")
    public SubscriptionInputOptions subscriptionInput;

    @Option(names = "--secrets-key", description = "X25519 private key of the PDP (JWK file) that unseals the sealed secrets of the policies and of the subscription")
    public Path secretsKey;

    @Option(names = "--trace", description = "Print the full policy evaluation trace to stderr")
    public boolean trace;

    @Option(names = "--json-report", description = "Print a machine-readable JSON evaluation report to stderr")
    public boolean jsonReport;

    @Option(names = "--text-report", description = "Print a human-readable text evaluation report to stderr")
    public boolean textReport;

    public Path saplHomeOverride;

    /**
     * @param path the directory used instead of {@code ~/.sapl}
     */
    public void setSaplHomeOverride(Path path) {
        this.saplHomeOverride = path;
    }

}
