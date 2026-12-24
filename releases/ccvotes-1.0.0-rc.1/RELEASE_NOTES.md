For Paper 1.21.11 and Java 21. Pre-release: tested on a local server, not yet with votes from the real websites.

**CCVotes 1.0.0** pays one Vote Crate Key per vote, per listing, every 24 hours. Offline votes wait for the player. `/vote` for everybody, `/votes` for Owners. Needs NuVotifier 2.7.3 and CCCrates 1.0.2.

**CCCrates 1.0.2** adds `producers.<name>.separate-weekly-cap`, so vote keys and other keys never use each other's limits. Without that setting nothing changes. The database is unchanged.

Setup: `ccvotes/README.md`.

```
c61101979d295051dc48f9777f483e35bc47f143baf48f01d52f09a05b75a58b  CCCrates-1.0.2-mc1.21.11.jar
9bb20d3ee6aaa1fcdaef5f2f0ddc9a4065cd77e977373fb9d269c23b4405b519  CCVotes-1.0.0-mc1.21.11.jar
```
