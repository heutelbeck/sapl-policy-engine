# SAPL 4.1.9

- The SMTDD policy index requires every condition a policy places on the same value to hold. Before, a policy such as `subject.role == "doctor"; subject.role == "nurse";` was applicable when one of them held, and could grant a `PERMIT` that the policy does not.
- `graphql.analyzeQuery` and `graphql.validateQuery` now count fields and security metrics at every use of a named fragment. Before, a query could hide a field such as `ssn` from a policy by selecting it in a fragment.
- `graphql.analyzeQuery` and `graphql.validateQuery` now return `valid=false` when a document mixes queries, mutations or subscriptions. Check `valid` before relying on `operation`.
- `graphql.complexity` now calculates the exact cost without wrapping. Negative or fractional weights and depths, and totals outside the SAPL number range, return an error.
- GraphQL pagination limits now recognize argument names such as `FIRST` regardless of the JVM locale.
- If SHA-256 is unavailable, `graphql.validateQuery` now returns an error value so policy evaluation can continue.
- The remote HTTP PDP client now uses UTF-8 for Basic authentication so usernames and passwords with non-ASCII characters work with SAPL Node.
- Remote PDP client logs now omit exception messages and stack traces that could expose subscriptions, secrets, credentials, URLs or response data.
- Remote HTTP decision streams now return an indeterminate decision and stop retrying when a subscription cannot be encoded.
- Disposing the remote RSocket PDP client now ends open decision streams and stops reconnect attempts and their log messages.
- The remote PDP examples now show HTTP and RSocket as separate alternatives and enable TLS for RSocket credentials.
- SAPL Node now starts and serves requests over HTTP/2 when enabled, with or without TLS.
