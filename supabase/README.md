# Supabase source included in this snapshot

The public snapshot includes the fourteen SQL migrations and the production Edge Function implementation for media cleanup and notification dispatch. The migration source retains the accepted Row Level Security policies, grants, protected-field rules, and RPC authorization boundaries.

The historical operator scripts, test-user/role transitions, cleanup and recovery tooling, one-off repair commands, dispatcher invocation helpers, and hosted-state verification files are excluded. Those files are specific to internal test operations and may contain account or record identifiers; they are not required to understand the deployed application interfaces.

The Android app uses the existing Supabase project through local client configuration. No project URL, client key, service-role key, database password, Edge Function secret, or Firebase service-account credential is included here. Client configuration belongs in local ignored files; server credentials belong only in the authorized server environment.

The remote migration ledger and complete remote schema/function/ACL equivalence have not been reconciled. These migrations must not be blindly replayed or repaired. This public source snapshot is not a deployment procedure.
