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

import static io.sapl.schema.SchemaProblem.AMBIGUOUS_TAG;
import static io.sapl.schema.SchemaProblem.OVERLAPPING_KINDS;
import static io.sapl.schema.SchemaProblem.REFERENCE_CYCLE;
import static io.sapl.schema.SchemaProblem.UNKNOWN_DEFINITION;
import static java.util.Arrays.copyOf;
import static java.util.Arrays.fill;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;

import org.jspecify.annotations.Nullable;

import io.sapl.schema.UnresolvedNode.UnresolvedUnion;
import lombok.val;

/**
 * Resolves the references and unions of the nodes a reader produced.
 * <p>
 * A reference, the schemas of allOf and the members of a union describe the
 * same value as the node that names them. A node therefore depends on these
 * nodes and is resolved after them. A node that depends on itself this way
 * would describe a value by itself, which is a reference cycle. The nodes of
 * fields and elements describe other values and are no dependencies, so
 * recursion through them is allowed.
 */
final class SchemaGraph {
    private final List<UnresolvedNode> unresolvedNodes;
    private final int[]                referencedNodes;
    private final Node[]               nodes;
    // The first const among each node and the nodes that hold for the same value together with it.
    private final int[]                firstConstLiteralIdOfNode;
    private final int[]                demandingNodeOfNode;
    private final NodesHoldingTogether nodesOfFirstMember;
    private final DemandsOnField       demandsOnField;
    // Unions whose members share their demands on fields share their tag field.
    private final Map<List<Integer>, TagField> tagFieldOfDemandingMembers = new HashMap<>();

    private enum VisitState {
        UNVISITED,
        /** Entered, and not all of its dependencies are visited yet. */
        VISITING,
        VISITED
    }

    /**
     * The field that tells the object members of a union apart.
     *
     * @param name the name of the field
     * @param tagValueIdOfMember the identifier of the literal each member
     * demands of the field, in the order of the members
     */
    private record TagField(String name, List<Integer> tagValueIdOfMember) {}

    /**
     * A node on the stack of the dependency walk. A node is put there twice:
     * to enter it, and below its dependencies to leave it once they are
     * visited.
     *
     * @param node the node
     * @param reachedThrough the pointer of the reference, schema of allOf or
     * union that led to it
     * @param dependenciesAreVisited whether the node is left now
     */
    private record DependencyVisit(int node, Pointer reachedThrough, boolean dependenciesAreVisited) {
        static DependencyVisit entering(int node, Pointer reachedThrough) {
            return new DependencyVisit(node, reachedThrough, false);
        }

        DependencyVisit leaving() {
            return new DependencyVisit(node, reachedThrough, true);
        }
    }

    SchemaGraph(List<UnresolvedNode> unresolvedNodes, Map<String, Integer> rootNodeOfVariable) {
        this.unresolvedNodes      = unresolvedNodes;
        referencedNodes           = new int[unresolvedNodes.size()];
        nodes                     = new Node[unresolvedNodes.size()];
        firstConstLiteralIdOfNode = new int[unresolvedNodes.size()];
        demandingNodeOfNode       = new int[unresolvedNodes.size()];
        nodesOfFirstMember        = new NodesHoldingTogether();
        demandsOnField            = new DemandsOnField();
        for (var node = 0; node < unresolvedNodes.size(); node++) {
            referencedNodes[node] = referencedNode(unresolvedNodes.get(node), rootNodeOfVariable);
        }
    }

    List<Node> resolve() {
        val order = dependencyOrder();
        // A union asks for the const of a field whose node can lie behind it in the order.
        for (val node : order) {
            firstConstLiteralIdOfNode[node] = firstConstLiteralId(node);
            demandingNodeOfNode[node]       = demandingNode(node);
        }
        for (val node : order) {
            nodes[node] = resolveNode(node);
        }
        return List.of(nodes);
    }

    private int referencedNode(UnresolvedNode node, Map<String, Integer> rootNodeOfVariable) {
        val reference = node.reference();
        if (reference == null) {
            return Node.NO_NODE;
        }
        val rootNode = documentRootNode(node, reference, rootNodeOfVariable);
        if (reference.definition() == null) {
            return rootNode;
        }
        val definitionNode = unresolvedNodes.get(rootNode).definitions().get(reference.definition());
        if (definitionNode == null) {
            throw node.schemaPointer().at("$ref").problem(UNKNOWN_DEFINITION);
        }
        return definitionNode;
    }

