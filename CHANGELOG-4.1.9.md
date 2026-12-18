# SAPL 4.1.9

- The SMTDD policy index requires every condition a policy places on the same value to hold. Before, a policy such as `subject.role == "doctor"; subject.role == "nurse";` was applicable when one of them held, and could grant a `PERMIT` that the policy does not.
