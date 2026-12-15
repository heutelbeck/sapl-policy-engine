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
package io.sapl.schema;

import static java.lang.Integer.bitCount;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.util.Arrays.fill;
import static java.util.Collections.newSetFromMap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;

import lombok.val;

/**
 * Collects the paths a compiled schema describes, in schema order. A path is
 * listed once, however many schemas lead to it. Its proposal merges the kinds
 * of all of them and keeps the first description.
 * <p>
 * A field or an element is visited with all the schemas that its parent names
 * for it. They hold for it together. A member of a union is visited together
 * with the schemas that hold the union. Each such visit is one alternative
 * for the value at the path.
 * <p>
 * The kinds of a path are a superset of the kinds that a valid value can
 * have there. An alternative that allows a field or an element without
 * naming a schema for it leaves open what lies below. Every path below then
 * has every kind. A kind can be listed that only the combination of several
 * unions excludes.
 * <p>
 * The search takes one step at a time and ends at the first path that finds
 * no room. Its work follows the paths that are listed and the schemas that
 * hold for them, not the paths that the schema describes.
 */
final class Completion {
    /** The number of proposals that sets no limit. A list holds no more entries. */
    static final int NO_LIMIT = Integer.MAX_VALUE;

    private static final int ROOT_NODE = 0;

    // What schemas allow for a field or an element is given by the bits of the kinds and by the bits below.
    // No schema that is visited at the path says what lies below the value.
    private static final int OPEN_BELOW_BIT = Kind.ALL_BITS + 1;
    // The schemas name a node for the field or the element, so their visit takes it there.
    private static final int NODE_BIT = OPEN_BELOW_BIT << 1;
    // In one union of the schemas every member that the value can select names a node, so their visits cover
    // every value.
    private static final int NODES_OF_ALL_MEMBERS_BIT = OPEN_BELOW_BIT << 2;
    private static final int UNCONSTRAINED_BITS       = Kind.ALL_BITS | OPEN_BELOW_BIT;
    private static final int STRUCTURE_BITS           = Kind.OBJECT.bit() | Kind.ARRAY.bit();
    private static final int NOT_ASKED                = -1;
    // One count for each kind and one for OPEN_BELOW_BIT.
    private static final int COUNTED_BITS = bitCount(UNCONSTRAINED_BITS);

    private final List<Node>                                 nodes;
    private final int                                        maxProposals;
    private final List<Draft>                                drafts            = new ArrayList<>();
    private final ArrayDeque<OnStack>                        visits            = new ArrayDeque<>();
    private final Map<List<Integer>, SchemasHoldingTogether> schemasKept       = new HashMap<>();
    private final AllowedKinds                               allowedKinds      = new AllowedKinds();
    private final NodesForSameValue                          nodesForSameValue = new NodesForSameValue();
    // For pairs of nodes the most levels down to which the first one is known to say nothing beyond the second one,
    // and the fewest levels at which it is known to say more.
    private final Map<Long, Integer> levelsSayingNothingBeyond = new HashMap<>();
    private final Map<Long, Integer> levelsSayingMore          = new HashMap<>();
    private int                      stepsAndHoldersKept;
    private boolean                  truncated;
    // The kinds of each node as bits. Found when the node is first asked.
    private int @Nullable [] kindBitsOfNode;

    /**
     * Nodes together with the nodes that hold for the same value: the nodes
     * they refer to and the schemas of their allOf, and theirs in turn. The
     * visits of the same nodes share it.
     */
    private static final class SchemasHoldingTogether {
        // The steps of all these nodes in schema order, with the steps of a referenced node in the place of the
        // reference and those of a schema of allOf in the place of the keyword.
        private final List<Edge.Step> steps;
        private final List<Rule>      rules;
        private final int             kindBits;
        private final List<Rule>      rulesWithAdditionalProperties = new ArrayList<>();
        private final List<Rule>      rulesWithElements             = new ArrayList<>();
        private final int             mostPrefixElements;
        // The number of elements that maxItems of all the schemas allows.
        private final int     maxElementCount;
        private final boolean hasUnions;
        // For each field name the rules that list it. Found when several rules are first asked for a name.
        private @Nullable Map<String, List<Rule>> rulesListingField;
        // For each field name the nodes of the steps to it in schema order. Found when several rules are first asked
        // for a name.
        private @Nullable Map<String, List<Integer>> nodesOfFieldSteps;
        // Found when a visit first asks for the kinds below the value.
        private @Nullable MembersOfUnions membersOfUnions;
        private int                       allowedForOtherFields = NOT_ASKED;
        // The number of steps and of holders of unions below them, which measures what the schemas keep.
        private int stepsAndHolders;
        private int visitsUnderWay;

        SchemasHoldingTogether(List<Edge.Step> steps, List<Rule> rules, int kindBits) {
            this.steps           = steps;
            this.rules           = rules;
            this.kindBits        = kindBits;
            this.stepsAndHolders = steps.size();
            var mostPrefixElementsOfRule = 0;
            var maxElementCountOfRules   = Integer.MAX_VALUE;
            var anyUnion                 = false;
            for (val rule : rules) {
                if (rule.fields().additionalPropertiesNode() != Node.NO_NODE) {
                    rulesWithAdditionalProperties.add(rule);
                }
                if (!rule.elements().isEmpty()) {
                    rulesWithElements.add(rule);
                }
                mostPrefixElementsOfRule  = max(mostPrefixElementsOfRule, rule.elements().prefixItemNodes().size());
                maxElementCountOfRules    = min(maxElementCountOfRules, rule.elements().maxElementCount());
                anyUnion                 |= rule.unions().length > 0;
            }
            this.mostPrefixElements = mostPrefixElementsOfRule;
            this.maxElementCount    = maxElementCountOfRules;
            this.hasUnions          = anyUnion;
        }

        boolean allows(Kind kind) {
            return (kindBits & kind.bit()) != 0;
        }

        /** @return whether maxItems of every schema allows an element at this position */
        boolean allowsElementAt(int position) {
            return position < maxElementCount;
        }

        /**
         * Hands out the nodes that the schemas name for a field: the node of
         * each schema that lists the name, and additionalProperties of each
         * schema that does not.
         *
         * @param name the name, or null for a field that no schema lists
         * @return whether one of the schemas lists the name
         */
        boolean forEachNodeOfField(@Nullable String name, IntConsumer consumer) {
            var listed = false;
            if (name != null) {
                // The steps give the nodes in schema order. The rules then add any node that no step names.
                for (val node : nodesOfFieldStepsTo(name)) {
                    consumer.accept(node);
                }
                for (val rule : rulesThatCanList(name)) {
                    listed |= handOutNodeOfListedField(rule, name, consumer);
                }
            }
            for (val rule : rulesWithAdditionalProperties) {
                if (name == null || !rule.fields().fieldConstraints().containsKey(name)) {
                    consumer.accept(rule.fields().additionalPropertiesNode());
                }
            }
            return listed;
        }

        private static boolean handOutNodeOfListedField(Rule rule, String name, IntConsumer consumer) {
            val constraint = rule.fields().fieldConstraints().get(name);
            if (constraint == null) {
                return false;
            }
            if (constraint.node() != Node.NO_NODE) {
                consumer.accept(constraint.node());
            }
            return true;
        }

