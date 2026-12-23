# CCVotes

Server list votes for Clark County SMP (Paper 1.21.11, Java 21). It receives votes from **NuVotifier**, stores each one, and asks
**CCCrates** for one Survival Vote Crate Key through the existing producer API. It has no keys or crates of its own. Needs CCCrates 1.0.2 or newer.

```
server list --(signed v2 vote, TCP)--> NuVotifier on the Paper server --> CCVotes (votes.db) --> CCCrates producer API --> key ledger
```

NuVotifier runs on the Paper server, not on Velocity: CCVotes and CCCrates live there, so no forwarding, second token or proxy restart is
needed, and offline votes work without a player connection. PebbleHost gives the port to one server, so it must be added to **Main SMP**.

## Sites (checked 2026-12-23)

| Site | Delivery | Service name | Source |
|---|---|---|---|
| Eaglercraft.com | NuVotifier **v2 token only**. No v1, public key, webhook or API is offered. Nothing is sent when the voter leaves the username empty. One vote per server every 24 h. The owner dashboard has "Send a test vote" | `Eaglercraft` | the site's own page texts |
| minecraft-server-list.com | v2 token (recommended) or v1 | `MCSL` | the site's Votifier guide, read as a search extract (the page blocks automated reading) |

Both sites use v2, so `disable-v1-protocol: true`. v1 has no signature: anybody who has the public key can send votes.

## Rules

* One Vote Crate Key per accepted vote: one vote per name and listing every 24 hours (`hours`, with 5 minutes of slack because two deliveries
  never take equally long).
* Vote keys have their own allowance in CCCrates (`producers.CCVotes.separate-weekly-cap`). They neither use nor fill the Vote crate's 1 a week or the
  5 regular Survival keys a week, so Endgame poll and playtest keys, challenges and votes never block each other.
* The allowance is a safety ceiling, 8 per listing and Pacific week: **16 for two listings; add 8 when you add a listing**. A vote above it is saved and
  paid the next week, never dropped.
* The name in a vote is typed by a stranger. A key is only requested for an account that has logged in with that name (CCSMPControl's
  `authenticated`). Until then the vote waits, at most `expire-days`. Java and Eaglercraft accounts are the same kind of account here.
* Duplicates: the same site, name and timestamp never counts twice, and neither does a second vote within `hours`. NuVotifier refuses replayed
  v2 packets. The grant id is stable, so a crash or retry can never pay twice.
* The voter's IP address is never stored or logged (`debug: false` in NuVotifier).

## Commands

* `/vote`: everybody. Links, instructions, own reward status.
* `/votes`: verified Owners (same check as the Endgame Owner Center, never OP or a permission). Statistics, history, pending, diagnostics, retry.
* Console: `votes status`, `votes history [name]`, `votes pending`, `votes retry`, `votes reload`, `votes token <service>`.

`votes token <service>` writes a new random token for that service into `plugins/Votifier/config.yml` and reloads NuVotifier. It never prints it.
A token written as `GENERATE` in that file is replaced by a random one before NuVotifier starts, so NuVotifier never invents and prints one. As a second
safeguard, CCVotes hides the value in any "token is ..." line NuVotifier logs.
Never commit or post anything from `plugins/Votifier/`.

`/testvote <name> serviceName=Eaglercraft` (NuVotifier, console and OP) looks exactly like a real vote and is paid like one.

## Installation

1. PebbleHost panel, Main SMP, **Additional Ports**, **Add Port**. Note the number.
2. Back up. Put `nuvotifier.jar` (2.7.3, sha256 `5fe5457e9ba7989dc9446f522a690e4e877236ba2fc5e90ed66fad33d3c69f39`) and the CCVotes jar in `plugins/`.
3. `plugins/Votifier/config.yml` before the first start: `host: 0.0.0.0`, `port: <the number>`, `disable-v1-protocol: true`, `debug: false`, `forwarding: {method: none}`, and
   `tokens: {default: GENERATE, Eaglercraft: GENERATE, MCSL: GENERATE}` (one per line).
4. `plugins/CCCrates/config.yml`, under `producers:`
   ```yaml
     CCVotes:
       enabled: true
       min-api-version: 1
       realms: [SURVIVAL]
       crates: ["vote"]
       separate-weekly-cap: 16
   ```
5. Restart. Console: `votes status`.
6. Copy each site's token from `plugins/Votifier/config.yml` into that site's own form, then send its test vote.

Rollback: remove both jars and the `CCVotes` producer entry, restart. Keys already granted stay in CCCrates.

## Build and tests

`mvn -B package` in this folder. `stubs/` compiles the real CCCrates API sources of this repository plus signatures of NuVotifier and CCSMPControl.

Tested 2026-12-23 on a local Paper 1.21.11 build 133 (the production build) with NuVotifier 2.7.3, the CCCrates 1.0.2 jar and real protocol votes:
login gating, offline votes, duplicates, 24 hours per listing, separation from Endgame keys, wrong token, replayed packet, token rotation and privacy, v1 off, hard kill and restart, missing plugins,
`/vote` and `/votes` with a 1.21.11 client, `/vote` with a 1.8.8 protocol client through the Via plugins. CCSMPControl was a stand-in with the same interface.
Not tested: the real login plugin, a real Eaglercraft browser client, the public port, delivery from the real websites.
