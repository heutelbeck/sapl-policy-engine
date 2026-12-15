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

import static io.sapl.schema.Keywords.requireMatchingType;
import static io.sapl.schema.KeywordValues.requireArray;
import static io.sapl.schema.KeywordValues.requireBoolean;
import static io.sapl.schema.KeywordValues.requireNonEmptyArray;
import static io.sapl.schema.KeywordValues.requireObject;
import static io.sapl.schema.KeywordValues.requireString;
import static io.sapl.schema.Reference.requireValidId;
import static io.sapl.schema.SchemaProblem.DIALECT;
import static io.sapl.schema.SchemaProblem.DUPLICATE_REQUIRED;
import static io.sapl.schema.SchemaProblem.NESTED_ID;
import static io.sapl.schema.SchemaProblem.NODE_LIMIT;
import static io.sapl.schema.SchemaProblem.NON_JSON;
import static io.sapl.schema.SchemaProblem.NOT_SCHEMA;
import static io.sapl.schema.SchemaProblem.UNKNOWN_VARIABLE;
import static io.sapl.schema.SchemaProblem.VALUE_LIMIT;
import static java.lang.Math.min;
import static java.util.Map.entry;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.schema.UnresolvedNode.UnresolvedUnion;
import lombok.val;

/**
 * Reads a schema and the variable schemas it references into schema nodes.
 * Reading a node reserves an index for each schema below it. The reader takes
 * the reserved schemas in turn, so it needs no recursion and reads every node
 * once.
 */
final class SchemaReader {
    private static final String DIALECT_URI = "https://json-schema.org/draft/2020-12/schema";

    private static final Map<String, KeywordReader> KEYWORD_READERS = Map.ofEntries(
            entry("$schema", NodeReader::requireDialect), entry("$id", NodeReader::requireIdAtRoot),
            entry("$comment", (node, value, pointer) -> requireString(value, pointer)),
            entry("title", (node, value, pointer) -> requireString(value, pointer)),
            entry("description", NodeReader::readDescription),
            entry("examples", (node, value, pointer) -> requireArray(value, pointer)),
            entry("default", (node, value, pointer) -> { /* Any JSON value is a legal default. */ }),
            entry("deprecated", (node, value, pointer) -> requireBoolean(value, pointer)),
            entry("readOnly", (node, value, pointer) -> requireBoolean(value, pointer)),
            entry("writeOnly", (node, value, pointer) -> requireBoolean(value, pointer)),
            entry("$ref", NodeReader::readReference), entry("$defs", NodeReader::readDefinitions),
            entry("properties", NodeReader::readProperties),
            entry("additionalProperties", NodeReader::readAdditionalProperties), entry("items", NodeReader::readItems),
            entry("prefixItems", NodeReader::readPrefixItems), entry("allOf", NodeReader::readAllOf),
            entry("oneOf", NodeReader::readUnion), entry("anyOf", NodeReader::readUnion),
            entry("type", (node, value, pointer) -> node.constrainToDeclaredType(pointer)),
            entry("const", NodeReader::readConst), entry("enum", NodeReader::readEnum),
            entry("required", NodeReader::readRequired));

    private final Map<String, Value>     variables;
    private final SchemaLimits           limits;
    private final SchemaLiterals.Builder literals           = new SchemaLiterals.Builder();
    private final Map<String, Integer>   rootNodeOfVariable = new HashMap<>();
    private final List<PendingSchema>    pendingSchemas     = new ArrayList<>();
    private int                          valueCount;

    @FunctionalInterface
    private interface KeywordReader {
        void read(NodeReader node, Value keywordValue, Pointer pointer);
    }

    /**
     * A schema that has its node index and is not read yet.
     *
     * @param schema the schema as it was written
     * @param schemaPointer the pointer of the schema
     * @param documentRootNode the root node of the document that holds it
     * @param variable the variable whose schema is that document, or null
     */
    private record PendingSchema(
            Value schema,
            Pointer schemaPointer,
            int documentRootNode,
            @Nullable String variable) {}

    SchemaReader(Map<String, Value> variables, SchemaLimits limits) {
        this.variables = variables;
        this.limits    = limits;
    }

