---
layout: default
title: Combining Algorithms
parent: The SAPL Policy Language
nav_order: 105
---

## Combining Algorithms

When evaluating an authorization subscription, multiple policies may vote differently. A combining algorithm defines how individual votes are combined into a single result.

Combining algorithms apply at two levels:

- **Policy set level**: A policy set contains multiple policies. The combining algorithm specified in the policy set determines the policy set's vote.
- **PDP level**: The PDP evaluates multiple top-level policy documents (policies and policy sets). The PDP-level combining algorithm determines the authorization decision returned to the PEP. The PDP-level combining algorithm is part of the [PDP configuration](../2_2_PDPConfiguration/#combining-algorithm).

### Algorithm Notation

A combining algorithm declaration in SAPL looks like this:

```
priority deny or permit
```

This reads naturally: "priority to deny, or permit by default." The notation separates three orthogonal concerns:

```
<voting style> or <default> [errors <error-handling>]
```

**Voting style** determines how competing votes resolve:

| Style              | Resolution                                                                                      |
|--------------------|-------------------------------------------------------------------------------------------------|
| `priority deny`    | Any deny wins over any number of permits or suspends                                            |
| `priority permit`  | Any permit wins over any number of denies or suspends                                           |
| `priority suspend` | Any suspend wins over any number of permits or denies                                           |
| `first`            | Policies are evaluated in order; the first non-abstain vote wins                                |
| `unanimous`        | All applicable policies must agree on effect; constraints are merged                            |
| `unanimous strict` | All applicable policies must return equal decisions including obligations, advice, and resource |
| `unique`           | Exactly one policy must match; multiple matches are a configuration error                       |

**Default** determines the result when no policy votes:

| Default   | No-vote result   |
|-----------|------------------|
| `deny`    | `DENY`           |
| `permit`  | `PERMIT`         |
| `suspend` | `SUSPEND`        |
| `abstain` | `NOT_APPLICABLE` |

**Error handling** determines how the final `INDETERMINATE` result of the combining process is presented. The clause is optional. When omitted, `errors propagate` applies.

| Handling           | Effect on final result                                                                                                                                                                  |
|--------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `errors abstain`   | If the result of the combining algorithm is `INDETERMINATE`, it is converted to `NOT_APPLICABLE` at the end. The default decision does not apply to it.                                |
| `errors propagate` | If the result of the combining algorithm is `INDETERMINATE`, it is returned as-is.                                                                                                       |

{: .info }
> The clause governs the **final** disposition of `INDETERMINATE`. It does not filter erroring policies out of the combining process. Erroring policies still participate as `INDETERMINATE` votes inside the algorithm, where they may block a decision (see [Extended Indeterminate](#extended-indeterminate-and-criticality)). Reading this clause as "errors are invisible" or "treated as if did not vote" is a misread of the algorithm.
>
> The clause does hide the error from the level above. A policy set with `errors abstain` votes `NOT_APPLICABLE` at the PDP when its own result is `INDETERMINATE`. It can then no longer block the vote of another document, for example a `PERMIT` beside it. This is a deliberate choice of the author of the policy set. It never happens by omission, because a policy set without the clause propagates its errors.

These three concerns interact to determine the possible result space:

| Default                       | Error handling     | Possible results                                               |
|-------------------------------|--------------------|----------------------------------------------------------------|
| `deny`, `permit`, or `suspend`| `errors abstain`   | `PERMIT`, `DENY`, `SUSPEND`, `NOT_APPLICABLE`                  |
| `abstain`                     | `errors abstain`   | `PERMIT`, `DENY`, `SUSPEND`, `NOT_APPLICABLE`                  |
| `deny`, `permit`, or `suspend`| `errors propagate` | `PERMIT`, `DENY`, `SUSPEND`, `INDETERMINATE`                   |
| `abstain`                     | `errors propagate` | `PERMIT`, `DENY`, `SUSPEND`, `NOT_APPLICABLE`, `INDETERMINATE` |

With a non-abstain default, missing policies give the default decision. An error that could have changed the result does not give the default decision. With `errors abstain` it gives `NOT_APPLICABLE`, with `errors propagate` it gives `INDETERMINATE`. A non-abstain default with `errors abstain` therefore returns `NOT_APPLICABLE` only after such an error. Add `errors abstain` only when errors must stay inside the policy set or the PDP.

Except for `first`, the result does not depend on the order of the policies. The decision, the obligations, the advice and the resource are the same in every order. Only the order of the entries within the obligations and within the advice may differ.

### Extended Indeterminate and Criticality

Every vote carries an `Outcome` field that records which effects the vote represents. For a concrete vote (`PERMIT`, `DENY`, `SUSPEND`), the outcome is just the vote's own decision. For an `INDETERMINATE` vote, the outcome records which decisions the policy *could have produced* had it not errored. This is the **extended indeterminate marker** from XACML 3.0.

The combining algorithms use this marker to decide whether a failed vote blocks an otherwise-winning concrete decision. The principle is the same for all voting styles except `first`: **an error counts only if it could have changed the result.** Such an error is **critical**. All other errors are ignored.

Under the priority voting styles, a failed vote is critical in two cases:

- **It could have been a stronger decision.** Each priority voting style orders the decisions in a chain: `DENY > SUSPEND > PERMIT` for `priority deny`, `PERMIT > SUSPEND > DENY` for `priority permit`, and `SUSPEND > DENY > PERMIT` for `priority suspend`. The failed vote is critical if its outcome includes a decision that stands above the result in this chain.
- **It could only have agreed with the result, and its policy has constraints.** A policy with an obligation, advice, or a resource transformation would have added them to the result. The algorithm cannot return the result without them. If the policy has no constraints, its vote would have changed nothing and the error is not critical.

For example, under `priority deny`:

- Concrete `PERMIT` + `INDETERMINATE` whose outcome includes `DENY` or `SUSPEND` → result is `INDETERMINATE` (the error could have been a decision that wins over the permit).
- Concrete `PERMIT` + `INDETERMINATE` whose outcome is `PERMIT` only, from a policy without constraints → the concrete `PERMIT` survives.
- Concrete `PERMIT` + `INDETERMINATE` whose outcome is `PERMIT` only, from a policy with an obligation → result is `INDETERMINATE` (the obligation would be lost).
- Concrete `DENY` + `INDETERMINATE` whose outcome is `PERMIT` only → the concrete `DENY` survives.

The same principle applies to the default decision. If no policy gives a concrete vote and every failed policy could only have voted the default decision and has no constraints, the result is the default decision. Each failed policy was then either not applicable or it voted the default decision. Both give the default.

For example, in this policy set the attribute of `attempt` cannot be read, and `different office` is not applicable for the action `read`:

```
set "office" priority permit or deny errors propagate
policy "attempt" deny <badge.revoked>;
policy "different office" suspend action == "close"; <office.review>;
```

Had the attribute been readable, `attempt` would have voted `DENY` or it would not have been applicable. `DENY` gives `DENY`, and not applicable gives the default `DENY`. The result is `DENY` whichever way the attribute would have turned out, so the error cannot have changed it and does not count. With `or permit` as the default, or with an obligation on `attempt`, the error could have changed the result, and the result is `INDETERMINATE`.

`unanimous` and `unique` apply the principle to their own rules, see [Voting Styles](#voting-styles). `first` does not apply it: the first vote that is not `NOT_APPLICABLE` is the result, also if it is `INDETERMINATE`.

A critical error makes the result `INDETERMINATE`. Under `errors abstain` this result is converted to `NOT_APPLICABLE` at the end, and the default decision does not apply to it. Under `errors propagate` the `INDETERMINATE` reaches the PEP directly.

### Trace and short-circuit notes

- **`contributingVotes`** in a result captures the votes the algorithm actually observed during folding. A policy set combines the votes of all its policies. Only `first` stops at the first vote that is not `NOT_APPLICABLE`. The PDP may short-circuit: under `unanimous` and `unique` it stops evaluating further documents once the result is `INDETERMINATE` and no further vote can change that. A document that was not evaluated does not appear in `contributingVotes`. This is intentional: the trace records what the algorithm did, not what it might have done.
- **Errors** in an `INDETERMINATE` result name one cause: the error of the algorithm for a disagreement, a collision, or a transformation uncertainty, or the errors of one failed vote. Errors of further failed votes are not retained.
- **The priority voting styles never short-circuit.** They combine the votes of all applicable documents, because every vote may add obligations and advice to the result.

### Combining Decisions with Constraints

A SAPL decision is more than just `PERMIT` or `DENY`. Policies may attach constraints:

- **Obligations**: Actions the PEP must perform (for example, log access, notify owner).
- **Advice**: Recommendations the PEP should follow (for example, display warning).
- **Resource transformation**: A replacement for the original resource, which may have information redacted.

When the combining algorithm produces a `PERMIT` or `DENY`, it collects **obligations and advice** from all policies that voted for that result. The PEP receives the union of all collected constraints.

Collection works at both levels:

- **Policy set level**: Obligations and advice from all contained policies voting for the winning effect are bundled as the policy set's constraints. For the `first` voting style, only evaluated policies contribute.
- **PDP level**: Obligations and advice from all top-level documents voting for the final decision are collected.

**Resource transformations** cannot be merged. If multiple policies vote `PERMIT` and they include different transformations, the algorithm faces *transformation uncertainty*. Equal transformations are unambiguous and do not conflict. Since there is no way to combine two different transformed resources, the algorithm cannot return `PERMIT`. How this is handled depends on the error handling setting:

| Error handling     | Transformation uncertainty result |
|--------------------|-----------------------------------|
| `errors abstain`   | `NOT_APPLICABLE`                  |
| `errors propagate` | `INDETERMINATE`                   |

Algorithms where only one policy can contribute a permit vote (`unique`, `first`) cannot encounter transformation uncertainty.

### Choosing an Algorithm

The safest starting point is:

```
priority deny or deny
```

This denies access unless a policy explicitly permits, deny votes cannot be overridden, and missing policies result in denial. For PDP-level configuration, this is the recommended default. Deviations should be justified by specific application requirements.

{: .info }
> When no PDP-level combining algorithm is configured, the default is `priority deny or deny errors propagate`. This denies by default and propagates errors so that misconfigurations fail visibly. See [PDP Configuration](../2_2_PDPConfiguration/) for details.

For other scenarios:

| Scenario                                   | Recommended algorithm                | Rationale                                                  |
|--------------------------------------------|--------------------------------------|------------------------------------------------------------|
| Fail-closed default                        | `priority deny or deny`              | Deny wins, missing policies denied                         |
| One permit is sufficient                   | `priority permit or deny`            | A single permit overrides all denies                       |
| Maintenance window or temporary block      | `priority suspend or deny`           | Any policy that votes `suspend` overrides permits and denies; useful for explicit pause/maintenance scenarios |
| All stakeholders must agree                | `unanimous or deny`                  | Disagreement never results in a permit                     |
| Business-priority ordering                 | `first or deny`                      | Declaration order determines priority (policy set only)    |
| Exactly one policy per request             | `unique or abstain errors propagate` | Detects ambiguous configurations                           |
| Errors must not be visible outside         | Add `errors abstain`                 | `NOT_APPLICABLE` hides the error from the PEP or the PDP   |

### Voting Styles

#### `priority deny`

Any `DENY` vote wins over any number of `PERMIT` or `SUSPEND` votes. This is the conservative choice: a single deny is enough to block access.

If no policy votes `DENY`, the result depends on what other concrete votes were cast:

- All concrete votes agree (all `PERMIT`, or all `SUSPEND`) → that decision wins, with merged constraints.
- Concrete votes disagree on the non-priority decisions (`PERMIT` and `SUSPEND` in different policies) → the per-priority chain `DENY > SUSPEND > PERMIT` decides: `SUSPEND` wins. Only the winner's constraints survive. The loser's vote remains in `contributingVotes` but its obligations/advice are dropped.
- No concrete vote → default applies.

**Errors:** A failed vote is critical if its outcome marker includes a decision that stands above the result in the chain `DENY > SUSPEND > PERMIT`, or if it could only have agreed with the result and its policy has constraints. The result is then `INDETERMINATE`, which `errors abstain` converts to `NOT_APPLICABLE`. Any other failed vote does not block. See [Extended Indeterminate](#extended-indeterminate-and-criticality).

#### `priority permit`

The mirror of `priority deny`. Any `PERMIT` vote wins over any number of `DENY` or `SUSPEND` votes.

If no policy votes `PERMIT`, the algorithm resolves the remaining concretes by chain `PERMIT > SUSPEND > DENY`. With `DENY` and `SUSPEND` both voted, `SUSPEND` wins (closer to the permit intent: the door stays open and may resume). Transformation uncertainty blocks a `PERMIT`: if multiple permits have conflicting transformations, the permit cannot be returned.

**Errors:** A failed vote is critical if its outcome marker includes a decision that stands above the result in the chain `PERMIT > SUSPEND > DENY`, or if it could only have agreed with the result and its policy has constraints.

#### `priority suspend`

Any `SUSPEND` vote wins over any number of `PERMIT` or `DENY` votes. Use this when an explicit suspension policy must override otherwise-applicable permits and denies, for example a maintenance-window policy that pauses all access.

If no policy votes `SUSPEND`, the chain `SUSPEND > DENY > PERMIT` decides among the remaining concretes: `DENY` wins over `PERMIT`. Both `SUSPEND` and `DENY` are denial-flavoured outcomes. Under suspend-priority, denial outranks permission.

**Errors:** A failed vote is critical if its outcome marker includes a decision that stands above the result in the chain `SUSPEND > DENY > PERMIT`, or if it could only have agreed with the result and its policy has constraints.

#### `unanimous`

All applicable policies must agree on effect. If every applicable policy votes the same concrete decision (`PERMIT`, `DENY`, or `SUSPEND`), the result is that decision with merged constraints. If policies disagree, the result is `INDETERMINATE`. With `errors abstain` it is converted to `NOT_APPLICABLE`, and the default decision does not apply.

A failed vote is critical if it could have disagreed, that is if its outcome marker differs from the agreed decision, or if its policy has constraints. A failed vote that could only have agreed and whose policy has no constraints does not block the agreement.

Transformation uncertainty applies: if all policies vote `PERMIT` but more than one includes a transformation, the unanimous permit cannot be returned. The same applies for `SUSPEND` with conflicting transformations.

**`unanimous strict`** is a stricter variant. Instead of requiring agreement on effect and merging constraints, it requires all applicable policies to return *equal* decisions: same effect, same obligations, same advice, same resource transformation. No constraint merging occurs. If decisions differ in any way, it is treated as disagreement. The order of the entries within the obligations and within the advice does not matter. A resource transformation must be exactly equal. If the agreed decision has constraints, every failed vote is critical, because a policy without constraints could not have returned an equal decision.

#### `unique`

Exactly one policy must have a matching target expression. If no policy matches, the default applies. If more than one policy matches, this is a configuration error and the result is `INDETERMINATE`. With `errors abstain` it is converted to `NOT_APPLICABLE`, and the default decision does not apply.

When exactly one policy matches, the result is that policy's vote (`PERMIT`, `DENY`, `SUSPEND`, or `INDETERMINATE` if the policy itself errors). `SUSPEND` and `INDETERMINATE` both count as applicable for the uniqueness check. A failed policy beside a matching policy is therefore a collision, whatever it could have voted, because both could have matched.

One case gives the default decision instead of `INDETERMINATE`: exactly one policy fails, no other policy matches, the failed policy could only have voted the default decision, and it has no constraints. The policy was then either not applicable or it voted the default decision.

Transformation uncertainty cannot occur since only one policy contributes.

#### `first`

Policies are evaluated in declaration order. The first policy to vote `PERMIT`, `DENY`, or `SUSPEND` determines the result. Policies that vote `NOT_APPLICABLE` are skipped. With `errors abstain`, an `INDETERMINATE` vote does NOT skip the policy: it is the chosen vote, and the set-level `errors abstain` then converts the INDETERMINATE to NOT_APPLICABLE at the end. With `errors propagate`, an `INDETERMINATE` vote is the chosen vote and propagates as-is.

If no policy produces a non-`NOT_APPLICABLE` vote, the default applies.

**Not available at PDP level.** The `first` voting style requires a defined evaluation order. Within a policy set, declaration order establishes this sequence. At the PDP level, the order of policy documents is undefined.

### Appendix: Migration from SAPL 3.x

{: .info }
> This section is for teams upgrading from SAPL 3.x. New users can skip it.

SAPL 3.x used algorithm names inspired by XACML (for example, `deny-overrides`, `permit-unless-deny`). SAPL 4.0 replaces these with the composable notation described above:

| SAPL 3.x              | SAPL 4.0                                      |
|-----------------------|-----------------------------------------------|
| `deny-overrides`      | `priority deny or abstain errors propagate`   |
| `permit-overrides`    | `priority permit or abstain errors propagate` |
| `permit-unless-deny`  | `priority deny or permit errors abstain`      |
| `deny-unless-permit`  | `priority permit or deny errors abstain`      |
| `first-applicable`    | `first or abstain errors propagate`           |
| `only-one-applicable` | `unique or abstain errors propagate`          |

`priority suspend` and the `unanimous` / `unanimous strict` voting styles have no SAPL 3.x equivalent.

#### Why the names were replaced

The old names created an unnecessary cognitive load in two ways.

First, the leading word changed meaning between naming patterns. In `X-overrides`, the leading word is the **priority** (what wins). In `X-unless-Y`, the leading word is the **default** (what happens when nothing votes). This means `deny-overrides` and `deny-unless-permit` both start with "deny" but have opposite priorities. To find all algorithms where deny wins, you need `deny-overrides` (obvious) and `permit-unless-deny` (counterintuitive, since it starts with "permit").

Second, each name hides one or two of the three orthogonal concerns. `X-overrides` hides the default (`NOT_APPLICABLE`) and error behavior (`propagate`). `X-unless-Y` hides the error behavior (`abstain`) and disguises the priority as the subordinate clause.

The composable notation eliminates both problems. `priority deny or permit` reads naturally: "priority to deny, or permit by default." `priority deny or abstain errors propagate` makes clear that errors are not swallowed.

Beyond clarity, the composable notation gives policy authors more fine-grained control. The old fixed set of six algorithms left gaps. For example, there was no way to express "priority deny, but return NOT_APPLICABLE when no policy votes" or "unanimous agreement required." SAPL 4.0 closes these gaps with the `unanimous` and `unanimous strict` voting styles and by making all permutations of voting style, default, and error handling available.