        private List<Integer> nodesOfFieldStepsTo(String name) {
            // A schema that holds alone gives its nodes in schema order already.
            if (rules.size() == 1) {
                return List.of();
            }
            var nodesOfField = nodesOfFieldSteps;
            if (nodesOfField == null) {
                nodesOfField = new HashMap<>();
                for (val step : steps) {
                    if (step instanceof Edge.Field(var fieldName, var node) && node != Node.NO_NODE) {
                        nodesOfField.computeIfAbsent(fieldName, ignored -> new ArrayList<>(1)).add(node);
                    }
                }
                nodesOfFieldSteps = nodesOfField;
            }
            return nodesOfField.getOrDefault(name, List.of());
        }

        private List<Rule> rulesThatCanList(String name) {
            // Most schemas hold alone.
            if (rules.size() == 1) {
                return rules;
            }
            var listing = rulesListingField;
            if (listing == null) {
                listing = new HashMap<>();
                for (val rule : rules) {
                    for (val listedName : rule.fields().fieldConstraints().keySet()) {
                        listing.computeIfAbsent(listedName, ignored -> new ArrayList<>(1)).add(rule);
                    }
                }
                rulesListingField = listing;
            }
            return listing.getOrDefault(name, List.of());
        }

        boolean lists(String name) {
            for (val rule : rulesThatCanList(name)) {
                if (rule.fields().fieldConstraints().containsKey(name)) {
                    return true;
                }
            }
            return false;
        }

        /** @return the node of the first step to the field that names one, or NO_NODE */
        int firstNodeOfField(String name) {
            if (rules.size() == 1) {
                return rules.getFirst().fields().propertyNodes().getOrDefault(name, Node.NO_NODE);
            }
            val nodesOfField = nodesOfFieldStepsTo(name);
            return nodesOfField.isEmpty() ? Node.NO_NODE : nodesOfField.getFirst();
        }

        /** @return whether the schemas constrain nothing but the kinds of the value and the fields they list */
        boolean constrainOnlyListedFields() {
            return !hasUnions && rulesWithAdditionalProperties.isEmpty() && rulesWithElements.isEmpty()
                    && maxElementCount == Integer.MAX_VALUE && steps.stream().allMatch(Edge.Field.class::isInstance);
        }

        boolean namesElementAt(int position) {
            for (val rule : rulesWithElements) {
                if (rule.elements().nodeOfElement(position) != Node.NO_NODE) {
                    return true;
                }
            }
            return false;
        }

        /** Hands out the nodes that the schemas name for the element at a position. */
        void forEachNodeOfElement(int position, IntConsumer consumer) {
            for (val rule : rulesWithElements) {
                val node = rule.elements().nodeOfElement(position);
                if (node != Node.NO_NODE) {
                    consumer.accept(node);
                }
            }
        }

        /** @return what the schemas allow for a field that none of them lists, found when first asked */
        int allowedForOtherFields(IntSupplier whenFirstAsked) {
            if (allowedForOtherFields == NOT_ASKED) {
                allowedForOtherFields = whenFirstAsked.getAsInt();
            }
            return allowedForOtherFields;
        }

        void startVisit() {
            visitsUnderWay++;
        }

        /** @return whether no visit uses the schemas any longer */
        boolean endVisit() {
            visitsUnderWay--;
            return visitsUnderWay == 0;
        }
    }

    /**
     * Schemas with the members of their unions that allow an object or an
     * array.
     */
    private static final class HolderOfUnions {
        private final SchemasHoldingTogether schemas;
        // For each union the places of its members in the order of all holders.
        private final List<int[]> objectMembersOfUnion = new ArrayList<>();
        private final List<int[]> arrayMembersOfUnion  = new ArrayList<>();
        // What the nodes of the schemas themselves allow for a field that the schemas do not list.
        private final int allowedForUnlistedField;

        HolderOfUnions(SchemasHoldingTogether schemas, int allowedForUnlistedField) {
            this.schemas                 = schemas;
            this.allowedForUnlistedField = allowedForUnlistedField;
        }
    }

    /**
     * The schemas of a visit, the members of their unions, the members of the
     * unions of these members and so on. A member is given once, before every
     * holder of a union it belongs to, and the schemas of the visit are last.
     * What the schemas allow below a value is found by going through the
     * holders in this order.
     */
    private static final class MembersOfUnions {
        private final List<HolderOfUnions>  membersBeforeHolders;
        private final Map<Integer, Integer> placeOfMember;
        private final int                   mostPrefixElements;
        // What each holder allows for the field or the element that is asked about.
        private final int[] allowedByHolder;
        // For each field name the places of the holders whose own schemas list it, in ascending order. Found when
        // a field is first asked about.
        private @Nullable Map<String, List<Integer>> placesOfHoldersListingField;

        MembersOfUnions(List<HolderOfUnions> membersBeforeHolders, Map<Integer, Integer> placeOfMember) {
            this.membersBeforeHolders = membersBeforeHolders;
            this.placeOfMember        = placeOfMember;
            this.allowedByHolder      = new int[membersBeforeHolders.size()];
            var mostPrefixElementsOfHolder = 0;
            for (val holder : membersBeforeHolders) {
                mostPrefixElementsOfHolder = max(mostPrefixElementsOfHolder, holder.schemas.mostPrefixElements);
            }
            this.mostPrefixElements = mostPrefixElementsOfHolder;
        }

        /**
         * @return the holder of the unions of the member, or null if the member
         * allows neither objects nor arrays
         */
        @Nullable
        HolderOfUnions holderOfUnionsOf(int member) {
            val place = placeOfMember.get(member);
            return place == null ? null : membersBeforeHolders.get(place);
        }

        List<Integer> placesOfHoldersListing(String name) {
            var places = placesOfHoldersListingField;
            if (places == null) {
                places = new HashMap<>();
                for (var place = 0; place < membersBeforeHolders.size(); place++) {
                    for (val rule : membersBeforeHolders.get(place).schemas.rules) {
                        addPlaceOfHolderListing(rule.fields().fieldConstraints().keySet(), place, places);
                    }
                }
                placesOfHoldersListingField = places;
            }
            return places.getOrDefault(name, List.of());
        }

        // Several rules of one holder can list the same name. Its place is noted once.
        private static void addPlaceOfHolderListing(Set<String> names, int place, Map<String, List<Integer>> places) {
            for (val name : names) {
                val placesOfName = places.computeIfAbsent(name, ignored -> new ArrayList<>(1));
                if (placesOfName.isEmpty() || placesOfName.getLast() != place) {
                    placesOfName.add(place);
                }
            }
        }
    }

    /** A holder whose members are not all in the order yet. */
    private static final class UnfinishedHolder {
        private final int            member;
        private final HolderOfUnions holder;
        // For each union of the holder its members that allow an object or an array.
        private final List<List<Integer>> membersOfUnion;
        private int                       union;
        private int                       memberOfUnion;

        UnfinishedHolder(int member, HolderOfUnions holder, List<List<Integer>> membersOfUnion) {
            this.member         = member;
            this.holder         = holder;
            this.membersOfUnion = membersOfUnion;
        }

        /** @return the next member of the unions of the holder, or NO_NODE behind the last one */
        int nextMember() {
            while (union < membersOfUnion.size()) {
                val members = membersOfUnion.get(union);
                if (memberOfUnion < members.size()) {
                    return members.get(memberOfUnion++);
                }
                union++;
                memberOfUnion = 0;
            }
            return Node.NO_NODE;
        }
    }

