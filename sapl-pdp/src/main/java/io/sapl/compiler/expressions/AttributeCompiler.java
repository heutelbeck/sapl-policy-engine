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
package io.sapl.compiler.expressions;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.*;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.AttributeStep;
import io.sapl.ast.EnvironmentAttribute;
import io.sapl.ast.Expression;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;

@UtilityClass
public class AttributeCompiler {

    public static final long DEFAULT_TIMEOUT_MS       = 3000L;
    public static final long DEFAULT_POLL_INTERVAL_MS = 30000L;
    public static final long DEFAULT_BACKOFF_MS       = 1000L;
    public static final long DEFAULT_GRACE_PERIOD_MS  = 2000L;
    public static final long DEFAULT_RETRIES          = 3L;
    public static final long MIN_BACKOFF_MS           = 50L;

    public static final String OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS = "attributeFinderOptions";

    public static final String OPTION_INITIAL_TIMEOUT = "initialTimeOutMs";
    public static final String OPTION_POLL_INTERVAL   = "pollIntervalMs";
    public static final String OPTION_BACKOFF         = "backoffMs";
    public static final String OPTION_GRACE_PERIOD    = "gracePeriodMs";
    public static final String OPTION_RETRIES         = "retries";
    public static final String OPTION_FRESH           = "fresh";

    public static final AttributeOptions DEFAULT_OPTIONS = new AttributeOptions(Duration.ofMillis(DEFAULT_TIMEOUT_MS),
            Duration.ofMillis(DEFAULT_POLL_INTERVAL_MS), Duration.ofMillis(DEFAULT_BACKOFF_MS),
            Duration.ofMillis(DEFAULT_GRACE_PERIOD_MS), DEFAULT_RETRIES, false);

    static final String ERROR_ATTRIBUTE_ACCESS_NOT_PERMITTED          = "Attribute access not permitted in attribute options.";
    static final String ERROR_INVALID_ATTRIBUTE_NAME                  = "Invalid attribute finder name '%s'.";
    static final String ERROR_OPTIONS_MUST_BE_OBJECT                  = "Attribute options must be an object, but was: %s.";
    static final String ERROR_OPTIONS_MUST_NOT_DEPEND_ON_SUBSCRIPTION = "Attribute options must not depend on any element of the authorization subscription.";
    static final String ERROR_OPTION_BELOW_MINIMUM                    = "Attribute option '%s' must be at least %d ms, but was: %s.";
    static final String ERROR_OPTION_MUST_BE_BOOLEAN                  = "Attribute option '%s' must be a Boolean, but was: %s.";
    static final String ERROR_OPTION_MUST_BE_NON_NEGATIVE             = "Attribute option '%s' must be non-negative, but was: %s.";
    static final String ERROR_OPTION_MUST_BE_NUMBER                   = "Attribute option '%s' must be a number, but was: %s.";
    static final String ERROR_OPTION_MUST_BE_POSITIVE                 = "Attribute option '%s' must be positive, but was: %s.";
    static final String ERROR_OPTION_MUST_BE_WHOLE_NUMBER             = "Attribute option '%s' must be a whole number within long range, but was: %s.";
    static final String ERROR_PDP_DEFAULTS_MUST_BE_OBJECT             = "If defined, PDP wide defaults (%s) for attribute options must be an object, but was: %s.";
    static final String ERROR_UNDEFINED_ENTITY_IN_ATTRIBUTE_ACCESS    = "Undefined entity in attribute access.";

    private static final ObjectValue DEFAULT_SETTINGS = ObjectValue.builder()
            .put(OPTION_INITIAL_TIMEOUT, Value.of(DEFAULT_OPTIONS.initialTimeOut().toMillis()))
            .put(OPTION_POLL_INTERVAL, Value.of(DEFAULT_OPTIONS.pollInterval().toMillis()))
            .put(OPTION_BACKOFF, Value.of(DEFAULT_OPTIONS.backoff().toMillis()))
            .put(OPTION_GRACE_PERIOD, Value.of(DEFAULT_OPTIONS.gracePeriod().toMillis()))
            .put(OPTION_RETRIES, Value.of(DEFAULT_OPTIONS.retries()))
            .put(OPTION_FRESH, Value.of(DEFAULT_OPTIONS.fresh())).build();

