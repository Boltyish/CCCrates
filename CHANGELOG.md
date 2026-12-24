# Changelog

## 1.0.3
* New optional `producers.<name>.uncapped`: a producer that limits its own keys. They have no weekly cap and neither use nor fill the crate,
  aggregate and high-tier caps. Used by CCVotes, so votes and Endgame poll or playtest keys never block each other. An invalid value means `false`.
* New optional `producers.<name>.note`: `/crates` shows these lines as the way to earn the key, and the matching limit.
* Without these settings nothing changes. Database, keys, catalog and API v1 are unchanged. 1.0.1 can be put back without touching the database.
* 1.0.2 was a release candidate with a separate weekly cap for votes. It was never installed on the server.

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