    /** Gathers the kinds that all nodes for one field or element allow. */
    private final class AllowedKinds implements IntConsumer {
        private int     kindBits;
        private boolean anyNode;

        void startOver() {
            kindBits = Kind.ALL_BITS;
            anyNode  = false;
        }

        @Override
        public void accept(int node) {
            kindBits &= kindBitsOf(node);
            anyNode   = true;
        }
    }

    /** Gathers the nodes for one field or element, each one once and in the order they are named. */
    private final class NodesForSameValue implements IntConsumer {
        // Most fields and elements have one node, which needs no set.
        private int                              first = Node.NO_NODE;
        private @Nullable LinkedHashSet<Integer> all;

        @Override
        public void accept(int node) {
            val nodeOfValue = nodeSayingTheSameAs(node);
            var known       = all;
            if (known != null) {
                known.add(nodeOfValue);
            } else if (first == Node.NO_NODE) {
                first = nodeOfValue;
            } else if (first != nodeOfValue) {
                known = new LinkedHashSet<>();
                known.add(first);
                known.add(nodeOfValue);
                all = known;
            }
        }

        List<Integer> takeAll() {
            val known = all;
            val taken = known != null ? List.copyOf(known) : nodesOf(first);
            first = Node.NO_NODE;
            all   = null;
            return taken;
        }

        private static List<Integer> nodesOf(int node) {
            return node == Node.NO_NODE ? List.of() : List.of(node);
        }
    }

    /** A visit under way, or a visit that gathers its schemas only when the search reaches it. */
    private sealed interface OnStack permits Visit, PlannedVisit {
    }

    private sealed interface PlannedVisit extends OnStack permits PlannedPathVisit, PlannedMemberVisit {
    }

    private record PlannedPathVisit(Draft draft, List<Integer> nodes, int remainingLevels) implements PlannedVisit {}

    private record PlannedMemberVisit(Visit holder, List<Integer> member) implements PlannedVisit {}

    /** Whether a node says nothing beyond another one down to the given levels below their value. */
    private record Comparison(int node, int other, int levels) {}

    /**
     * Schemas that are visited from a path. The visit hands out their steps
     * one at a time.
     */
    private static final class Visit implements OnStack {
        private final Draft                  draft;
        private final List<Integer>          nodes;
        private final SchemasHoldingTogether schemas;
        // How many fields or elements a path may still add.
        private final int remainingLevels;
        // The visit of the schemas that a field or an element led to. A member of a union is visited for the
        // schemas that hold its union, directly or through other members. These say together with the member what
        // lies below the value.
        private final Visit alternative;
        // The member whose union this member belongs to, or null if the alternative holds the union. Its schemas hold
        // together with the schemas of this member.
        private final @Nullable Visit memberAbove;
        // The first visit of the schemas from the path counts as an alternative for the value there. What it
        // allows for fields it does not list is found when a field below the path is listed or the visit is left.
        private final boolean countsAsAlternative;
        private boolean       tookElement;
        // The listings of the fields that this alternative lists while it allows something for fields it does not
        // list. Null as long as there is none.
        private @Nullable List<Listing> listingsOfFields;
        // The positions whose elements this visit took. Many schemas for one value name the same position.
        private @Nullable BitSet positionsTaken;
        private boolean          tookEveryPosition;
        private int              nextStep;
        // A member that allows fields through additionalProperties constrains the fields that the schemas of the
        // alternative and of the member above list. It takes these after its own steps.
        private final List<List<Edge.Step>> stepsAbove;
        private int                         nextStepsAbove;
        private int                         nextStepAbove;

        Visit(Draft draft,
                List<Integer> nodes,
                SchemasHoldingTogether schemas,
                int remainingLevels,
                boolean countsAsAlternative) {
            this.draft               = draft;
            this.nodes               = nodes;
            this.schemas             = schemas;
            this.remainingLevels     = remainingLevels;
            this.alternative         = this;
            this.memberAbove         = null;
            this.countsAsAlternative = countsAsAlternative;
            this.stepsAbove          = List.of();
        }

        Visit(Visit holder, List<Integer> member, SchemasHoldingTogether schemas) {
            this.draft               = holder.draft;
            this.nodes               = member;
            this.schemas             = schemas;
            this.remainingLevels     = holder.remainingLevels;
            this.alternative         = holder.alternative;
            this.memberAbove         = holder.isOfMember() ? holder : null;
            this.countsAsAlternative = false;
            this.stepsAbove          = stepsAbove(schemas, alternative, memberAbove);
        }

        private static List<List<Edge.Step>> stepsAbove(SchemasHoldingTogether schemas, Visit alternative,
                @Nullable Visit memberAbove) {
            if (schemas.rulesWithAdditionalProperties.isEmpty()) {
                return List.of();
            }
            if (memberAbove == null) {
                return List.of(alternative.schemas.steps);
            }
            return List.of(alternative.schemas.steps, memberAbove.schemas.steps);
        }

        boolean isOfMember() {
            return alternative != this;
        }

        void noteListingOfField(Listing listing) {
            var listings = listingsOfFields;
            if (listings == null) {
                listings         = new ArrayList<>();
                listingsOfFields = listings;
            }
            listings.add(listing);
        }

        /** @return the positions that the step to a position leads to and that this visit did not take yet */
        IntStream positionsToTake(int position, int mostPrefixElements) {
            if (tookEveryPosition) {
                return IntStream.empty();
            }
            var taken = positionsTaken;
            if (taken == null) {
                taken          = new BitSet();
                positionsTaken = taken;
            }
            val alreadyTaken = taken;
            if (position == Edge.Element.REMAINING) {
                tookEveryPosition = true;
                // The visits of the positions go on a stack, so the last position comes first.
                return IntStream.iterate(mostPrefixElements, each -> each >= 0, each -> each - 1)
                        .filter(each -> !alreadyTaken.get(each));
            }
            if (alreadyTaken.get(position)) {
                return IntStream.empty();
            }
            alreadyTaken.set(position);
            return IntStream.of(position);
        }

        boolean hasNextStep() {
            if (nextStep < schemas.steps.size()) {
                return true;
            }
            while (nextStepsAbove < stepsAbove.size()) {
                val steps = stepsAbove.get(nextStepsAbove);
                while (nextStepAbove < steps.size() && !(steps.get(nextStepAbove) instanceof Edge.Field)) {
                    nextStepAbove++;
                }
                if (nextStepAbove < steps.size()) {
                    return true;
                }
                nextStepsAbove++;
                nextStepAbove = 0;
            }
            return false;
        }

        Edge.Step takeNextStep() {
            if (nextStep < schemas.steps.size()) {
                return schemas.steps.get(nextStep++);
            }
            return stepsAbove.get(nextStepsAbove).get(nextStepAbove++);
        }
    }

    /**
     * Finds the draft of a path by the text of the path. A field named "a.b"
     * and a field "b" below a field "a" have the same text in the editor and
     * share one draft.
     */
    private static final class ProposalPathIndex {
        private final Map<Character, ProposalPathIndex> continuations = new HashMap<>();
        private @Nullable Draft                         draft;

        ProposalPathIndex append(String segment) {
            var current = this;
            for (var index = 0; index < segment.length(); index++) {
                current = current.continuations.computeIfAbsent(segment.charAt(index),
                        ignored -> new ProposalPathIndex());
            }
            return current;
        }

