# CCVotes

Server list votes for Clark County SMP (Paper 1.21.11, Java 21). It receives votes from **NuVotifier**, stores each one, and asks
**CCCrates** for one Survival Vote Crate Key through the existing producer API. It has no keys or crates of its own. Needs CCCrates 1.0.3 or newer.
Seven voting days in a row earn an armor trim template and a trim material, chosen and claimed in `/vote`.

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

* One Vote Crate Key for every accepted vote on every configured site, without a weekly limit. The only limit is how often the site itself lets the
  same name vote (`hours`, with 5 minutes of slack because two deliveries never take equally long).
* Vote keys are `uncapped` in CCCrates (`producers.CCVotes`). They neither use nor fill the Vote crate's 1 a week or the 5 regular Survival keys a
  week, so Endgame poll and playtest keys, challenges and votes never block each other.
* The time a site puts in the vote counts, at most 7 days back. A late delivery therefore keeps its original day and is not mistaken for a duplicate.
* The name in a vote is typed by a stranger. A key is only requested for an account that has logged in with that name (CCSMPControl's
  `authenticated`). Until then the vote waits, at most `expire-days`. Java and Eaglercraft accounts are the same kind of account here.
* Bedrock players have a dot in front of their name. For sites that do not take the dot, a name no account here has goes to the Bedrock player
  with that name. Both spellings count as one player.
* Duplicates: the same site, name and timestamp never counts twice, and neither does a second vote within `hours`. NuVotifier refuses replayed
  v2 packets. The grant id is stable, so a crash or retry can never pay twice.
* The voter's IP address is never stored or logged: CCVotes hides it in NuVotifier's log lines too.
* A delivery NuVotifier refuses never reaches CCVotes. With `debug: true` in `plugins/Votifier/config.yml` the log line says why (wrong token, unknown
  service name, port scanner), and `votes status` shows the last one. Without it NuVotifier keeps the reason to itself.

### Streaks

* A day counts when at least one valid vote was cast on it, on any site. More votes that day give keys, not streak days. Days change at midnight
  Pacific Time. A day without a vote resets the streak.
* Every 7 days in a row earn one reward with two parts: 1 armor trim template (13 kinds: not Silence, Ward, Eye, Vex or Spire, and never the Netherite Upgrade) and 4 of one trim material (iron, copper,
  gold, redstone, lapis, emerald, diamond, nether quartz, amethyst, resin brick; no netherite). Each part can be claimed once, at any later time.
* The streak is worked out from the stored votes. Earned rewards are stored on their own, so they outlive the streak.
* Claims work in the worlds under `claim-worlds` (Survival and OneBlock), because MyWorlds keeps a separate inventory for each. Without room for the whole
  reward nothing happens and it stays.
* The player is saved before and after an item is given. If the server dies in between, the saved number of that item shows whether it arrived. The open
  claim is then closed or given back when the player is in the same place again.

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
3. `plugins/Votifier/config.yml` before the first start: `host: 0.0.0.0`, `port: <the number>`, `disable-v1-protocol: true`, `debug: true`, `forwarding: {method: none}`, and
   `tokens: {default: GENERATE, Eaglercraft: GENERATE, MCSL: GENERATE}` (one per line).
4. `plugins/CCCrates/config.yml`, under `producers:`
   ```yaml
     CCVotes:
       enabled: true
       min-api-version: 1
       realms: [SURVIVAL]
       crates: ["vote"]
       uncapped: true
       note:
         - "1 key for every vote on every site: /vote"
         - "Vote 7 days in a row for an armor trim reward"
   ```
5. Restart. Console: `votes status`.
6. Copy each site's token from `plugins/Votifier/config.yml` into that site's own form, then send its test vote.

Rollback: remove both jars and the `CCVotes` producer entry, restart. Keys already granted stay in CCCrates. `votes.db` of 1.0.0 is upgraded in place, with its votes and waiting rewards.

## Build and tests

`mvn -B package` in this folder. `stubs/` compiles the real CCCrates API sources of this repository plus signatures of NuVotifier and CCSMPControl.

Tested 2026-12-24 on a local Paper 1.21.11 build 133 (the production build) with NuVotifier 2.7.3, the CCCrates 1.0.3 jar and real protocol votes:
login gating, offline votes, duplicates, two sites on one day, streaks, claims with a full inventory, in wrong worlds and
across hard kills, upgrade of a 1.0.0 database, separation from Endgame keys, wrong token, replayed packet, token rotation and privacy, v1 off, hard kill and restart, missing plugins,
`/vote` and `/votes` with a 1.21.11 client, `/vote` with a 1.8.8 protocol client through the Via plugins. CCSMPControl was a stand-in with the same interface.
1.1.2 (Bedrock names, four materials, clear refusal reasons): 31 unit tests, and started on a copy of the live server without NuVotifier; no real vote yet.
Not tested: MyWorlds' inventory swap (two vanilla worlds stood in for Survival and OneBlock), the real login plugin, a real Eaglercraft browser client, the public port, delivery from the real websites.
