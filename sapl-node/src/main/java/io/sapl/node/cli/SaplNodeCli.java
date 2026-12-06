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
package io.sapl.node.cli;

import java.util.concurrent.Callable;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.functions.libraries.SaplFunctionLibrary;
import io.sapl.node.cli.commands.AttributesCommand;
import io.sapl.node.cli.commands.BenchmarkCommand;
import io.sapl.node.cli.commands.BundleCommand;
import io.sapl.node.cli.commands.CheckCommand;
import io.sapl.node.cli.commands.DecideCommand;
import io.sapl.node.cli.commands.DecideOnceCommand;
import io.sapl.node.cli.commands.GenerateCredentialsCommand;
import io.sapl.node.cli.commands.LoadtestCommand;
import io.sapl.node.cli.commands.SecretsCommand;
import io.sapl.node.cli.commands.ServerCommand;
import io.sapl.node.cli.commands.TestCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import lombok.val;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.IVersionProvider;

/**
 * Main CLI entry point for sapl-node.
 * <p>
 * When no subcommand is specified, the server runs (Spring Boot is already
 * started).
 * Subcommands like 'bundle' are handled by picocli within the Spring context.
 */
// @formatter:off
@Command(
    name = "sapl",
    mixinStandardHelpOptions = true,
    versionProvider = SaplNodeCli.VersionProvider.class,
    header = "SAPL Node PDP server and policy CLI.",
    description = { """
        Without a subcommand, starts the PDP server on localhost:8080.
        Use subcommands to evaluate policies, manage bundles, and
        generate credentials without starting the server.

        Policy Sources:
          The check, decide, and decide-once commands load policies from
          one of three sources. By default, .sapl files and pdp.json are
          read from ~/.sapl/. Use --dir to specify a different
          directory, --bundle to load a .saplbundle file, or --remote to
          query a running PDP server.

        Authorization Subscriptions:
          An authorization subscription asks "may subject perform action
          on resource?" Each component is a JSON value. Strings must be
          double-quoted inside single quotes: -s '"alice"' (not -s alice).
          Provide the subscription via named flags (-s, -a, -r) or as a
          JSON file (-f). Use -f - to read from stdin.

        Environment Variables:
          SAPL_URL            Remote PDP URL (overridden by --url)
          SAPL_BASIC_AUTH     Basic auth as user:password (overridden by --basic-auth)
          SAPL_BEARER_TOKEN   Bearer token for API key/JWT (overridden by --token)

        Files:
          *.sapl              SAPL policy files
          pdp.json            PDP configuration (combining algorithm, variables)
          *.saplbundle        Policy bundle archive (ZIP with policies and manifest)
          application.yml     Server configuration (in config/ or working directory)
        """ },
    subcommands = {
        ServerCommand.class, BundleCommand.class, SecretsCommand.class, CheckCommand.class,
        DecideCommand.class, DecideOnceCommand.class, GenerateCredentialsCommand.class,
        TestCommand.class, BenchmarkCommand.class,
        LoadtestCommand.class, AttributesCommand.class
    }
)
// @formatter:on
public class SaplNodeCli implements Callable<Integer> {

    @ArgGroup(exclusive = true)
    Verbosity verbosity;

    /**
     * Mutually exclusive verbosity flags. {@code --quiet}/{@code -q}
     * suppresses everything below ERROR. {@code --verbose}/{@code -v}
     * raises {@code io.sapl} to DEBUG and the rest to INFO. Each
     * subcommand's primary stdout output (decision JSON, report tables)
     * is unaffected by either flag, so {@code sapl decide -q ... | jq}
     * works.
     */
    static class Verbosity {
        @Option(names = { "-q", "--quiet" }, description = "Only show errors. Subcommand primary output is unaffected.")
        boolean quiet;

        @Option(names = { "-v", "--verbose" }, description = "Enable diagnostic logging (io.sapl=DEBUG, others=INFO).")
        boolean verbose;
    }

    /**
     * Applies the parsed verbosity flags to the Logback root and io.sapl loggers
     * before any subcommand runs. No-op when neither flag was supplied.
     */
    public void applyVerbosityToLogging() {
        if (verbosity == null) {
            return;
        }
        val ctx        = (LoggerContext) LoggerFactory.getILoggerFactory();
        val rootLogger = ctx.getLogger(Logger.ROOT_LOGGER_NAME);
        val saplLogger = ctx.getLogger("io.sapl");
        if (verbosity.quiet) {
            rootLogger.setLevel(Level.ERROR);
            saplLogger.setLevel(Level.ERROR);
        } else if (verbosity.verbose) {
            rootLogger.setLevel(Level.INFO);
            saplLogger.setLevel(Level.DEBUG);
        }
    }

    /**
     * @return {@code true} when {@code -q}/{@code --quiet} was supplied
     */
    public boolean isQuiet() {
        return verbosity != null && verbosity.quiet;
    }

    /**
     * @return {@code true} when {@code -v}/{@code --verbose} was supplied
     */
    public boolean isVerbose() {
        return verbosity != null && verbosity.verbose;
    }

    @Override
    public Integer call() {
        return 0;
    }

    static final class VersionProvider implements IVersionProvider {

        private static final String UNKNOWN = "unknown";

        @Override
        public String[] getVersion() {
            val info = (ObjectValue) SaplFunctionLibrary.info();
            return new String[] { "SAPL Node %s (%s)".formatted(text(info, "saplVersion"), text(info, "gitCommitId")),
                    "Commit: %s on branch %s".formatted(text(info, "gitCommitTime"), text(info, "gitBranch")),
                    "Java:   %s (%s)".formatted(text(info, "javaVersion"), text(info, "javaVendor")),
                    "OS:     %s %s %s".formatted(text(info, "osName"), text(info, "osVersion"), text(info, "osArch")) };
        }

        private static String text(ObjectValue info, String key) {
            val value = info.get(key);
            if (value instanceof TextValue(String text)) {
                return text;
            }
            return UNKNOWN;
        }

    }

}