    private static int documentRootNode(UnresolvedNode node, Reference reference,
            Map<String, Integer> rootNodeOfVariable) {
        if (reference.variable() == null) {
            return node.documentRootNode();
        }
        return rootNodeOfVariable.get(reference.variable());
    }

    /** @return all nodes, each one behind the nodes its reference, its allOf and its unions name */
    private List<Integer> dependencyOrder() {
        val states = new VisitState[unresolvedNodes.size()];
        fill(states, VisitState.UNVISITED);
        val order = new ArrayList<Integer>();
        val stack = new ArrayDeque<DependencyVisit>();
        for (var start = 0; start < unresolvedNodes.size(); start++) {
            stack.push(DependencyVisit.entering(start, unresolvedNodes.get(start).schemaPointer()));
            while (!stack.isEmpty()) {
                visitDependency(stack.pop(), states, order, stack);
            }
        }
        return order;
    }

    private void visitDependency(DependencyVisit visit, VisitState[] states, List<Integer> order,
            ArrayDeque<DependencyVisit> stack) {
        val node = visit.node();
        if (states[node] == VisitState.VISITED) {
            return;
        }
        if (visit.dependenciesAreVisited()) {
            states[node] = VisitState.VISITED;
            order.add(node);
            return;
        }
        // A node that is entered again before it was left depends on itself.
        if (states[node] == VisitState.VISITING) {
            throw visit.reachedThrough().problem(REFERENCE_CYCLE);
        }
        states[node] = VisitState.VISITING;
        stack.push(visit.leaving());
        pushDependencies(node, stack);
    }

    private void pushDependencies(int node, ArrayDeque<DependencyVisit> stack) {
        val unresolved = unresolvedNodes.get(node);
        if (referencedNodes[node] != Node.NO_NODE) {
            stack.push(DependencyVisit.entering(referencedNodes[node], unresolved.schemaPointer().at("$ref")));
        }
        for (val allOfNode : unresolved.allOfNodes()) {
            stack.push(DependencyVisit.entering(allOfNode, unresolved.schemaPointer().at("allOf")));
        }
        for (val union : unresolved.unions()) {
            for (val member : union.memberNodes()) {
                stack.push(DependencyVisit.entering(member, union.schemaPointer()));
            }
        }
    }

    private Node resolveNode(int node) {
        val unresolved = unresolvedNodes.get(node);
        val referenced = referencedNodes[node] == Node.NO_NODE ? null : nodes[referencedNodes[node]];
        val unions     = new ArrayList<Union>();
        for (val unresolvedUnion : unresolved.unions()) {
            unions.add(resolveUnion(unresolvedUnion));
        }
        return new Node(Kind.ofBits(resolveKindBits(unresolved, referenced, unions)),
                resolveDescription(unresolved, referenced), compileChain(unresolved, referenced, unions),
                unresolved.completionEdges(), referencedNodes[node]);
    }

    // A value must satisfy the keywords of the node, the referenced node, every schema of allOf and one member of
    // each union.
    private int resolveKindBits(UnresolvedNode unresolved, @Nullable Node referenced, List<Union> unions) {
        var kindBits = Kind.bitsOf(unresolved.kinds());
        if (referenced != null) {
            kindBits &= Kind.bitsOf(referenced.kinds());
        }
        for (val allOfNode : unresolved.allOfNodes()) {
            kindBits &= Kind.bitsOf(nodes[allOfNode].kinds());
        }
        for (val union : unions) {
            var kindBitsWithMember = Kind.bitsOf(union.memberByKind().keySet());
            if (union.tagFieldName() != null) {
                kindBitsWithMember |= Kind.OBJECT.bit();
            }
            kindBits &= kindBitsWithMember;
        }
        return kindBits;
    }

    /**
     * @return the description of the node, or else the first one among the
     * node it refers to, the schemas of its allOf and the members of its
     * unions
     */
    private @Nullable String resolveDescription(UnresolvedNode unresolved, @Nullable Node referenced) {
        if (unresolved.description() != null) {
            return unresolved.description();
        }
        if (referenced != null && referenced.description() != null) {
            return referenced.description();
        }
        val describingSameValue = new ArrayList<Integer>(unresolved.allOfNodes());
        unresolved.unions().forEach(union -> describingSameValue.addAll(union.memberNodes()));
        for (val node : describingSameValue) {
            if (nodes[node].description() != null) {
                return nodes[node].description();
            }
        }
        return null;
    }

