# CCCrates 1.0.0 pre-deployment report

Status: **built and tested, NOT deployed.** Nothing was installed, restarted or changed on the live server.

## 1. Build

`mvn -B clean verify` passes: **153 tests**, 0 failures, 0 errors, 0 skipped.
Output: `target/CCCrates-1.0.0.jar` (Java 17 bytecode, ~260 KB, no shaded libraries, no secrets).
The build is reproducible (fixed jar timestamp), so the same commit always yields the same SHA-256.

## 2. Tests (what each layer proves)

| Layer | Classes | Tests | Evidence level |
|---|---|---|---|
| Pure logic with real SQLite (in memory) | Catalog, Service, Producer, Delivery, ChallengeEngine | 55 | Unit tests; no Bukkit server |
| MockBukkit (real plugin code, simulated server) | Realm, GUI flow, OneBlock gate, Placement, Command, ActivityListener, MobKill, ChallengeGui, ItemFactory, Session, Lifecycle, Restart, Scanner/metadata | 98 | Simulated server, **not** a real Paper boot |

Highlights: all 43 crates / 344 outcomes parse and build into valid 1.16.5 items (vanilla enchant levels and
applicability checked against an independent table); catalogs are byte-identical to the V4 package; idempotent
grants and Pacific-week caps (incl. DST boundary and concurrent writers); crash injection at every delivery stage
(never double-delivers, unprovable state becomes UNCERTAIN); wrong-realm, unauthenticated, unsettled, lobby and
stale-GUI clicks redeem nothing; OneBlock stays locked without a healthy provider and mapped phase, and re-locks if
the provider disappears mid-GUI; challenge anti-abuse (placed ore, cancelled events, VeinMiner-style bursts,
spawner/egg/split mobs, kill/shield throttles, one-time exploration areas, teleport grace, creative/spectator);
fail-closed startup on invalid catalog/objectives/config; restart persistence.

### Test shims (honest limits)
MockBukkit 1.5.2 predates the final Paper 1.16.5 API, so the tests add small shims in `src/test`: Adventure methods
on `UnsafeValues`, real enchantment max levels, generic metadata for MAP items, `isOnline()`, biome and chunk-loaded
answers. They never change plugin code under test, but they mean results are **simulation evidence**.

## 3. Not verified (cannot be proven offline)
* A real Paper 1.16.5 server boot (the server jar host is blocked from this environment; only the Maven API was reachable).
* plsjstlogin: the reflective `getLoginManagement().isAuthenticated(name)` call is written to the OpeNLogin-style API
  but was never run against the real plugin. If it does not match, nobody counts as authenticated (everything stays locked).
* MyWorlds: `inventories.yml` is read-only parsed (`folder` + `worlds`); not exercised against a live MyWorlds runtime.
* CCRewards, CCChristmas, CCOneBlock, CCLifesteal, CCUpdates do not exist yet: their hooks are tested only with mocks.
* ZNPCsPlus: only a soft-depend entry; there is no NPC code and no crate NPCs or OneBlock worlds are created.
* The eaglercraft/browser client path.

## 4. CrazyCrates source
Only the CrazyCrates 1.10.2.2 **jar** was provided (version confirmed from its plugin.yml); the matching source was not.
I did not decompile it. CCCrates is original code written to the V4 contract. For migration there is a read-only
scanner (`/crates admin scan`) that reports crate files and key totals without names or UUIDs and imports nothing.
CrazyCrates is not installed on the live server, so there is nothing to migrate today.

## 5. Permission audit (read-only, crate-related only)
No suspicious crate permissions found. The only wildcard is `*` on `ccsmp_owner`, constrained by the
`ccsmp-verified-owner=true` context. No CrazyCrates/crate nodes were granted to default or staff groups. Nothing was
changed; any future fix would need your approval first. CCCrates itself declares no wildcard nodes and
`cccrates.admin` defaults to nobody (not even OP).

## 6. Everything ships locked
All 43 key sources off; OneBlock realm off (needs `isolation-verified: true`); Present/Frostfall/Santa's disabled with
no event window enabled (Frostfall dates are unconfirmed proposals); challenge tracker off; all external producers off;
guaranteed-prize option off; Survival world UUIDs blank, so Survival itself is locked until you fill them in.

## 7. Decisions I made that need your approval
1. Objective tiers: BASIC = miner/farmer/builder/hunter/explorer; ADVANCED = warrior/berserker/guardian/archer/alchemist/enchanter;
   combat = warrior/berserker/guardian/archer. Thresholds in `objectives.json` are proposals.
2. A completion is single-use: either its direct key or one unit toward a progression crate (common/rare = 3/5 basic, epic = 3 advanced, champion = 3 combat).
3. The 5/week Survival aggregate counts every regular non-daily, non-seasonal crate (including vote/event/monthly/new_horizons); high-tier cap is 1.
4. Guaranteed option = the most probable outcome, owner-switchable, off by default.
5. Exploration credit is one per 4x4-chunk area per account ever, not within 200 blocks of spawn.
6. Owner grants pass the same gates as every source (crate enabled, key source on, seasonal window) and the same caps.
7. Raw UUIDs are not accepted by admin commands; players must have logged in once to be addressable.

## 8. Before deployment (owner steps)
1. Approve section 7 and review `objectives.json` thresholds.
2. Run `/crates admin realm` and put the Survival world UUIDs and MyWorlds group in `config.yml`.
3. Stage first: install on a copy, confirm login detection and the realm diagnostics, then enable one key source.
4. Approve the live install and restart window. Follow `docs/OPERATIONS.md`.
