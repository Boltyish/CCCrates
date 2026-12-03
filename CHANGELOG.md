# Changelog

## 1.0.0
* Initial release: 43 crates from the V4 catalogs, SQLite key ledger with idempotent grants and per-account caps,
  immutable-before-presentation prize selection, pending mailbox delivery, UNCERTAIN claim recovery.
* Realm isolation (Survival / OneBlock) with verified world UUID, MyWorlds inventory group, authentication and
  settle-tick checks on every click, selection, delivery and resume.
* Automatic weekly challenges (`/challenges`) with anti-abuse rules; off until the owner enables them.
* Producer API v1 for CCRewards, CCChristmas, CCOneBlock, CCLifesteal and approved vote/event/milestone providers;
  SPIs for OneBlock island phase, Lifesteal participation and CCUpdates changelog notes.
* Owner tools under `/crates admin` (permission `cccrates.admin`, not granted to anyone by default).
