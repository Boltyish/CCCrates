# CCVotes

Server list votes for Clark County SMP (Paper 1.21.11, Java 21). It receives votes from **NuVotifier**, stores each one, and asks
**CCCrates** for one Survival Vote Crate Key through the existing producer API. It has no keys, crates or limits of its own.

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

* One key per accepted vote, up to CCCrates' limits: Vote crate 1 a week, inside 5 regular Survival keys a week (Pacific weeks, Monday).
  A vote above the limit counts but gives no key. `save-over-limit: true` keeps it for a later week instead.
* CCEndgame grants the same crate (poll and playtest keys) and shares the same weekly limit. Its over-limit keys stay saved as claims.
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
NuVotifier prints its own first token to the log, so run `votes token default` after the first start.
Never commit or post anything from `plugins/Votifier/`.

`/testvote <name> serviceName=Eaglercraft` (NuVotifier, console and OP) looks exactly like a real vote and is paid like one.

## Installation

1. PebbleHost panel, Main SMP, **Additional Ports**, **Add Port**. Note the number.
2. Back up. Put `nuvotifier.jar` (2.7.3, sha256 `5fe5457e9ba7989dc9446f522a690e4e877236ba2fc5e90ed66fad33d3c69f39`) and the CCVotes jar in `plugins/`.
3. `plugins/Votifier/config.yml` before the first start: `host: 0.0.0.0`, `port: <the number>`, `disable-v1-protocol: true`, `debug: false`, `forwarding: {method: none}`.
4. `plugins/CCCrates/config.yml`, under `producers:`
   ```yaml
     CCVotes:
       enabled: true
       min-api-version: 1
       realms: [SURVIVAL]
       crates: ["vote"]
   ```
5. Restart. Console: `votes token default`, `votes token Eaglercraft`, `votes token MCSL`, `votes status`.
6. Copy each site's token from `plugins/Votifier/config.yml` into that site's own form, then send its test vote.

Rollback: remove both jars and the `CCVotes` producer entry, restart. Keys already granted stay in CCCrates.

## Build and tests

`mvn -B package` in this folder. `stubs/` compiles the real CCCrates API sources of this repository plus signatures of NuVotifier and CCSMPControl.

Tested 2026-12-23 on a local Paper 1.21.11 build 133 (the production build) with NuVotifier 2.7.3, the production CCCrates 1.0.1 jar and real protocol votes:
login gating, offline votes, duplicates, weekly limit, wrong token, replayed packet, token rotation, v1 off, hard kill and restart, missing plugins,
`/vote` and `/votes` with a 1.21.11 client, `/vote` with a 1.8.8 protocol client through the Via plugins. CCSMPControl was a stand-in with the same interface.
Not tested: the real login plugin, a real Eaglercraft browser client, the public port, delivery from the real websites.