    /**
     * Reads the schema and every variable schema it references.
     *
     * @return the nodes of all documents with their references and unions
     * resolved. The first node is the root of the schema.
     */
    List<Node> read(Value schema) {
        reserveDocument(schema, Pointer.root(), null);
        val unresolvedNodes = new ArrayList<UnresolvedNode>();
        // Reading a node reserves the schemas below it, so the list grows while it is walked.
        for (var node = 0; node < pendingSchemas.size(); node++) {
            val pending = pendingSchemas.get(node);
            unresolvedNodes.add(new NodeReader(pending, node == pending.documentRootNode()).read());
        }
        return new SchemaGraph(unresolvedNodes, rootNodeOfVariable).resolve();
    }

    /** @return the literals of the documents read */
    SchemaLiterals literals() {
        return literals.build();
    }

    private int reserveDocument(Value document, Pointer root, @Nullable String variable) {
        requireJsonWithinValueLimit(document, root);
        return reserve(new PendingSchema(document, root, pendingSchemas.size(), variable));
    }

    private void reserveVariable(String variable, Pointer referencePointer) {
        if (rootNodeOfVariable.containsKey(variable)) {
            return;
        }
        if (!variables.containsKey(variable)) {
            throw referencePointer.problem(UNKNOWN_VARIABLE);
        }
        val root = Pointer.rootOfVariable(variable, referencePointer);
        rootNodeOfVariable.put(variable, reserveDocument(variables.get(variable), root, variable));
    }

    private int reserve(PendingSchema schema) {
        if (pendingSchemas.size() >= limits.maxSchemaNodes()) {
            throw schema.schemaPointer().problem(NODE_LIMIT);
        }
        pendingSchemas.add(schema);
        return pendingSchemas.size() - 1;
    }

    /**
     * Walks a whole document, also the literals and annotations that are no
     * schema nodes. Rejects a non-JSON value and counts every value against
     * the value limit.
     */
    private void requireJsonWithinValueLimit(Value document, Pointer root) {
        record ValueToCheck(Value value, Pointer pointer) {}
        val unchecked = new ArrayDeque<ValueToCheck>();
        countValue(root);
        unchecked.push(new ValueToCheck(document, root));
        while (!unchecked.isEmpty()) {
            val next = unchecked.pop();
            switch (next.value()) {
            case null                   -> throw next.pointer().problem(NON_JSON);
            case UndefinedValue ignored -> throw next.pointer().problem(NON_JSON);
            case ErrorValue ignored     -> throw next.pointer().problem(NON_JSON);
            case ObjectValue fields     -> {
                for (val field : fields.entrySet()) {
                    val name = field.getKey();
                    if (name == null) {
                        throw next.pointer().problem(NON_JSON);
                    }
                    val pointer = next.pointer().at(name);
                    countValue(pointer);
                    unchecked.push(new ValueToCheck(field.getValue(), pointer));
                }
            }
            case ArrayValue elements    -> {
                for (var index = 0; index < elements.size(); index++) {
                    val pointer = next.pointer().at(index);
                    countValue(pointer);
                    unchecked.push(new ValueToCheck(elements.get(index), pointer));
                }
            }
            default                     -> { /* A JSON scalar holds no further value. */ }
            }
        }
    }

    private void countValue(Pointer pointer) {
        if (valueCount == limits.maxSchemaValues()) {
            throw pointer.problem(VALUE_LIMIT);
        }
        valueCount++;
    }

    /** @return the reader of the keyword, or null if the keyword only bounds a value or is outside the vocabulary */
    private static @Nullable KeywordReader readerOf(String keyword) {
        return KEYWORD_READERS.get(keyword);
    }

    /**
     * Reads the keywords of one schema node. Each keyword gets its value
     * checked. A keyword that names other schemas reserves their nodes and
     * adds the completion edges to them. A keyword that checks a value adds
     * its assertion, which {@link Assertions} makes.
     */
    private final class NodeReader {
        private final PendingSchema          pending;
        private final boolean                isDocumentRoot;
        private final List<LocatedAssertion> assertions = new ArrayList<>();
        private final Set<Kind>              kinds      = EnumSet.allOf(Kind.class);
        private final List<UnresolvedUnion>  unions     = new ArrayList<>();
        private final List<Edge>             edges      = new ArrayList<>();
        private DeclaredType                 declaredType;
        // How many elements maxItems and prefixItems allow and name. An element beyond maxItems gets no edge.
        private int                  maxElementCount          = Integer.MAX_VALUE;
        private int                  prefixElementCount;
        private Map<String, Integer> definitions              = Map.of();
        private Map<String, Integer> propertyNodes            = Map.of();
        private Set<String>          requiredNames            = Set.of();
        private List<Integer>        prefixItemNodes          = List.of();
        private List<Integer>        allOfNodes               = List.of();
        private int                  additionalPropertiesNode = Node.NO_NODE;
        private int                  itemsNode                = Node.NO_NODE;
        private int                  constLiteralId           = SchemaLiterals.NO_LITERAL;
        private @Nullable String     description;
        private @Nullable Reference  reference;
        private int                  referencePosition;

