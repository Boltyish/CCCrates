# CCCrates 1.0.0

Realm-isolated virtual-key crates and automatic weekly challenges for **Clark County SMP | New Horizons**
(Paper 1.16.5, Java 17).

* 43 crates (30 regular, 3 seasonal, 10 OneBlock = 344 outcomes) loaded from the canonical V4 catalogs in
  `src/main/resources/catalog/` (byte-identical to `reference/v4-package/`; a test enforces this).
* Keys are free, account-bound, per-realm grants. Nothing can be bought, traded or wagered.
* Every reward action is scoped by `(authenticated account, realm)` where realm is `SURVIVAL` or `ONEBLOCK`.
  A player needs a verified world UUID, the real MyWorlds inventory group, a login, and a settled transition.
  Anything unverified fails closed.
* Everything that can mint keys or touch an inventory ships **disabled or locked**: all key sources, OneBlock,
  seasonal crates (Present / Frostfall / Santa's), the challenge tracker and every external producer.

Build and test:

```bash
mvn -B clean verify      # 153 tests, builds target/CCCrates-1.0.0.jar
```

Server list votes (NuVotifier to Vote Crate Keys) are a separate producer plugin in [`ccvotes/`](ccvotes/README.md).

Docs: [`docs/OPERATIONS.md`](docs/OPERATIONS.md) (enable checklist, recovery, rollback) and
[`docs/PRE_DEPLOYMENT_REPORT.md`](docs/PRE_DEPLOYMENT_REPORT.md) (what was tested, what was not, open decisions).