        /** @return the draft of the path that the segment leads to, or null if no such path is listed */
        @Nullable
        Draft find(String segment) {
            var current = this;
            for (var index = 0; index < segment.length() && current != null; index++) {
                current = current.continuations.get(segment.charAt(index));
            }
            return current == null ? null : current.draft;
        }
    }

    /**
     * Schemas as a path reaches them.
     *
     * @param nodes the nodes that a field or an element led to
     * @param memberAbove NO_NODE, or the member that holds the union of the
     * member. Its nodes hold together with those of the member.
     * @param member NO_NODE, or a member of a union that is visited together
     * with these nodes. The nodes say with the member what lies below the
     * value, so the same member with other nodes is another case.
     */
    private record ReachedSchemas(List<Integer> nodes, int memberAbove, int member) {}

    /**
     * How a path is listed from the path above it. Paths with the same text
     * can lie below different paths.
     */
    private static final class Listing {
        private final Draft   parent;
        private final boolean ofElement;
        // For each kind and for OPEN_BELOW_BIT the number of alternatives at the parent that list the field, were
        // visited to their end and allow that for fields they do not list. What they allow for other fields does not
        // hold for this one. Null as long as nothing was counted.
        private int @Nullable [] listingAlternativesAllowingForOtherFields;
        private @Nullable Visit  lastVisit;
        private @Nullable Visit  lastAlternative;
        private boolean          lastAlternativeLeavesFieldToMembers;

        Listing(Draft parent, boolean ofElement) {
            this.parent    = parent;
            this.ofElement = ofElement;
        }
    }

    /** The proposal of one path while schemas that lead to it are still found. */
    private static final class Draft {
        private final EditorPath        path;
        private final ProposalPathIndex pathIndex;
        private final List<Listing>     listings = new ArrayList<>(1);
        // Null as long as no visit of schemas from the path was planned.
        private @Nullable Map<ReachedSchemas, Integer> greatestRemainingLevels;
        // The nodes that the visits from the path started with. Null as long as no visit started.
        private @Nullable Map<List<Integer>, Integer> greatestRemainingLevelsOfVisitedNodes;
        // For each kind and for OPEN_BELOW_BIT the number of alternatives at this path that allow it for fields
        // they do not list. Null as long as nothing was counted.
        private int @Nullable [] alternativesAllowingForOtherFields;
        // Whether an alternative at this path allows elements that none of its schemas names.
        private boolean          allowsUnnamedElements;
        private int              allowed;
        private @Nullable String description;

        Draft(EditorPath path, ProposalPathIndex pathIndex) {
            this.path      = path;
            this.pathIndex = pathIndex;
        }

        Listing listingFrom(Draft parent, boolean ofElement) {
            for (val listing : listings) {
                if (listing.parent == parent) {
                    return listing;
                }
            }
            val listing = new Listing(parent, ofElement);
            listings.add(listing);
            return listing;
        }

        void allowUnnamedElements() {
            allowsUnnamedElements = true;
        }

        // An element that no schema names has every kind, and nothing says what lies below it.
        private int allowedForUnnamedElements() {
            return allowsUnnamedElements ? UNCONSTRAINED_BITS : 0;
        }

        void describe(@Nullable String furtherDescription) {
            if (description == null) {
                description = furtherDescription;
            }
        }

        /**
         * Notes that the schemas are visited from this path with the given
         * levels.
         *
         * @return false if a visit of the schemas from this path with as many
         * levels was already planned. That ends recursion through unions and
         * references.
         */
        boolean needsVisit(ReachedSchemas reached, int remainingLevels) {
            var levels = greatestRemainingLevels;
            if (levels == null) {
                levels                  = new HashMap<>();
                greatestRemainingLevels = levels;
            }
            return raisesGreatestLevels(levels, reached, remainingLevels);
        }

        boolean wasVisitedWith(List<Integer> nodesToVisit) {
            val levels = greatestRemainingLevelsOfVisitedNodes;
            return levels != null && levels.containsKey(nodesToVisit);
        }

        /**
         * Notes that the nodes are visited from this path with the given
         * levels.
         *
         * @return false if the nodes were already visited from this path with
         * as many levels
         */
        boolean startsVisitWith(List<Integer> nodesToVisit, int remainingLevels) {
            var levels = greatestRemainingLevelsOfVisitedNodes;
            if (levels == null) {
                levels                                = new HashMap<>();
                greatestRemainingLevelsOfVisitedNodes = levels;
            }
            return raisesGreatestLevels(levels, nodesToVisit, remainingLevels);
        }

        private static <T> boolean raisesGreatestLevels(Map<T, Integer> greatestLevels, T visited,
                int remainingLevels) {
            if (greatestLevels.getOrDefault(visited, 0) >= remainingLevels) {
                return false;
            }
            greatestLevels.put(visited, remainingLevels);
            return true;
        }

        /**
         * Adds what the alternatives at the paths above allow for this path
         * without listing it, and every kind if one of these paths is open
         * below.
         *
         * @return whether that added something
         */
        boolean takeOverFromPathsAbove() {
            var all = allowed;
            for (val listing : listings) {
                val parent = listing.parent;
                if ((parent.allowed & OPEN_BELOW_BIT) != 0) {
                    all |= UNCONSTRAINED_BITS;
                } else if (listing.ofElement) {
                    all |= parent.allowedForUnnamedElements();
                } else {
                    all |= allowedForOtherFieldsBy(parent.alternativesAllowingForOtherFields,
                            listing.listingAlternativesAllowingForOtherFields);
                }
            }
            val changed = all != allowed;
            allowed = all;
            return changed;
        }

        private static int allowedForOtherFieldsBy(int @Nullable [] alternativesAllowing,
                int @Nullable [] listingAlternativesAllowing) {
            if (alternativesAllowing == null) {
                return 0;
            }
            var allowedBits = 0;
            for (var bit = 0; bit < alternativesAllowing.length; bit++) {
                val listingAlternatives = listingAlternativesAllowing == null ? 0 : listingAlternativesAllowing[bit];
                if (alternativesAllowing[bit] > listingAlternatives) {
                    allowedBits |= 1 << bit;
                }
            }
            return allowedBits;
        }

        Proposal proposal() {
            return new Proposal(path, Kind.ofBits(allowed & Kind.ALL_BITS), description);
        }
    }

    Completion(List<Node> nodes, int maxProposals) {
        this.nodes        = nodes;
        this.maxProposals = maxProposals;
    }

    Proposals collect(String pathPrefix, int maxPathDepthLevels) {
        val start = new Draft(EditorPath.startingWith(pathPrefix), new ProposalPathIndex());
        visit(start, List.of(nodeSayingTheSameAs(ROOT_NODE)), maxPathDepthLevels);
        while (!visits.isEmpty() && !truncated) {
            switch (visits.peek()) {
            case PlannedVisit planned                 -> {
                visits.pop();
                start(planned);
            }
            case Visit visit when visit.hasNextStep() -> take(visit.takeNextStep(), visit);
            case Visit visit                          -> {
                visits.pop();
                leave(visit);
            }
            }
        }
        // A path can lie below a path with the same text as one that was found after it, so the paths are gone
        // through until nothing is added.
        var added = true;
        while (added) {
            added = false;
            for (val draft : drafts) {
                added |= draft.takeOverFromPathsAbove();
            }
        }
        return new Proposals(drafts.stream().map(Draft::proposal).toList(), truncated);
    }

