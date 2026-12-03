# CCCrates operations guide

Nothing here has been deployed. Do not install, restart or reload on the live server without the owner's go-ahead.

## 1. First start (everything locked)

1. Put `CCCrates-1.0.0.jar` in `plugins/`, start once. The plugin writes `config.yml`, `catalog/*.json`,
   `objectives.json` and `cccrates.db` into `plugins/CCCrates/`.
2. If a catalog, `objectives.json` or `config.yml` cannot be parsed or validated the plugin **refuses to run**
   (no API, no commands) and logs the reason. Nothing is partially enabled.
3. Run `/crates admin status`. Expect: realms locked, no producers registered, challenges disabled.

## 2. Bind Survival (realm discovery)

1. `/crates admin realm` lists every loaded world with its UUID and its MyWorlds inventory group.
2. In `config.yml` set `realms.survival.inventory-group` and each world's `uuid` (name AND uuid must match).
3. `/crates admin reload`. Diagnostics must say `SURVIVAL: n/n worlds verified`. A wrong group, a missing UUID or a
   guarded world (`guarded-worlds`) keeps that world locked.
4. Group/auth adapters and catalogs are read at startup; changing them needs a restart. Settings reload live; an
   unparseable file keeps the previous settings.

## 3. Enable key sources one at a time

* A crate mints keys only when its key source is on: `crates.<id>.key-source-enabled: true`.
* Internal (challenge) sources also need `challenges.enabled: true`.
* External sources also need the producer enabled under `producers.<Name>.enabled: true` AND that plugin
  registering with a compatible API version and a healthy status.
* Owner grants (`/crates admin givekey <player> <crate> [n]`) pass the same gates, the same caps and are audited.
  `override` works only if `caps.allow-admin-override: true`. Players are resolved by verified username (they must
  have logged in once); raw UUIDs are not accepted. `takekey` never frees cap usage.
* Review the proposed objective thresholds in `objectives.json` and the assumptions in the pre-deployment report
  before turning on `challenges.enabled`.

## 4. Seasonal crates (Present / Frostfall / Santa's)

Disabled by default. They need all of: `crates.<id>.enabled`, `key-source-enabled`, an `events.<id>.enabled` window
that contains today's Pacific date, and a producer (CCChristmas) naming that event id as `scopeId`. The Frostfall dates
in the config are proposals and unconfirmed. Old `christmas` keys are never relabelled automatically.

## 5. OneBlock (keep disabled until CCOneBlock exists)

Required before enabling: separate inventory group with isolated inventories, ender chests, extra slots, economy and
island membership and no Lifesteal. Then set `realms.oneblock.enabled: true`, `isolation-verified: true`, the group,
the world UUIDs, map every `oneblock.phases.<alias>` to the real island phase id, enable the crates, and provide a
healthy `OneBlockAdapter` service (SPI v1). A crate stays locked as a whole until the island verifiably reached its
phase and every item's required phase. If the provider disappears or throws, OneBlock crates lock again at once.

## 6. UNCERTAIN claims

A prize is saved before it is shown. If the server stops between marking delivery and confirming it, the claim
becomes `UNCERTAIN` on the next start and is never redelivered or discarded automatically.

1. `/crates admin uncertain` lists them (id, realm, crate, items).
2. Check the player's inventory/logs. Then `/crates admin uncertain resolve <id> delivered|pending|void`.
   `pending` means "give it again on next claim"; use it only after confirming the player does not have the items.
3. Every resolution is audited (`/crates admin audit <player>`).

## 7. Backups and rollback

* The ledger is `plugins/CCCrates/cccrates.db` (SQLite). Back it up while the server is stopped or with the
  SQLite backup API. A schema upgrade copies the old file first; a newer schema than the jar is refused.
* Rollback: stop the server, replace the jar, restore the matching `cccrates.db` backup. Restoring an older database
  can resurrect spent keys or forget cap usage; do not restore it while players expect their current balances.

## 8. Permissions

| Node | Default | Purpose |
|---|---|---|
| `cccrates.use` | everyone | `/crates`, `/challenges` |
| `cccrates.preview` | everyone | odds previews |
| `cccrates.keys` | everyone | own balances |
| `cccrates.admin` | nobody (not even OP) | all `/crates admin` tools |

There are no wildcard nodes. Grant `cccrates.admin` only to the owner group, preferably with the same verified-owner
context you use for other owner permissions.

## Diagnosing "not eligible" reports (1.0.1+)
* A refused `/crates` or `/challenges` tells the player the failing fact; the console logs
  `[realm] denied <player> in '<world>': <reason>` once a minute per player.
* Boot log line `[auth] bound to <plugin>: <signature>` confirms the login API was resolved. If it says `could not bind`,
  the reason follows and every player is refused (fail closed) until it is fixed.
* `/crates admin status` and `/crates admin realm` run from the console as well as in game.