    private Chain compileChain(UnresolvedNode unresolved, @Nullable Node referenced, List<Union> unions) {
        if (referenced == null) {
            return new Chain(rule(unresolved, unions), null);
        }
        // A node that only refers to another one shares the chain of that node.
        if (!unresolved.hasOwnConstraints()) {
            return referenced.chain();
        }
        return new Chain(rule(unresolved, unions), referenced.chain());
    }

    private Rule rule(UnresolvedNode node, List<Union> unions) {
        val reportAssertions   = node.assertions().toArray(LocatedAssertion[]::new);
        val validityAssertions = node.assertions().stream().filter(assertion -> !assertion.checksRequiredName())
                .toArray(LocatedAssertion[]::new);
        val allOfChains        = node.allOfNodes().stream().map(allOfNode -> nodes[allOfNode].chain())
                .toArray(Chain[]::new);
        return new Rule(node.schemaPointer(), reportAssertions, validityAssertions, node.fields(), node.elements(),
                unions.toArray(Union[]::new), allOfChains);
    }

    private Union resolveUnion(UnresolvedUnion union) {
        val memberByKind  = new EnumMap<Kind, Integer>(Kind.class);
        val objectMembers = new ArrayList<Integer>();
        for (val member : union.memberNodes()) {
            for (val kind : nodes[member].kinds()) {
                if (kind == Kind.OBJECT) {
                    objectMembers.add(member);
                } else if (memberByKind.put(kind, member) != null) {
                    throw union.schemaPointer().problem(OVERLAPPING_KINDS);
                }
            }
        }
        if (objectMembers.size() > 1) {
            return unionWithTagField(union.schemaPointer(), memberByKind, objectMembers);
        }
        if (!objectMembers.isEmpty()) {
            memberByKind.put(Kind.OBJECT, objectMembers.getFirst());
        }
        return new Union(union.schemaPointer(), Map.copyOf(memberByKind), null, Map.of());
    }

    /**
     * Finds a field that tells the object members apart: every member requires
     * it and gives it a const, and no two members give it the same one. Of
     * several such fields the one that the first member requires first is
     * taken.
     */
    private Union unionWithTagField(Pointer schemaPointer, Map<Kind, Integer> memberByKind,
            List<Integer> objectMembers) {
        val demandingMembers = objectMembers.stream().map(member -> demandingNodeOfNode[member]).toList();
        val tagField         = tagFieldOfDemandingMembers.computeIfAbsent(demandingMembers, this::findTagField);
        if (tagField == null) {
            throw schemaPointer.problem(AMBIGUOUS_TAG);
        }
        val memberByTagValueId = new HashMap<Integer, Integer>();
        for (var index = 0; index < objectMembers.size(); index++) {
            memberByTagValueId.put(tagField.tagValueIdOfMember().get(index), objectMembers.get(index));
        }
        return new Union(schemaPointer, Map.copyOf(memberByKind), tagField.name(), Map.copyOf(memberByTagValueId));
    }

    private @Nullable TagField findTagField(List<Integer> members) {
        for (val field : candidateTagFields(members.getFirst())) {
            val tagValueIdOfMember = tagValueIdOfMember(field, members);
            if (tagValueIdOfMember != null) {
                return new TagField(field, tagValueIdOfMember);
            }
        }
        return null;
    }

    /**
     * @return the names that the member and the nodes holding together with
     * it require, in the order they are required, without the names that none
     * of these nodes gives a const
     */
    private SequencedSet<String> candidateTagFields(int member) {
        val requiredNames   = new LinkedHashSet<String>();
        val namesGivenConst = new HashSet<String>();
        nodesOfFirstMember.startAt(member);
        for (var node = nodesOfFirstMember.next(); node != Node.NO_NODE; node = nodesOfFirstMember.next()) {
            val fields = unresolvedNodes.get(node).fields();
            requiredNames.addAll(fields.requiredNames());
            fields.propertyNodes().forEach((name, fieldNode) -> {
                if (firstConstLiteralIdOfNode[fieldNode] != SchemaLiterals.NO_LITERAL) {
                    namesGivenConst.add(name);
                }
            });
        }
        requiredNames.retainAll(namesGivenConst);
        return requiredNames;
    }