    /**
     * Visits the schemas that a field or an element leads to, unless that was
     * planned already from the path with as many levels.
     */
    private void visit(Draft draft, List<Integer> nodesOfValue, int remainingLevels) {
        if (remainingLevels > 0
                && draft.needsVisit(new ReachedSchemas(nodesOfValue, Node.NO_NODE, Node.NO_NODE), remainingLevels)) {
            visits.push(new PlannedPathVisit(draft, nodesOfValue, remainingLevels));
        }
    }

    /** Visits a member of a union of the holder. It describes the same value as the path of the holder. */
    private void visitMember(Visit holder, int member) {
        val memberAlone = List.of(nodeSayingTheSameAs(member));
        val memberAbove = holder.isOfMember() ? holder.nodes.getFirst() : Node.NO_NODE;
        val reached     = new ReachedSchemas(holder.alternative.nodes, memberAbove, memberAlone.getFirst());
        if (holder.draft.needsVisit(reached, holder.remainingLevels)) {
            visits.push(new PlannedMemberVisit(holder, memberAlone));
        }
    }

    // A visit gathers its schemas when the search reaches it, so a search that ends early gathers none for the visits
    // still waiting.
    private void start(PlannedVisit planned) {
        switch (planned) {
        case PlannedPathVisit(var draft, var nodesOfValue, var remainingLevels) ->
            startVisit(draft, nodesOfValue, remainingLevels);
        case PlannedMemberVisit(var holder, var member)                         ->
            visits.push(new Visit(holder, member, startVisitOf(member)));
        }
    }

    /**
     * Visits the nodes that say something new, unless they were visited from
     * the path with as many levels already. Their first visit from the path
     * is counted as an alternative for the value there.
     */
    private void startVisit(Draft draft, List<Integer> nodesOfValue, int remainingLevels) {
        val nodesToVisit        = withoutNodesSayingNothingNew(nodesOfValue, remainingLevels);
        val countsAsAlternative = !draft.wasVisitedWith(nodesToVisit);
        if (draft.startsVisitWith(nodesToVisit, remainingLevels)) {
            visits.push(
                    new Visit(draft, nodesToVisit, startVisitOf(nodesToVisit), remainingLevels, countsAsAlternative));
        }
    }

    /**
     * Leaves out each node that says nothing beyond an earlier node of the
     * value down to the levels of the visit. The steps of the earlier node come
     * first and list every field of the left out node, so the visit lists the
     * same paths with the same kinds and descriptions without it.
     */
    private List<Integer> withoutNodesSayingNothingNew(List<Integer> nodesOfValue, int remainingLevels) {
        if (nodesOfValue.size() < 2) {
            return nodesOfValue;
        }
        val kept = new ArrayList<Integer>(nodesOfValue.size());
        for (val node : nodesOfValue) {
            if (kept.stream().noneMatch(earlier -> saysNothingBeyond(node, earlier, remainingLevels))) {
                kept.add(node);
            }
        }
        return kept.size() == nodesOfValue.size() ? nodesOfValue : List.copyOf(kept);
    }

    /**
     * Whether a node says nothing beyond another one down to the given levels
     * below their value. For the value itself it allows every kind that the
     * other one allows and has a description only if the other one has one.
     * Below the value it constrains nothing but fields that the other one
     * lists, and the node of each such field says nothing beyond the first
     * node that the other one names for it, one level less deep. The
     * comparisons are gone through without recursion, because the levels have
     * no limit.
     */
    private boolean saysNothingBeyond(int node, int other, int levels) {
        val pending  = new ArrayDeque<Comparison>();
        val compared = new HashMap<Long, Integer>();
        pending.push(new Comparison(node, other, levels));
        while (!pending.isEmpty()) {
            val comparison = pending.pop();
            val pair       = pairOf(comparison.node(), comparison.other());
            if (comparison.node() == comparison.other()
                    || levelsSayingNothingBeyond.getOrDefault(pair, -1) >= comparison.levels()
                    || compared.getOrDefault(pair, -1) >= comparison.levels()) {
                continue;
            }
            if (levelsSayingMore.getOrDefault(pair, Integer.MAX_VALUE) <= comparison.levels()
                    || !saysNothingBeyondAtFirstLevel(comparison, pending)) {
                levelsSayingMore.merge(pair, comparison.levels(), Math::min);
                levelsSayingMore.merge(pairOf(node, other), levels, Math::min);
                return false;
            }
            compared.put(pair, comparison.levels());
        }
        compared.forEach((pair, levelsCompared) -> levelsSayingNothingBeyond.merge(pair, levelsCompared, Math::max));
        return true;
    }

    // Adds the comparisons of the fields to the pending ones.
    private boolean saysNothingBeyondAtFirstLevel(Comparison comparison, ArrayDeque<Comparison> pending) {
        val node  = nodes.get(comparison.node());
        val other = nodes.get(comparison.other());
        if ((kindBitsOf(comparison.other()) & ~kindBitsOf(comparison.node())) != 0
                || node.description() != null && other.description() == null) {
            return false;
        }
        if (comparison.levels() == 0) {
            return true;
        }
        val schemas = schemasOf(comparison.node());
        if (!schemas.constrainOnlyListedFields()) {
            return false;
        }
        val otherSchemas = schemasOf(comparison.other());
        for (val step : schemas.steps) {
            val field = (Edge.Field) step;
            if (!otherSchemas.lists(field.name())) {
                return false;
            }
            if (field.node() != Node.NO_NODE) {
                val otherNode = otherSchemas.firstNodeOfField(field.name());
                if (otherNode == Node.NO_NODE) {
                    return false;
                }
                pending.push(new Comparison(nodeSayingTheSameAs(field.node()), nodeSayingTheSameAs(otherNode),
                        comparison.levels() - 1));
            }
        }
        return true;
    }

    private static long pairOf(int node, int other) {
        return (long) node << Integer.SIZE | other;
    }

    // A comparison keeps no schemas, so it takes those of a visit if there are any.
    private SchemasHoldingTogether schemasOf(int node) {
        val nodeAlone = List.of(node);
        val kept      = schemasKept.get(nodeAlone);
        return kept != null ? kept : schemasHoldingTogetherWith(nodeAlone);
    }

    /**
     * @return what the schemas of the alternative allow for fields that they
     * do not list. The schemas find it when first asked.
     */
    private int allowedForOtherFieldsOf(Visit alternative) {
        if (alternative.countsAsAlternative && alternative.schemas.allows(Kind.OBJECT)) {
            return allowedForOtherFields(alternative.schemas);
        }
        return 0;
    }

    /** @return the counts with one alternative more for each of the bits, or null if nothing was counted yet */
    private static int @Nullable [] countedIn(int @Nullable [] alternativesAllowing, int allowedBits) {
        if (allowedBits == 0) {
            return alternativesAllowing;
        }
        val counts = alternativesAllowing == null ? new int[COUNTED_BITS] : alternativesAllowing;
        for (var bit = 0; bit < counts.length; bit++) {
            if ((allowedBits & 1 << bit) != 0) {
                counts[bit]++;
            }
        }
        return counts;
    }

    private SchemasHoldingTogether startVisitOf(List<Integer> nodesOfValue) {
        val schemas = schemasKept.computeIfAbsent(nodesOfValue, this::schemasToKeepFor);
        schemas.startVisit();
        return schemas;
    }

