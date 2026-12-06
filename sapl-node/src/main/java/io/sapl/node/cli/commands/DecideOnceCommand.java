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

import io.sapl.node.cli.options.PdpOptions;
import io.sapl.node.cli.support.PdpSetup;
import io.sapl.node.cli.support.SubscriptionResolver;
import lombok.val;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import javax.net.ssl.SSLException;
import java.util.concurrent.Callable;

import static io.sapl.node.cli.support.PdpSetup.ERROR_EVALUATION_FAILED;
import static io.sapl.node.cli.support.PdpSetup.ERROR_REMOTE_CONNECTION;

/**
 * Evaluates a single authorization subscription against policies and prints the
 * decision as JSON to stdout.
 */
// @formatter:off
@Command(
    name = "decide-once",
    mixinStandardHelpOptions = true,
    header = "Evaluate a single authorization decision and print the result as JSON.",
    description = { """
        Evaluates the authorization subscription against policies once and
        prints the full decision to stdout as a JSON object containing the
        decision (PERMIT, DENY, SUSPEND, NOT_APPLICABLE, INDETERMINATE), any
        obligations, advice, and resource transformations. The JSON is compact
        by default; pass --pretty for an indented, human-readable form.

        By default, policies are loaded from ~/.sapl/. Use
        --dir for a different directory, --bundle for a bundle file, or
        --remote to query a running PDP server.
        """ },
    exitCodeListHeading = "%nExit Codes:%n",
    exitCodeList = {
        " 0:Decision printed successfully",
        " 1:Error during evaluation",
        " 2:Invalid command line"
    },
    footerHeading = "%nExamples:%n",
    footer = { """
          # Evaluate using local policies
          sapl decide-once --dir ./policies -s '"alice"' -a '"read"' -r '"doc"'

          # Read subscription from a JSON file
          sapl decide-once -f request.json --bundle policies.saplbundle

          # Read subscription from stdin
          echo '{"subject":"alice","action":"read","resource":"doc"}' | sapl decide-once -f -

          # Query a remote PDP server with a complex subject
          sapl decide-once --remote --token $SAPL_BEARER_TOKEN -s '{"role":"admin"}' -a '"write"' -r '"config"'

        See Also: sapl-check(1), sapl-decide(1)
        """ }
)
// @formatter:on
public class DecideOnceCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Mixin
    PdpOptions pdpOptions;

    @Option(names = "--pretty", description = "Indent the decision JSON for readability instead of compact single-line output.")
    boolean pretty;

    @Override
    public Integer call() {
        val      err   = spec.commandLine().getErr();
        val      out   = spec.commandLine().getOut();
        PdpSetup setup = null;
        try {
            setup = PdpSetup.open(pdpOptions, err);
            if (setup == null)
                return 1;
            val subscription = SubscriptionResolver.resolve(pdpOptions.subscriptionInput, setup.mapper());
            val decision     = setup.blocking().decideOnce(subscription);
            val json         = pretty ? setup.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(decision)
                    : setup.mapper().writeValueAsString(decision);
            out.println(json);
            return 0;
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return 1;
        } catch (SSLException e) {
            err.println(ERROR_REMOTE_CONNECTION.formatted(e.getMessage()));
            return 1;
        } catch (RuntimeException e) {
            err.println(ERROR_EVALUATION_FAILED.formatted(e.getMessage()));
            return 1;
        } finally {
            if (setup != null)
                setup.shutdown();
        }
    }

}
