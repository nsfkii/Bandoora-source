# Public source snapshot scope

This repository is an academic and portfolio snapshot created from the accepted Bandoora source baseline. It uses a new Git history and does not import the private master repository history.

## Included

- Android Kotlin/XML implementation, Gradle project configuration, selected self-contained JVM tests, and ordinary Android test sources.
- The fourteen reviewed Supabase migrations, preserving RLS, grants, RPC authorization, and database integrity definitions.
- Supabase Edge Function implementation files, without operator-specific test fixtures.

## Deliberately excluded

- `AGENTS.md`, private commit history, local-only files, private diagnostics, local environment configuration, signing credentials, and APK/AAB artifacts.
- Historical Supabase maintenance, role-transition, cleanup and recovery tooling, one-off repair commands, dispatcher invocation helpers, and hosted-state verification files. These files can contain test identities, record identifiers, or operational details and are not part of this public snapshot.
- Supabase function test files whose fixtures contain identity-shaped values, plus Android policy tests that share UUID/email values with private operator records. Only self-contained JVM tests remain included; this is not the complete private test suite.
- Destination photographs from mixed sources, plus screenshots that show those photographs (Guest Home, Guest filter, Admin Kelola Wisata, Admin Kelola Unggulan). The separate User map screenshot is also withheld pending public-use review of third-party map tiles.
- The Cocoa UI/UX blueprint PDF is withheld: static text/object inspection found no embedded raster images or cited source URLs, but it did not establish third-party rights for all AI-assisted/vector material.

The operator confirmed that all 17 bundled logo/launcher raster assets are original team-created work; these are included. Four screenshots without destination photos (Guest catalog, Guest detail, Guest Lainnya, Guest search) are included. No replacement media is supplied.

The included original logo and launcher resources satisfy the app resource references identified in the baseline. Destination photos are loaded from hosted storage and are not bundled in this source tree. Offline `:app:assembleDebug` completed successfully for the isolated snapshot (39 tasks executed) using temporary local configuration; the local files and generated build outputs are excluded from the clean publication inventory. This is build evidence only, not runtime or release-artifact evidence.

No open-source license is included. Public visibility does not grant permission to reuse the source or media; obtain separate permission from the rights holders.

Migration files are source history, not a deployment instruction. Remote migration-ledger and full schema/ACL equivalence remain unreconciled. Do not apply or repair migrations from this snapshot without an independently reviewed deployment plan.