    private SchemasHoldingTogether schemasToKeepFor(List<Integer> nodesOfValue) {
        val schemas = schemasHoldingTogetherWith(nodesOfValue);
        stepsAndHoldersKept += schemas.stepsAndHolders;
        return schemas;
    }

    private int kindBitsOf(int node) {
        var kindBits = kindBitsOfNode;
        if (kindBits == null) {
            kindBits = new int[nodes.size()];
            fill(kindBits, NOT_ASKED);
            kindBitsOfNode = kindBits;
        }
        if (kindBits[node] == NOT_ASKED) {
            kindBits[node] = Kind.bitsOf(nodes.get(node).kinds());
        }
        return kindBits[node];
    }

    /**
     * A node that only refers to another one says about a value what that
     * node says. Such nodes are visited as the node they refer to, so they
     * share its schemas.
     */
    private int nodeSayingTheSameAs(int node) {
        var current = node;
        while (onlyRefers(nodes.get(current))) {
            current = nodes.get(current).referencedNode();
        }
        return current;
    }

    // A node with a description of its own says more than the node it refers to.
    private boolean onlyRefers(Node node) {
        if (node.referencedNode() == Node.NO_NODE) {
            return false;
        }
        val referenced = nodes.get(node.referencedNode());
        return node.completionEdges().edges().isEmpty() && node.chain() == referenced.chain()
                && Objects.equals(node.description(), referenced.description());
    }

    // The schemas of nodes are kept for their next visit as long as all that are kept are no larger than the schema
    // has nodes. Beyond that only the visits under way keep them, so the storage follows the schema and the visits
    // under way.
    private void leave(Visit visit) {
        if (visit.countsAsAlternative) {
            // Only an alternative that was visited to its end counts for the fields at its path, those that it lists
            // and those that it does not list. An alternative that a limit cut short could have listed further fields.
            val allowedForOtherFields = allowedForOtherFieldsOf(visit);
            visit.draft.alternativesAllowingForOtherFields = countedIn(visit.draft.alternativesAllowingForOtherFields,
                    allowedForOtherFields);
            countAsListing(visit, allowedForOtherFields);
        }
        if (visit.countsAsAlternative && !visit.tookElement && visit.schemas.allows(Kind.ARRAY)
                && visit.schemas.allowsElementAt(0)) {
            // No schema of the alternative names an element, so it allows every element.
            visit.draft.allowUnnamedElements();
        }
        if (visit.schemas.endVisit() && stepsAndHoldersKept > nodes.size()) {
            schemasKept.remove(visit.nodes);
            stepsAndHoldersKept -= visit.schemas.stepsAndHolders;
        }
    }

    private static void countAsListing(Visit alternative, int allowedForOtherFields) {
        val listings = alternative.listingsOfFields;
        if (listings != null) {
            for (val listing : listings) {
                listing.listingAlternativesAllowingForOtherFields = countedIn(
                        listing.listingAlternativesAllowingForOtherFields, allowedForOtherFields);
            }
        }
    }

    private void take(Edge.Step step, Visit visit) {
        switch (step) {
        case Edge.Field(String name, int node)    -> takeField(visit, name, node);
        case Edge.Element(int node, int position) -> takeElement(visit, node, position);
        case Edge.Member(int node)                -> visitMember(visit, node);
        }
    }

    /**
     * Lists the path of a field and visits the schemas that hold for the
     * field together. The alternative says once what kinds the field has.
     */
    private void takeField(Visit visit, String name, int node) {
        val child = childOf(visit.draft, "." + escape(name));
        if (child == null) {
            return;
        }
        val listing = child.listingFrom(visit.draft, false);
        if (listing.lastVisit == visit) {
            // Many schemas for one value list the same name. The first step of the visit took the field.
            return;
        }
        listing.lastVisit = visit;
        val alternative         = visit.alternative;
        val listedByAlternative = alternative.schemas.forEachNodeOfField(name, nodesForSameValue);
        if (visit.isOfMember()) {
            if (visit.memberAbove != null) {
                visit.memberAbove.schemas.forEachNodeOfField(name, nodesForSameValue);
            }
            visit.schemas.forEachNodeOfField(name, nodesForSameValue);
        }
        val nodesOfValue = nodesForSameValue.takeAll();
        if (listing.lastAlternative != alternative) {
            // Schemas without a union are the whole alternative, so its nodes for the field are at hand.
            val allowed = alternative.schemas.hasUnions ? allowedForFieldWithUnions(alternative.schemas, name)
                    : allowedForField(listedByAlternative, nodesOfValue);
            child.allowed                               |= allowed & UNCONSTRAINED_BITS;
            listing.lastAlternative                      = alternative;
            listing.lastAlternativeLeavesFieldToMembers  = (allowed & NODES_OF_ALL_MEMBERS_BIT) != 0;
            if (allowedForOtherFieldsOf(alternative) != 0) {
                alternative.noteListingOfField(listing);
            }
        }
        val leftToMembers = visit.isOfMember() ? leavesFieldToOwnMembers(visit, name)
                : listing.lastAlternativeLeavesFieldToMembers;
        visitChild(visit, child, node, nodesOfValue, leftToMembers);
    }

    /**
     * Lists the path of the elements and visits the schemas that hold
     * together for the element at the position. The step to the remaining
     * elements stands for every position, because another schema can name
     * prefix elements where this one names none.
     */
    private void takeElement(Visit visit, int node, int position) {
        if (!allowsElementAt(visit, 0)) {
            return;
        }
        val child = childOf(visit.draft, "[]");
        if (child == null) {
            return;
        }
        child.listingFrom(visit.draft, true);
        val alternative = visit.alternative;
        alternative.tookElement = true;
        if (node != Node.NO_NODE) {
            child.describe(nodes.get(node).description());
        }
        visit.positionsToTake(position, mostPrefixElementsBelow(alternative.schemas))
                .forEach(positionToTake -> takeElementAt(positionToTake, visit, child));
    }

    private void takeElementAt(int position, Visit visit, Draft child) {
        if (!allowsElementAt(visit, position)) {
            return;
        }
        val alternative = visit.alternative;
        val allowed     = alternative.schemas.hasUnions ? allowedForElementWithUnions(alternative.schemas, position)
                : allowedForElement(alternative.schemas, position);
        child.allowed |= allowed & UNCONSTRAINED_BITS;
        alternative.schemas.forEachNodeOfElement(position, nodesForSameValue);
        if (visit.isOfMember()) {
            if (visit.memberAbove != null) {
                visit.memberAbove.schemas.forEachNodeOfElement(position, nodesForSameValue);
            }
            visit.schemas.forEachNodeOfElement(position, nodesForSameValue);
        }
        // A member that names no node for the element adds none to those of the visit that holds its union. That
        // visit takes them, or every member of one of its unions takes the element with them.
        val leftToMembers = visit.isOfMember()
                ? !visit.schemas.namesElementAt(position) || leavesElementToOwnMembers(visit, position)
                : (allowed & NODES_OF_ALL_MEMBERS_BIT) != 0;
        visitChild(visit, child, Node.NO_NODE, nodesForSameValue.takeAll(), leftToMembers);
    }

    // maxItems of the schemas of the alternative or of the member can end the elements before the position.
    private static boolean allowsElementAt(Visit visit, int position) {
        return visit.alternative.schemas.allowsElementAt(position) && visit.schemas.allowsElementAt(position);
    }