        NodeReader(PendingSchema pending, boolean isDocumentRoot) {
            this.pending        = pending;
            this.isDocumentRoot = isDocumentRoot;
        }

        UnresolvedNode read() {
            switch (pending.schema()) {
            case BooleanValue(var allowsEveryValue) -> readBooleanSchema(allowsEveryValue);
            case ObjectValue keywords               -> readKeywords(keywords);
            default                                 -> throw pending.schemaPointer().problem(NOT_SCHEMA);
            }
            return new UnresolvedNode(pending.schemaPointer(), Set.copyOf(kinds), description, List.copyOf(assertions),
                    constLiteralId, ObjectConstraints.of(propertyNodes, requiredNames, additionalPropertiesNode),
                    new ArrayConstraints(prefixItemNodes, itemsNode, maxElementCount), List.copyOf(unions), allOfNodes,
                    new CompletionEdges(edges, referencePosition), definitions, pending.documentRootNode(), reference);
        }

        private void readBooleanSchema(boolean allowsEveryValue) {
            if (!allowsEveryValue) {
                kinds.clear();
                assertions.add(LocatedAssertion.at(pending.schemaPointer(), Assertions.falseSchema()));
            }
        }

        private void readKeywords(ObjectValue keywords) {
            // These keywords are looked at first, because reading the others in schema order needs them.
            declaredType       = DeclaredType.read(keywords.get("type"), pending.schemaPointer().at("type"));
            maxElementCount    = elementCountOf(keywords.get("maxItems"));
            prefixElementCount = keywords.get("prefixItems") instanceof ArrayValue prefixItems ? prefixItems.size() : 0;
            for (val keyword : keywords.entrySet()) {
                val name    = keyword.getKey();
                val pointer = pending.schemaPointer().at(name);
                requireMatchingType(name, declaredType.kinds(), pointer);
                val reader = readerOf(name);
                if (reader == null) {
                    assertions.add(LocatedAssertion.at(pointer,
                            Assertions.compile(name, keyword.getValue(), pointer, limits.regexLimits())));
                } else {
                    reader.read(this, keyword.getValue(), pointer);
                }
            }
            // An array without items has remaining elements of any kind.
            if (declaredType.kinds().contains(Kind.ARRAY) && itemsNode == Node.NO_NODE && allowsRemainingElements()) {
                edges.add(new Edge.Element(Node.NO_NODE, Edge.Element.REMAINING));
            }
        }

        // A value of maxItems that is no count is rejected when the keyword itself is read.
        private static int elementCountOf(@Nullable Value maxItems) {
            if (maxItems instanceof NumberValue(var count) && count.signum() >= 0) {
                return count.min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
            }
            return Integer.MAX_VALUE;
        }

        private boolean allowsRemainingElements() {
            return maxElementCount > prefixElementCount;
        }

        private void requireDialect(Value keywordValue, Pointer pointer) {
            if (!isDocumentRoot || !(keywordValue instanceof TextValue(String uri)) || !DIALECT_URI.equals(uri)) {
                throw pointer.problem(DIALECT);
            }
        }

        private void requireIdAtRoot(Value keywordValue, Pointer pointer) {
            if (!isDocumentRoot) {
                throw pointer.problem(NESTED_ID);
            }
            requireValidId(keywordValue, pointer, pending.variable());
        }

        private void readDescription(Value keywordValue, Pointer pointer) {
            description = requireString(keywordValue, pointer);
        }

        private void readReference(Value keywordValue, Pointer pointer) {
            reference         = Reference.parse(keywordValue, pointer);
            referencePosition = edges.size();
            val variable = reference.variable();
            if (variable != null) {
                reserveVariable(variable, pointer);
            }
        }