    public static CompiledExpression compileEnvironmentAttribute(EnvironmentAttribute attr, CompilationContext ctx) {
        return compileAttribute(null, attr.name().full(), attr.arguments(), attr.options(), attr.head(),
                attr.location(), ctx);
    }

    public static CompiledExpression compileAttributeStep(AttributeStep attr, CompilationContext ctx) {
        return compileAttribute(attr.base(), attr.name().full(), attr.arguments(), attr.options(), attr.head(),
                attr.location(), ctx);
    }

    private static CompiledExpression compileAttribute(Expression entityExpr, String attributeName,
            @NonNull List<Expression> arguments, Expression optionsExpr, boolean head, @NonNull SourceLocation location,
            CompilationContext ctx) {

        // Parsed documents only carry valid names. This guards hand-built ASTs.
        // The name is checked here once. No read of the attribute checks it again.
        final FullyQualifiedName name;
        try {
            name = new FullyQualifiedName(attributeName);
        } catch (IllegalArgumentException e) {
            throw new SaplCompilerException(ERROR_INVALID_ATTRIBUTE_NAME.formatted(attributeName), e, location);
        }

        val options = compileOptions(optionsExpr, ctx);

        CompiledExpression compiledEntity = null;
        CompiledExpression firstError     = null;
        if (entityExpr != null) {
            compiledEntity = ExpressionCompiler.compile(entityExpr, ctx);
            if (compiledEntity instanceof ErrorValue) {
                firstError = compiledEntity;
            }
        }

        val compiledArgs = new ArrayList<CompiledExpression>(arguments.size());
        for (val argExpr : arguments) {
            val compiled = ExpressionCompiler.compile(argExpr, ctx);
            if (firstError == null && compiled instanceof ErrorValue) {
                firstError = compiled;
            }
            compiledArgs.add(compiled);
        }
        if (firstError != null) {
            return firstError;
        }

        return new Attribute(name, compiledEntity, ctx.getData(), ctx.getAttributeRepository(), compiledArgs, options,
                head ? HeadKey.nextId() : null, location);
    }

    /**
     * Compiles attribute finder options by merging policy-level options with
     * PDP-level defaults.
     * <p>
     * Priority chain: policy options &gt; PDP options &gt; built-in defaults.
     *
     * @param optionsExpression the options expression from the policy, or null if
     * none specified
     * @param ctx the compilation context containing PDP-level settings
     * @return the merged and validated options
     * @throws SaplCompilerException if options are invalid, depend on subscription,
     * or use attributes
     */
    public static AttributeOptions compileOptions(Expression optionsExpression, CompilationContext ctx) {
        val location    = optionsExpression == null ? null : optionsExpression.location();
        var settings    = DEFAULT_SETTINGS;
        val pdpSettings = ctx.data.variables().get(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS);
        if (pdpSettings != null) {
            if (!(pdpSettings instanceof ObjectValue pdpSettingsObjectValue)) {
                throw new SaplCompilerException(ERROR_PDP_DEFAULTS_MUST_BE_OBJECT.formatted(
                        OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, ValueKindNames.inMessage(pdpSettings)), location);
            }
            settings = mergeSettings(settings, pdpSettingsObjectValue);
        }
        if (optionsExpression == null) {
            return validatedOptions(settings, null);
        }
        val policyLocalSettings = ExpressionCompiler.compile(optionsExpression, ctx);
        if (policyLocalSettings instanceof StreamOperator) {
            throw new SaplCompilerException(ERROR_ATTRIBUTE_ACCESS_NOT_PERMITTED, location);
        }
        if (policyLocalSettings instanceof PureOperator) {
            throw new SaplCompilerException(ERROR_OPTIONS_MUST_NOT_DEPEND_ON_SUBSCRIPTION, location);
        }
        if (!(policyLocalSettings instanceof ObjectValue localOverrides)) {
            throw new SaplCompilerException(
                    ERROR_OPTIONS_MUST_BE_OBJECT.formatted(ValueKindNames.inMessage((Value) policyLocalSettings)),
                    location);
        }
        return validatedOptions(mergeSettings(settings, localOverrides), location);
    }