    /**
     * A member leaves a field to the members of one of its own unions if
     * each of them names a node for it. Their visits take the field with the
     * nodes of this member. A member whose union has no object member allows
     * no object, so the union that holds it leaves it out of what a field
     * allows.
     */
    private boolean leavesFieldToOwnMembers(Visit member, String name) {
        val membersOfUnions = membersOfUnionsOf(member.alternative.schemas);
        val holder          = membersOfUnions.holderOfUnionsOf(member.nodes.getFirst());
        if (holder == null) {
            return false;
        }
        for (val places : holder.objectMembersOfUnion) {
            if (everyMemberNames(membersOfUnions, places, name)) {
                return true;
            }
        }
        return false;
    }

    private boolean everyMemberNames(MembersOfUnions membersOfUnions, int[] places, String name) {
        for (val place : places) {
            allowedKinds.startOver();
            membersOfUnions.membersBeforeHolders.get(place).schemas.forEachNodeOfField(name, allowedKinds);
            if (!allowedKinds.anyNode) {
                return false;
            }
        }
        return true;
    }

    private boolean leavesElementToOwnMembers(Visit member, int position) {
        val membersOfUnions = membersOfUnionsOf(member.alternative.schemas);
        val holder          = membersOfUnions.holderOfUnionsOf(member.nodes.getFirst());
        if (holder == null) {
            return false;
        }
        for (val places : holder.arrayMembersOfUnion) {
            if (everyMemberNamesElementAt(membersOfUnions, places, position)) {
                return true;
            }
        }
        return false;
    }

    private static boolean everyMemberNamesElementAt(MembersOfUnions membersOfUnions, int[] places, int position) {
        for (val place : places) {
            if (!membersOfUnions.membersBeforeHolders.get(place).schemas.namesElementAt(position)) {
                return false;
            }
        }
        return true;
    }

    /** @return the draft of the path below the parent, or null if the path is new and finds no room */
    private @Nullable Draft childOf(Draft parent, String segment) {
        var draft = parent.pathIndex.find(segment);
        if (draft == null) {
            if (drafts.size() == maxProposals) {
                truncated = true;
                return null;
            }
            val pathIndex = parent.pathIndex.append(segment);
            draft           = new Draft(parent.path.append(segment), pathIndex);
            pathIndex.draft = draft;
            drafts.add(draft);
        }
        return draft;
    }

    /**
     * Describes the path and visits the schemas for it.
     *
     * @param node the node the step leads to, or NO_NODE
     * @param nodesOfValue all nodes that the schemas of the visit name for the
     * value at the path
     * @param leftToMembers whether the visits of the members of a union take
     * every value there with these nodes and their own, so the nodes alone are
     * no alternative
     */
    private void visitChild(Visit parent, Draft child, int node, List<Integer> nodesOfValue, boolean leftToMembers) {
        if (node != Node.NO_NODE) {
            child.describe(nodes.get(node).description());
        }
        for (val nodeOfValue : nodesOfValue) {
            child.describe(nodes.get(nodeOfValue).description());
        }
        if (!leftToMembers && !nodesOfValue.isEmpty()) {
            visit(child, nodesOfValue, parent.remainingLevels - 1);
        }
    }

    private int mostPrefixElementsBelow(SchemasHoldingTogether schemas) {
        return schemas.hasUnions ? membersOfUnionsOf(schemas).mostPrefixElements : schemas.mostPrefixElements;
    }

    private int allowedForOtherFields(SchemasHoldingTogether schemas) {
        return schemas.allowedForOtherFields(() -> UNCONSTRAINED_BITS
                & (schemas.hasUnions ? allowedForFieldWithUnions(schemas, null) : allowedForField(schemas, null)));
    }

    /**
     * What the schemas of an alternative allow for a field: what their own
     * nodes allow, and for each of their unions what at least one member
     * allows that the value can select. A member is asked in the same way, so
     * the unions inside members count too.
     *
     * @param name the name, or null for a field that no schema lists
     */
    private int allowedForFieldWithUnions(SchemasHoldingTogether alternative, @Nullable String name) {
        val membersOfUnions = membersOfUnionsOf(alternative);
        val allowedByHolder = membersOfUnions.allowedByHolder;
        val listingHolders  = name == null ? List.<Integer>of() : membersOfUnions.placesOfHoldersListing(name);
        val lastPlace       = allowedByHolder.length - 1;
        // The schemas of the alternative are the last holder.
        val listedByAlternative = !listingHolders.isEmpty() && listingHolders.getLast() == lastPlace;
        var nextListing         = 0;
        for (var place = 0; place <= lastPlace; place++) {
            val       holder = membersOfUnions.membersBeforeHolders.get(place);
            final int allowed;
            if (nextListing < listingHolders.size() && listingHolders.get(nextListing) == place) {
                nextListing++;
                allowed = allowedForField(holder.schemas, name);
            } else if (listedByAlternative) {
                allowed = allowedForFieldOfAlternative(holder.schemas, name);
            } else {
                allowed = holder.allowedForUnlistedField;
            }
            allowedByHolder[place] = allowedWithUnions(holder.objectMembersOfUnion, allowedByHolder, allowed);
        }
        return allowedByHolder[lastPlace];
    }

    // A member visit takes a field that the schemas of the alternative list with additionalProperties of the member.
    private int allowedForFieldOfAlternative(SchemasHoldingTogether member, String name) {
        allowedKinds.startOver();
        member.forEachNodeOfField(name, allowedKinds);
        return allowedForField(true, allowedKinds.anyNode, allowedKinds.kindBits);
    }

    /** What the schemas of an alternative and the members of their unions allow for an element. */
    private int allowedForElementWithUnions(SchemasHoldingTogether alternative, int position) {
        val membersOfUnions = membersOfUnionsOf(alternative);
        val allowedByHolder = membersOfUnions.allowedByHolder;
        for (var place = 0; place < allowedByHolder.length; place++) {
            val holder = membersOfUnions.membersBeforeHolders.get(place);
            allowedByHolder[place] = allowedWithUnions(holder.arrayMembersOfUnion, allowedByHolder,
                    allowedForElement(holder.schemas, position));
        }
        return allowedByHolder[allowedByHolder.length - 1];
    }

    private static int allowedWithUnions(List<int[]> membersOfUnion, int[] allowedByHolder, int allowedByOwnNodes) {
        var allowed = allowedByOwnNodes;
        for (val members : membersOfUnion) {
            allowed = allowedWithOneOf(members, allowedByHolder, allowed);
        }
        return allowed;
    }

    // A union without a member that the value can select says nothing here. Such a value is not valid. A member
    // takes the value with a node of its own, or every member of one of its unions takes it.
    private static int allowedWithOneOf(int[] members, int[] allowedByHolder, int allowedByHolderOfUnion) {
        if (members.length == 0) {
            return allowedByHolderOfUnion;
        }
        var byAnyMember       = 0;
        var takenByAllMembers = true;
        for (val member : members) {
            byAnyMember       |= allowedByHolder[member];
            takenByAllMembers &= (allowedByHolder[member] & (NODE_BIT | NODES_OF_ALL_MEMBERS_BIT)) != 0;
        }
        val allowed = allowedByHolderOfUnion & (byAnyMember | ~UNCONSTRAINED_BITS);
        return takenByAllMembers ? allowed | NODES_OF_ALL_MEMBERS_BIT : allowed;
    }