        private void readDefinitions(Value keywordValue, Pointer pointer) {
            definitions = reserveNamedNodes(keywordValue, pointer);
        }

        private void readProperties(Value keywordValue, Pointer pointer) {
            propertyNodes = reserveNamedNodes(keywordValue, pointer);
            propertyNodes.forEach((name, node) -> edges.add(new Edge.Field(name, node)));
        }

        private void readAdditionalProperties(Value keywordValue, Pointer pointer) {
            additionalPropertiesNode = reserveNode(keywordValue, pointer);
        }

        private void readItems(Value keywordValue, Pointer pointer) {
            itemsNode = reserveNode(keywordValue, pointer);
            if (allowsRemainingElements()) {
                edges.add(new Edge.Element(itemsNode, Edge.Element.REMAINING));
            }
        }

        private void readPrefixItems(Value keywordValue, Pointer pointer) {
            prefixItemNodes = reserveListedNodes(keywordValue, pointer);
            // The proposals leave out a prefix element that maxItems of the same schema excludes.
            for (var position = 0; position < min(prefixItemNodes.size(), maxElementCount); position++) {
                edges.add(new Edge.Element(prefixItemNodes.get(position), position));
            }
        }

        private void readAllOf(Value keywordValue, Pointer pointer) {
            allOfNodes = reserveListedNodes(keywordValue, pointer);
            allOfNodes.forEach(node -> edges.add(new Edge.SchemaForSameValue(node)));
        }

        private void readUnion(Value keywordValue, Pointer pointer) {
            val memberNodes = reserveListedNodes(keywordValue, pointer);
            unions.add(new UnresolvedUnion(pointer, memberNodes));
            memberNodes.forEach(node -> edges.add(new Edge.Member(node)));
        }

        private void constrainToDeclaredType(Pointer pointer) {
            kinds.retainAll(declaredType.kinds());
            assertions.add(LocatedAssertion.at(pointer, Assertions.declaredType(declaredType)));
        }

        private void readConst(Value keywordValue, Pointer pointer) {
            constLiteralId = literals.internLiteral(keywordValue);
            kinds.retainAll(Set.of(Kind.of(keywordValue)));
            assertions.add(LocatedAssertion.at(pointer, Assertions.constant(constLiteralId)));
        }

        private void readEnum(Value keywordValue, Pointer pointer) {
            val literalIds   = new HashSet<Integer>();
            val allowedKinds = EnumSet.noneOf(Kind.class);
            for (val literal : requireArray(keywordValue, pointer)) {
                literalIds.add(literals.internLiteral(literal));
                allowedKinds.add(Kind.of(literal));
            }
            kinds.retainAll(allowedKinds);
            assertions.add(LocatedAssertion.at(pointer, Assertions.enumeration(literalIds)));
        }

        private void readRequired(Value keywordValue, Pointer pointer) {
            val listedNames = requireArray(keywordValue, pointer);
            val names       = new LinkedHashSet<String>();
            for (var index = 0; index < listedNames.size(); index++) {
                val namePointer = pointer.at(index);
                val name        = requireString(listedNames.get(index), namePointer);
                if (!names.add(name)) {
                    throw namePointer.problem(DUPLICATE_REQUIRED);
                }
                assertions.add(LocatedAssertion.requiredName(namePointer, name));
            }
            requiredNames = names;
            // A required name is a field whether properties lists it or not. The schemas for it are found by its name.
            names.forEach(name -> edges.add(new Edge.Field(name, Node.NO_NODE)));
        }

        private int reserveNode(Value schema, Pointer pointer) {
            return reserve(new PendingSchema(schema, pointer, pending.documentRootNode(), pending.variable()));
        }

        private Map<String, Integer> reserveNamedNodes(Value keywordValue, Pointer pointer) {
            val nodes = new LinkedHashMap<String, Integer>();
            requireObject(keywordValue, pointer)
                    .forEach((name, schema) -> nodes.put(name, reserveNode(schema, pointer.at(name))));
            return nodes;
        }

        private List<Integer> reserveListedNodes(Value keywordValue, Pointer pointer) {
            val schemas = requireNonEmptyArray(keywordValue, pointer);
            val nodes   = new ArrayList<Integer>();
            for (var index = 0; index < schemas.size(); index++) {
                nodes.add(reserveNode(schemas.get(index), pointer.at(index)));
            }
            return List.copyOf(nodes);
        }
    }
}