    private static ObjectValue mergeSettings(ObjectValue original, ObjectValue override) {
        val builder = ObjectValue.builder();
        mergeKey(builder, OPTION_INITIAL_TIMEOUT, original, override);
        mergeKey(builder, OPTION_POLL_INTERVAL, original, override);
        mergeKey(builder, OPTION_BACKOFF, original, override);
        mergeKey(builder, OPTION_GRACE_PERIOD, original, override);
        mergeKey(builder, OPTION_RETRIES, original, override);
        mergeKey(builder, OPTION_FRESH, original, override);
        return builder.build();
    }

    private static void mergeKey(ObjectValue.Builder builder, String key, ObjectValue original, ObjectValue override) {
        builder.put(key, override.containsKey(key) ? override.get(key) : original.get(key));
    }

    private static AttributeOptions validatedOptions(ObjectValue settings, @Nullable SourceLocation location) {
        val initialTimeOut = requirePositive(settings, OPTION_INITIAL_TIMEOUT, location);
        val pollInterval   = requirePositive(settings, OPTION_POLL_INTERVAL, location);
        // A sub-50ms retry backoff cannot help an I/O failure and only hammers a
        // struggling dependency, so reject it at compile time.
        val backoff     = requireAtLeast(settings, OPTION_BACKOFF, MIN_BACKOFF_MS, location);
        val gracePeriod = requireNonNegative(settings, OPTION_GRACE_PERIOD, location);
        val retries     = requireNonNegative(settings, OPTION_RETRIES, location);
        val fresh       = requireBoolean(settings, OPTION_FRESH, location);
        return new AttributeOptions(Duration.ofMillis(initialTimeOut), Duration.ofMillis(pollInterval),
                Duration.ofMillis(backoff), Duration.ofMillis(gracePeriod), retries, fresh);
    }

    private static long requireAtLeast(ObjectValue settings, String key, long minimum,
            @Nullable SourceLocation location) {
        val n = requireNumber(settings, key, location);
        if (n.compareTo(BigDecimal.valueOf(minimum)) < 0) {
            throw new SaplCompilerException(ERROR_OPTION_BELOW_MINIMUM.formatted(key, minimum, n), location);
        }
        return n.longValueExact();
    }

    private static long requirePositive(ObjectValue settings, String key, @Nullable SourceLocation location) {
        val n = requireNumber(settings, key, location);
        if (n.signum() <= 0) {
            throw new SaplCompilerException(ERROR_OPTION_MUST_BE_POSITIVE.formatted(key, n), location);
        }
        return n.longValueExact();
    }

    private static long requireNonNegative(ObjectValue settings, String key, @Nullable SourceLocation location) {
        val n = requireNumber(settings, key, location);
        if (n.signum() < 0) {
            throw new SaplCompilerException(ERROR_OPTION_MUST_BE_NON_NEGATIVE.formatted(key, n), location);
        }
        return n.longValueExact();
    }

    private static BigDecimal requireNumber(ObjectValue settings, String key, @Nullable SourceLocation location) {
        val value = settings.getOrDefault(key, Value.UNDEFINED);
        if (value instanceof NumberValue(BigDecimal n)) {
            // Every numeric option is consumed as a long. Reject fractional or
            // out-of-long-range values instead of silently truncating them.
            try {
                n.longValueExact();
            } catch (ArithmeticException e) {
                throw new SaplCompilerException(ERROR_OPTION_MUST_BE_WHOLE_NUMBER.formatted(key, n), e, location);
            }
            return n;
        }
        throw new SaplCompilerException(ERROR_OPTION_MUST_BE_NUMBER.formatted(key, ValueKindNames.inMessage(value)),
                location);
    }

    private static boolean requireBoolean(ObjectValue settings, String key, @Nullable SourceLocation location) {
        val value = settings.getOrDefault(key, Value.UNDEFINED);
        if (!(value instanceof BooleanValue(var bool))) {
            throw new SaplCompilerException(
                    ERROR_OPTION_MUST_BE_BOOLEAN.formatted(key, ValueKindNames.inMessage(value)), location);
        }
        return bool;
    }