    /**
     * What schemas allow for a field by their own nodes. Schemas that list
     * the name are visited with the nodes they name for the field. A field
     * that they do not list is not visited with their additionalProperties, so
     * what lies below it is open if it can be an object or an array.
     *
     * @param name the name, or null for a field that no schema lists
     */
    private int allowedForField(SchemasHoldingTogether schemas, @Nullable String name) {
        allowedKinds.startOver();
        val listed = schemas.forEachNodeOfField(name, allowedKinds);
        return allowedForField(listed, allowedKinds.anyNode, allowedKinds.kindBits);
    }

    private int allowedForField(boolean listed, List<Integer> nodesOfField) {
        var kindBits = Kind.ALL_BITS;
        for (val node : nodesOfField) {
            kindBits &= kindBitsOf(node);
        }
        return allowedForField(listed, !nodesOfField.isEmpty(), kindBits);
    }

    private static int allowedForField(boolean listed, boolean anyNode, int kindBits) {
        if (listed) {
            return anyNode ? kindBits | NODE_BIT : UNCONSTRAINED_BITS;
        }
        return (kindBits & STRUCTURE_BITS) == 0 ? kindBits : kindBits | OPEN_BELOW_BIT;
    }

    private int allowedForElement(SchemasHoldingTogether schemas, int position) {
        if (!schemas.allowsElementAt(position)) {
            return 0;
        }
        allowedKinds.startOver();
        schemas.forEachNodeOfElement(position, allowedKinds);
        return allowedKinds.anyNode ? allowedKinds.kindBits | NODE_BIT : UNCONSTRAINED_BITS;
    }

    private MembersOfUnions membersOfUnionsOf(SchemasHoldingTogether schemas) {
        var membersOfUnions = schemas.membersOfUnions;
        if (membersOfUnions == null) {
            membersOfUnions         = membersOfUnionsBelow(schemas);
            schemas.membersOfUnions = membersOfUnions;
            // Only the schemas of a visit under way are asked, and these are kept.
            val furtherSize = membersOfUnions.membersBeforeHolders.size();
            schemas.stepsAndHolders += furtherSize;
            stepsAndHoldersKept     += furtherSize;
        }
        return membersOfUnions;
    }

    // The unions lie inside each other without a limit, so the members are put in order without recursion. No
    // member holds a union that leads back to it, because a compiled schema describes no value through itself.
    private MembersOfUnions membersOfUnionsBelow(SchemasHoldingTogether schemas) {
        val membersBeforeHolders = new ArrayList<HolderOfUnions>();
        val placeOfMember        = new HashMap<Integer, Integer>();
        val unfinished           = new ArrayDeque<UnfinishedHolder>();
        unfinished.push(unfinishedHolder(Node.NO_NODE, schemas));
        while (!unfinished.isEmpty()) {
            val current = unfinished.peek();
            val member  = current.nextMember();
            if (member == Node.NO_NODE) {
                unfinished.pop();
                finish(current, placeOfMember);
                if (current.member != Node.NO_NODE) {
                    placeOfMember.put(current.member, membersBeforeHolders.size());
                }
                membersBeforeHolders.add(current.holder);
            } else if (!placeOfMember.containsKey(member)) {
                unfinished.push(unfinishedHolder(member, schemasHoldingTogetherWith(List.of(member))));
            }
        }
        return new MembersOfUnions(membersBeforeHolders, placeOfMember);
    }

    private UnfinishedHolder unfinishedHolder(int member, SchemasHoldingTogether schemas) {
        val membersOfUnion = new ArrayList<List<Integer>>();
        for (val rule : schemas.rules) {
            for (val union : rule.unions()) {
                val members = new LinkedHashSet<Integer>();
                for (val memberOfUnion : union.memberNodes()) {
                    val kindsOfMember = nodes.get(memberOfUnion).kinds();
                    if (kindsOfMember.contains(Kind.OBJECT) || kindsOfMember.contains(Kind.ARRAY)) {
                        members.add(nodeSayingTheSameAs(memberOfUnion));
                    }
                }
                membersOfUnion.add(List.copyOf(members));
            }
        }
        return new UnfinishedHolder(member, new HolderOfUnions(schemas, allowedForField(schemas, null)),
                membersOfUnion);
    }

    private void finish(UnfinishedHolder unfinished, Map<Integer, Integer> placeOfMember) {
        for (val members : unfinished.membersOfUnion) {
            unfinished.holder.objectMembersOfUnion.add(placesOfMembersAllowing(Kind.OBJECT, members, placeOfMember));
            unfinished.holder.arrayMembersOfUnion.add(placesOfMembersAllowing(Kind.ARRAY, members, placeOfMember));
        }
    }

    private int[] placesOfMembersAllowing(Kind kind, List<Integer> members, Map<Integer, Integer> placeOfMember) {
        return members.stream().filter(member -> nodes.get(member).kinds().contains(kind)).mapToInt(placeOfMember::get)
                .toArray();
    }

    /**
     * Collects the nodes that hold together with the given nodes. A node that
     * is named in several ways is taken once, where it is met first.
     */
    private SchemasHoldingTogether schemasHoldingTogetherWith(List<Integer> first) {
        val steps = new ArrayList<Edge.Step>();
        // A node that only refers to another one shares the rule of that node, so rules are told apart by identity.
        val rules      = new ArrayList<Rule>();
        val knownRules = newSetFromMap(new IdentityHashMap<Rule, Boolean>());
        val visited    = new HashSet<Integer>();
        val unexplored = new ArrayDeque<Edge>();
        var kindBits   = Kind.ALL_BITS;
        for (val node : first.reversed()) {
            unexplored.push(new Edge.SchemaForSameValue(node));
            kindBits &= kindBitsOf(node);
        }
        while (!unexplored.isEmpty()) {
            switch (unexplored.pop()) {
            case Edge.Step step                    -> steps.add(step);
            case Edge.SchemaForSameValue(int node) -> exploreOnce(node, visited, knownRules, rules, unexplored);
            }
        }
        return new SchemasHoldingTogether(steps, rules, kindBits);
    }

    private void exploreOnce(int node, Set<Integer> visited, Set<Rule> knownRules, List<Rule> rules,
            ArrayDeque<Edge> unexplored) {
        if (visited.add(node)) {
            val rule = nodes.get(node).chain().rule();
            if (knownRules.add(rule)) {
                rules.add(rule);
            }
            pushEdgesInSchemaOrder(nodes.get(node), unexplored);
        }
    }

    // The stack hands the edges out in reverse, so they are pushed in reverse. The referenced node holds together
    // with the node like a schema of allOf.
    private static void pushEdgesInSchemaOrder(Node node, ArrayDeque<Edge> unexplored) {
        val edges = node.completionEdges();
        for (val edge : edges.afterReference().reversed()) {
            unexplored.push(edge);
        }
        if (node.referencedNode() != Node.NO_NODE) {
            unexplored.push(new Edge.SchemaForSameValue(node.referencedNode()));
        }
        for (val edge : edges.beforeReference().reversed()) {
            unexplored.push(edge);
        }
    }

    // The editor quotes a name with a space and escapes as SAPL text does.
    private static String escape(String name) {
        val escaped = name.replace("\\", "\\\\").replace("\t", "\\t").replace("\b", "\\b").replace("\n", "\\n")
                .replace("\r", "\\r").replace("\f", "\\f").replace("\"", "\\\"").replace("'", "\\'");
        return escaped.contains(" ") ? "'" + escaped + "'" : escaped;
    }
}
