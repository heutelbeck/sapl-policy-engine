---
layout: default
title: Policy Sets
parent: The SAPL Policy Language
nav_order: 106
---

## SAPL Policy Set

While a policy can either be a top-level SAPL document or be contained in a policy set, policy sets are always top-level documents. For evaluating an authorization subscription, the PDP evaluates existing policy sets. Policy sets are evaluated against an authorization subscription by checking their target expression, if applicable, evaluating their policies, and combining multiple votes according to a combining algorithm specified in the policy set. Finally, similarly to policies, policy sets vote `PERMIT`, `DENY`, `SUSPEND`, `NOT_APPLICABLE`, or `INDETERMINATE`.

Policy sets are used to structure multiple policies and provide an order for the policies they contain. Hence, their policies can be evaluated one after another.

A policy set definition starts with the keyword `set`.

### Name

The keyword `set` is followed by the policy set name. The name is a string *identifying* the policy set. It must be unique within all policy sets and policies.

### Combining Algorithm

The name is followed by a [combining algorithm](../2_5_CombiningAlgorithms/) that specifies how the policy set resolves its policies' votes. For example:

```
set "example-policies" priority deny or deny
```

### For-Expression

After the combining algorithm, an **optional** for-expression can be specified. The for-expression is a condition for applying the policy set. It starts with the keyword `for` followed by an expression that must evaluate to either `true` or `false`. If the condition evaluates to `true` for a certain authorization subscription, the policy set *matches* this subscription. In case the for-expression is missing, the policy set matches any authorization subscription.

The for-expression of a policy set is used to select matching policy sets from a large collection of policy documents before evaluating them. As this needs to be done efficiently, there are no [attribute finder steps](../2_8_FunctionsAndAttributes/#attribute-finders-and-policy-information-points) allowed at this place.

### Variable Assignments

The for-expression can be followed by any number of variable assignments. Variable assignments are used to make a value available in all later policies under a certain name. An assignment starts with the keyword `var`, followed by an identifier under which the assigned value should be available, followed by `=` and an expression.

Since variable assignments are only evaluated if the for-expression of the policy set matches, attribute finders may be used.

In case a policy within the policy set assigns a variable already assigned in the policy set, the assignment in the policy overwrites the old. The overwritten value only exists within the particular policy. In other policies, the variable has the value defined in the policy set.

### Policies

Each policy set must contain one or more policies. [See above](../2_4_PolicyStructure/#policy-syntax) how to describe a SAPL policy. If the combining algorithm uses the `first` voting style, the policies are evaluated in the order in which they appear in the policy set.

In each policy, functions and attribute finders imported at the beginning of the SAPL document can be used under their shorter name. All variables assigned for the policy set (see [Variable Assignments](#variable-assignments) above) are available within the policies but can be overwritten by a variable assignment within a particular policy.

### Example: First Applicable Policy

The `first or deny` algorithm evaluates policies in document order and uses the first applicable policy's vote. This is useful when policies have overlapping conditions and business rules dictate a priority.

> **Note:** This is a fictional scenario to illustrate how policy order can encode business priority.

```sapl-demo
set "facility access control"
first or deny
for resource.type == "facility"

policy "VIP always allowed"
permit
    subject.id in resource.vipList;

policy "blacklisted users denied"
deny
    subject.id in resource.blacklist;

policy "standard access during business hours"
permit
    <time.localTimeIsBetween("08:00:00", "18:00:00")>;
```
<!-- sapl-subscription
{"subject":{"id":"alice"},"action":"enter","resource":{"type":"facility","vipList":["alice","bob"],"blacklist":["eve"]}}
-->

The policy order encodes business priority: "VIP status trumps blacklist status."

| Scenario                               | Result   | Reason                               |
|----------------------------------------|----------|--------------------------------------|
| VIP who is also blacklisted            | `permit` | VIP policy checked first             |
| Blacklisted user during business hours | `deny`   | Blacklist before hours check         |
| Normal user during business hours      | `permit` | Hours policy applies                 |
| Normal user outside business hours     | `deny`   | No policy applies, default is `deny` |

If the blacklist policy came first, VIPs on the blacklist would be denied. The `first or deny` algorithm lets organizations express "check these exceptions first" patterns that cannot be achieved with priority-based algorithms where all permits or all denies are grouped together.

### Policy Set Evaluation Result

Evaluating a policy set against an authorization subscription means assigning a decision value based on the for-expression and the contained policies:

| **For-Expression**     | **Policy Values** | **Policy Set Value**                                          |
|:-----------------------|:------------------|:--------------------------------------------------------------|
| `false` (not matching) | don't care        | `NOT_APPLICABLE`                                              |
| `true` (matching)      | care              | Result of the **Combining Algorithm** applied to the Policies |
| *Error*                | don't care        | `INDETERMINATE`                                               |

An error in the for-expression always makes the whole set `INDETERMINATE`, regardless of the combining algorithm and its error handling. The combining algorithm's error handling governs errors raised *inside* the policies, not a failure of the set's own for-expression. This separation is deliberate: the for-expression is evaluated independently of, and ahead of, the policies, which is what allows a policy set to participate in the compile-time policy index. Routing an error of the for-expression through the combining algorithm instead would couple for-expression and body evaluation and remove that ability.

For how combining algorithms resolve multiple votes into a single decision, see [Combining Algorithms](../2_5_CombiningAlgorithms/).