    /**
     * @return the const of the field that each member selects, or null if a
     * member does not require the field, gives it no const or gives it the
     * const of another member
     */
    private @Nullable List<Integer> tagValueIdOfMember(String field, List<Integer> members) {
        demandsOnField.askFor(field);
        val tagValueIdOfMember = new ArrayList<Integer>(members.size());
        val tagValueIds        = new HashSet<Integer>();
        for (val member : members) {
            val tagValueId = demandsOnField.tagValueIdOf(member);
            if (tagValueId == SchemaLiterals.NO_LITERAL || !tagValueIds.add(tagValueId)) {
                return null;
            }
            tagValueIdOfMember.add(tagValueId);
        }
        return List.copyOf(tagValueIdOfMember);
    }

    /**
     * @return the node whose demands on fields the node shares: the demanding
     * node of the node it refers to if the node demands nothing of fields
     * itself and names no schemas of allOf, else the node itself. The
     * demanding node of the referenced node is known already.
     */
    private int demandingNode(int node) {
        val unresolved = unresolvedNodes.get(node);
        val referenced = referencedNodes[node];
        if (referenced == Node.NO_NODE || !unresolved.fields().requiredNames().isEmpty()
                || !unresolved.fields().propertyNodes().isEmpty() || !unresolved.allOfNodes().isEmpty()) {
            return node;
        }
        return demandingNodeOfNode[referenced];
    }

    /**
     * @return the identifier of the first const among the node, the node it
     * refers to and the schemas of its allOf. Their first const is known
     * already.
     */
    private int firstConstLiteralId(int node) {
        val unresolved = unresolvedNodes.get(node);
        if (unresolved.constLiteralId() != SchemaLiterals.NO_LITERAL) {
            return unresolved.constLiteralId();
        }
        val referenced = referencedNodes[node];
        if (referenced != Node.NO_NODE && firstConstLiteralIdOfNode[referenced] != SchemaLiterals.NO_LITERAL) {
            return firstConstLiteralIdOfNode[referenced];
        }
        for (val allOfNode : unresolved.allOfNodes()) {
            if (firstConstLiteralIdOfNode[allOfNode] != SchemaLiterals.NO_LITERAL) {
                return firstConstLiteralIdOfNode[allOfNode];
            }
        }
        return SchemaLiterals.NO_LITERAL;
    }

    /**
     * Answers what a node demands of one field together with the nodes that
     * hold for the same value: whether one of them requires the field, and
     * the first const that one of them gives it.
     * <p>
     * Each node is answered once for a field, however many members of a union
     * hold together with it.
     */
    private final class DemandsOnField {
        // Null as long as the node was never asked.
        private final @Nullable AnswerOfNode[] answerOfNode    = new AnswerOfNode[unresolvedNodes.size()];
        private final IntStack                 unansweredNodes = new IntStack();
        private String                         field           = "";
        // Counts the questions for a field over all unions of the schema. An answer holds only for the question it
        // was given for, so each new question leaves all earlier answers behind without clearing them.
        private int question;

        /** The answer for one node. It holds for the question whose number it carries. */
        private static final class AnswerOfNode {
            private int     question;
            private boolean requiresField;
            private int     constLiteralId;

            boolean isFor(int askedQuestion) {
                return question == askedQuestion;
            }

            void answer(int answeredQuestion, boolean nodeRequiresField, int constLiteralIdOfNode) {
                question       = answeredQuestion;
                requiresField  = nodeRequiresField;
                constLiteralId = constLiteralIdOfNode;
            }

            // The node comes first, then the node it refers to, then the schemas of its allOf in schema order.
            void takeOver(AnswerOfNode ofNamedNode) {
                requiresField |= ofNamedNode.requiresField;
                if (constLiteralId == SchemaLiterals.NO_LITERAL) {
                    constLiteralId = ofNamedNode.constLiteralId;
                }
            }

            int tagValueId() {
                return requiresField ? constLiteralId : SchemaLiterals.NO_LITERAL;
            }
        }

        void askFor(String askedField) {
            field = askedField;
            question++;
        }

