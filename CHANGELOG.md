# Changelog

## 1.0.2
* New optional `producers.<name>.separate-weekly-cap`: a producer's keys get their own weekly allowance and neither use nor fill the
  crate, aggregate and high-tier caps. Used by CCVotes, so vote rewards and Endgame poll or playtest keys never block each other.
  Without the setting nothing changes. An invalid value falls back to the shared caps.
* Database, keys, catalog and API v1 are unchanged. 1.0.1 can be put back without touching the database.

## 1.0.1
* Fixed: authenticated players in the Survival worlds were refused crate and challenge menus. The login check now discovers
  the login plugin's API the same way CCLobbyGuard does (`getLoginManagement()` then `isAuthenticated(String)`), re-reads it
  on every check, tolerates name-case differences and fails closed with a logged reason if the API cannot be resolved.
* Fixed: a player the plugin never saw join (plugin loaded mid-session) stayed "in transition" forever; their settle window
  now starts on first sight.
* A refused menu now tells the player why (not logged in, wrong world, inventory still switching, login check unavailable)
  and the console logs `[realm] denied <player> in '<world>': <reason>` (rate-limited per player).
* Boot log prints `[auth] bound to ...` (or the reason it could not) and the inventory-group source.
* `/crates admin ...` now works from the server console (it was refused because the permission defaults to nobody).
* Crate data, keys, config and challenge progress are unchanged and carry over.

## 1.0.0
* Initial release: 43 crates from the V4 catalogs, SQLite key ledger with idempotent grants and per-account caps,
  immutable-before-presentation prize selection, pending mailbox delivery, UNCERTAIN claim recovery.
* Realm isolation (Survival / OneBlock) with verified world UUID, MyWorlds inventory group, authentication and
  settle-tick checks on every click, selection, delivery and resume.
* Automatic weekly challenges (`/challenges`) with anti-abuse rules; off until the owner enables them.
* Producer API v1 for CCRewards, CCChristmas, CCOneBlock, CCLifesteal and approved vote/event/milestone providers;
  SPIs for OneBlock island phase, Lifesteal participation and CCUpdates changelog notes.
* Owner tools under `/crates admin` (permission `cccrates.admin`, not granted to anyone by default).
