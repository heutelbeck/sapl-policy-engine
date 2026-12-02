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
package io.sapl.pdp.interceptors;

import io.sapl.api.attributes.AttributeFinderInvocation;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.PolicySetVoterMetadata;
import io.sapl.compiler.document.AttributeContribution;
import io.sapl.compiler.document.TracedVote;
import io.sapl.compiler.document.Vote;
import lombok.val;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A flattened summary of a decision for logging and auditing. Each
 * contributing document appears as its own entry with the attribute
 * reads referenced from that document's source.
 *
 * @param timestamp the emit timestamp of the decision
 * @param subscriptionId the subscription identifier
 * @param authorizationSubscription the authorization subscription
 * that was evaluated
 * @param decision the final authorization decision
 * @param obligations obligations from the decision
 * @param advice advice from the decision
 * @param resource resource transformation, if any
 * @param voterName name of the top-level voter
 * @param pdpId the PDP identifier
 * @param configurationId the configuration identifier
 * @param algorithm combining algorithm, for policy sets
 * @param contributingDocuments the contributing documents in evaluation
 * order, flattened, each carrying its own attribute reads
 * @param errors errors encountered during evaluation
 */
public record VoteReport(
        Instant timestamp,
        String subscriptionId,
        AuthorizationSubscription authorizationSubscription,
        Decision decision,
        ArrayValue obligations,
        ArrayValue advice,
        Value resource,
        String voterName,
        String pdpId,
        String configurationId,
        CombiningAlgorithm algorithm,
        List<ContributingDocument> contributingDocuments,
        List<ErrorValue> errors) {

    /**
     * The rendered configuration id when a report reaches this layer without
     * its provenance anchor. Contains whitespace, which the configuration id
     * rules forbid, so it can never collide with a real id. Reporting is
     * observability infrastructure and never refuses to report. Monitoring on
     * this sentinel is the enforcement signal, while the fail-fast guarantees
     * live upstream at configuration load and voter compilation.
     */
    public static final String MISSING_CONFIGURATION_ID = "MISSING CONFIGURATION ID";

    /**
     * Renders a missing provenance anchor as the explicit sentinel instead of
     * refusing to report: a dropped report is the worst audit failure.
     */
    public VoteReport {
        if (configurationId == null || configurationId.isBlank()) {
            configurationId = MISSING_CONFIGURATION_ID;
        }
    }

    /**
     * Extracts a concise report from a {@link TracedVote}.
     */
    public static VoteReport from(TracedVote tracedVote, String subscriptionId,
            AuthorizationSubscription authorizationSubscription) {
        val vote  = tracedVote.vote();
        val authz = vote.authorizationDecision();
        val voter = vote.voter();

        CombiningAlgorithm algorithm = null;
        if (voter instanceof PolicySetVoterMetadata psm) {
            algorithm = psm.combiningAlgorithm();
        }

        val documents = collectContributingDocuments(vote, tracedVote.attributeDependencies(),
                tracedVote.readAttributeBindings());
        return new VoteReport(tracedVote.timestamp(), subscriptionId, authorizationSubscription, authz.decision(),
                authz.obligations(), authz.advice(), authz.resource(), voter.name(), voter.pdpId(),
                voter.configurationId(), algorithm, documents, vote.errors());
    }

    private static List<ContributingDocument> collectContributingDocuments(Vote vote,
            Map<AttributeFinderInvocation, List<Occurrence>> attributeDependencies,
            Map<AttributeFinderInvocation, AttributeBinding> readAttributeBindings) {
        val documents   = new ArrayList<ContributingDocument>();
        val rootSetName = vote.voter() instanceof PolicySetVoterMetadata ? vote.voter().name() : null;
        collectDocumentsRecursively(vote.contributingVotes(), rootSetName, attributeDependencies, readAttributeBindings,
                documents);
        return documents;
    }

    private static void collectDocumentsRecursively(List<Vote> votes, String enclosingSetName,
            Map<AttributeFinderInvocation, List<Occurrence>> attributeDependencies,
            Map<AttributeFinderInvocation, AttributeBinding> readAttributeBindings,
            List<ContributingDocument> accumulator) {
        for (val v : votes) {
            val isPolicySet = v.voter() instanceof PolicySetVoterMetadata;
            val name        = enclosingSetName == null || isPolicySet ? v.voter().name()
                    : enclosingSetName + "->" + v.voter().name();
            accumulator.add(new ContributingDocument(name, v.authorizationDecision().decision(), v.errors(),
                    attributesFor(name, attributeDependencies, readAttributeBindings)));
            val childSetName = isPolicySet ? v.voter().name() : enclosingSetName;
            collectDocumentsRecursively(v.contributingVotes(), childSetName, attributeDependencies,
                    readAttributeBindings, accumulator);
        }
    }

    private static List<AttributeContribution> attributesFor(String documentName,
            Map<AttributeFinderInvocation, List<Occurrence>> attributeDependencies,
            Map<AttributeFinderInvocation, AttributeBinding> readAttributeBindings) {
        val result = new ArrayList<AttributeContribution>();
        for (val entry : attributeDependencies.entrySet()) {
            val occurrencesInDocument = entry.getValue().stream()
                    .filter(occ -> documentName.equals(occ.location().documentName())).toList();
            val binding               = readAttributeBindings.get(entry.getKey());
            if (occurrencesInDocument.isEmpty() || binding == null) {
                continue;
            }
            result.add(new AttributeContribution(entry.getKey(), binding.value(), binding.timestamp(),
                    occurrencesInDocument));
        }
        return List.copyOf(result);
    }
}