    /**
     * Snapshot-driven attribute access.
     * <p>
     * {@link #evaluate(EvaluationContext)} walks entity and every argument via
     * {@link StreamOperator#evalChild}, accumulating attribute dependencies even past
     * any encountered {@link ErrorValue}. Holds the first error and returns
     * it after the full walk completes. An unbound child makes the result
     * unbound. On a clean walk with no error the attribute invocation is
     * built and looked up against the snapshot. Precedence at the end:
     * error &gt; unbound &gt; lookup result.
     */
    public record Attribute(
            FullyQualifiedName attributeName,
            @Nullable CompiledExpression entity,
            PdpData pdpData,
            @Nullable String attributeRepository,
            List<CompiledExpression> arguments,
            AttributeOptions options,
            @Nullable Long headId,
            SourceLocation location) implements StreamOperator {

        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            // A head attribute finder looks its captured head value up before it evaluates
            // anything below it. The key is its own id and the relative value it is evaluated
            // with, not its invocation: the invocation needs the entity and the arguments, and
            // those are exactly what a captured head value makes unnecessary. So their attributes
            // are no dependencies any more.
            val headKey = headId == null ? null : new HeadKey(headId, ctx.relativeValue(), ctx.relativeLocation());
            if (headKey != null) {
                val captured = ctx.capturedHeadValues().get(headKey);
                if (captured != null) {
                    attributeDependencies.addCapturedRead(captured.invocation(), new Occurrence(location));
                    return new StreamEvaluation(captured.binding().value(), attributeDependencies);
                }
            }
            val entityResult = evaluateEntity(ctx, attributeDependencies);

            val argValues  = new ArrayList<Value>(arguments.size());
            val argsResult = evaluateArguments(ctx, attributeDependencies, argValues);

            val firstError = entityResult.firstError != null ? entityResult.firstError : argsResult.firstError;
            if (firstError != null) {
                return new StreamEvaluation(firstError, attributeDependencies);
            }
            if (entityResult.seenUnbound || argsResult.seenUnbound) {
                return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
            }

            val invocation = createInvocation(entityResult.value, argValues, ctx);
            attributeDependencies.add(invocation, new Occurrence(location));
            if (headKey != null) {
                // Not captured yet. The head value capture loop captures the value of this
                // attribute dependency as soon as it is known and evaluates again.
                attributeDependencies.addHeadDependency(headKey, invocation);
            }
            return new StreamEvaluation(ctx.lookup(invocation), attributeDependencies);
        }

        private EntityEval evaluateEntity(EvaluationContext ctx, AttributeDependencies attributeDependencies) {
            if (entity == null) {
                return EntityEval.NONE;
            }
            return switch (evalChild(entity, ctx, attributeDependencies)) {
            case Unbound ignored        -> EntityEval.UNBOUND;
            case ErrorValue error       -> new EntityEval(null, error, false);
            case UndefinedValue ignored ->
                new EntityEval(null, Value.errorAt(location, ERROR_UNDEFINED_ENTITY_IN_ATTRIBUTE_ACCESS), false);
            case Value value            -> new EntityEval(value, null, false);
            };
        }

        private ArgsEval evaluateArguments(EvaluationContext ctx, AttributeDependencies attributeDependencies,
                ArrayList<Value> argValues) {
            boolean seenUnbound = false;
            Value   firstError  = null;
            for (val arg : arguments) {
                switch (evalChild(arg, ctx, attributeDependencies)) {
                case Unbound ignored  -> seenUnbound = true;
                case ErrorValue error -> firstError = firstError == null ? error : firstError;
                case Value value      -> argValues.add(value);
                }
            }
            return new ArgsEval(firstError, seenUnbound);
        }

        private record EntityEval(Value value, Value firstError, boolean seenUnbound) {
            static final EntityEval NONE = new EntityEval(null, null, false);
            static final EntityEval UNBOUND = new EntityEval(null, null, true);
        }

        private record ArgsEval(Value firstError, boolean seenUnbound) {}

        private AttributeFinderInvocation createInvocation(Value entityValue, List<Value> argValues,
                EvaluationContext ctx) {
            val accessCtx = new AttributeAccessContext(pdpData.variables(), pdpData.secrets(),
                    ctx.authorizationSubscription().secrets());
            return new AttributeFinderInvocation(ctx.pdpId(), attributeName, entityValue, argValues, options, accessCtx,
                    attributeRepository);
        }
    }
}