        /**
         * @return the identifier of the literal the member demands of the field
         * through const, or NO_LITERAL if the member does not require the field
         * or gives it no const
         */
        int tagValueIdOf(int member) {
            unansweredNodes.push(member);
            while (!unansweredNodes.isEmpty()) {
                val node = unansweredNodes.peek();
                if (isAnswered(node)) {
                    unansweredNodes.pop();
                } else if (!pushUnansweredNodesNamedBy(node)) {
                    answerFromNodesNamedBy(node);
                    unansweredNodes.pop();
                }
            }
            return answerOf(member).tagValueId();
        }

        private AnswerOfNode answerOf(int node) {
            var ofNode = answerOfNode[node];
            if (ofNode == null) {
                ofNode             = new AnswerOfNode();
                answerOfNode[node] = ofNode;
            }
            return ofNode;
        }

        private boolean isAnswered(int node) {
            return answerOf(node).isFor(question);
        }

        private boolean pushUnansweredNodesNamedBy(int node) {
            var pushed = pushIfUnanswered(referencedNodes[node]);
            for (val allOfNode : unresolvedNodes.get(node).allOfNodes()) {
                pushed |= pushIfUnanswered(allOfNode);
            }
            return pushed;
        }

        private boolean pushIfUnanswered(int node) {
            if (node == Node.NO_NODE || isAnswered(node)) {
                return false;
            }
            unansweredNodes.push(node);
            return true;
        }

        private void answerFromNodesNamedBy(int node) {
            val unresolved = unresolvedNodes.get(node);
            val fieldNode  = unresolved.fields().propertyNodes().get(field);
            val ofNode     = answerOf(node);
            ofNode.answer(question, unresolved.fields().requiredNames().contains(field),
                    fieldNode == null ? SchemaLiterals.NO_LITERAL : firstConstLiteralIdOfNode[fieldNode]);
            if (referencedNodes[node] != Node.NO_NODE) {
                ofNode.takeOver(answerOf(referencedNodes[node]));
            }
            for (val allOfNode : unresolved.allOfNodes()) {
                ofNode.takeOver(answerOf(allOfNode));
            }
        }
    }

    /** A stack of nodes that grows as needed and is used again without new storage. */
    private static final class IntStack {
        private static final int INITIAL_CAPACITY = 16;

        private int[] entries = new int[INITIAL_CAPACITY];
        private int   size;

        boolean isEmpty() {
            return size == 0;
        }

        void clear() {
            size = 0;
        }

        void push(int entry) {
            if (size == entries.length) {
                entries = copyOf(entries, 2 * size);
            }
            entries[size++] = entry;
        }

        int peek() {
            return entries[size - 1];
        }

        int pop() {
            return entries[--size];
        }
    }

    /**
     * Hands out a node and every node that holds for the same value together
     * with it: the node it refers to and the schemas of its allOf, and theirs
     * in turn. Each node is handed out once, the given one first. The walks
     * share one stack, which grows only for a walk that holds more nodes at
     * once than every walk before.
     */
    private final class NodesHoldingTogether {
        // The number of the last walk that handed out the node.
        private final int[]    lastWalkOfNode = new int[unresolvedNodes.size()];
        private final IntStack unvisitedNodes = new IntStack();
        private int            walk;

        void startAt(int first) {
            walk++;
            unvisitedNodes.clear();
            unvisitedNodes.push(first);
        }

        /** @return the next node of the walk, or NO_NODE behind the last one */
        int next() {
            while (!unvisitedNodes.isEmpty()) {
                val node = unvisitedNodes.pop();
                if (lastWalkOfNode[node] != walk) {
                    lastWalkOfNode[node] = walk;
                    pushNodesNamedBy(node);
                    return node;
                }
            }
            return Node.NO_NODE;
        }

        // The stack hands the nodes out in reverse, so they are pushed in reverse: the referenced node comes
        // first, then the schemas of allOf in schema order.
        private void pushNodesNamedBy(int node) {
            val allOfNodes = unresolvedNodes.get(node).allOfNodes();
            for (var index = allOfNodes.size() - 1; index >= 0; index--) {
                unvisitedNodes.push(allOfNodes.get(index));
            }
            if (referencedNodes[node] != Node.NO_NODE) {
                unvisitedNodes.push(referencedNodes[node]);
            }
        }
    }
}
