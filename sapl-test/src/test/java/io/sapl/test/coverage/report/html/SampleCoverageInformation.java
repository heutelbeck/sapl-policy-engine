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
package io.sapl.test.coverage.report.html;

import static io.sapl.test.coverage.CoverageItemFixtures.conditionHit;
import static io.sapl.test.coverage.CoverageItemFixtures.forExpressionHit;
import java.util.List;

import io.sapl.api.coverage.PolicyCoverageData;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Provides sample PolicyCoverageData for tests.
 */
@UtilityClass
class SampleCoverageInformation {

    private static final String POLICY_SOURCE = """
            import test.upper as uppies

            set "testPolicies"
            priority permit or deny

            policy "policy 1"
            permit
                action == "read"
                subject.<test.upper> == "WILLI";
                var test = 1;
                time.dayOfWeekFrom(<time.now>) =~ "MONDAY|TUESDAY|WEDNESDAY|THURSDAY|FRIDAY|SATURDAY|SUNDAY";
            """;

    /**
     * Returns sample coverage data for testing HTML report generation.
     */
    static List<PolicyCoverageData> policies() {
        val policy = new PolicyCoverageData("policy_1.sapl", POLICY_SOURCE, "set");

        forExpressionHit(policy, true);

        conditionHit(policy, 10, 10, 0, 0, true);
        conditionHit(policy, 10, 10, 0, 0, false);

        conditionHit(policy, 12, 12, 0, 0, true);

        return List.of(policy);
    }

}
