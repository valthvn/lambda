# Soprano candidate measurements (ticket 20)

Measured candidate: **Soprano**, the drop-in Baritone-API replacement, released
artifact **`soprano-api-fabric-1.2.0.jar`** (api flavor, Fabric loader for
Minecraft 1.21.11) from GitHub release `soprano-v1.2.0` of
`AverWasTaken/soprano`, sha256
`29ce088e334eceae5f7d2e51b189e9175659878b8b2a44e2f6add9c29b58d706`
(size 3,608,642 bytes; digest matches the release asset metadata). The jar's
own `fabric.mod.json` reports mod id `baritone`, version `1.2.0`, name
"Soprano". It is consumed as an LGPL-3.0 dependency only: the build fetches it
into `libs/` (git-ignored) and hash-verifies it before use; no Soprano source
is vendored into Lambda. These numbers are for ADR-0001 (ticket 21) to weigh
against the Baritone baseline (`docs/benchmarks/baritone-baseline-1.21.11-20261201.054651-5.md`,
ticket 19).

## Results

Repeats: 3 attempts per scenario. Packet rates are expressed in Packet Budget
form (ADR-0002): peak sustained packets/second (1 s window) plus peak burst
(packets per 100 ms window, with per-second equivalent). **No numeric Packet
Budget threshold exists yet** — the spec derives thresholds from these
baselines — so no budget violation can be asserted here; the peaks below are
recorded for ADR-0001 to judge. Grim flags were counted by tailing the test
server's own log (source noted per report), not assumed zero.

| Scenario | Attempts | Success | Path validity | Total packets | Peak sustained | Peak burst | CPU avg / max per tick | Grim flags |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| long-flat | 3 | 3/3 (100%) | 100% | 21,415 | 99 pps | 24 pkts/100 ms (240 pps) | 0.0215 ms / 4.01 ms | 0 |
| degraded-terrain | 3 | 3/3 (100%) | 100% | 4,919 | 91 pps | 29 pkts/100 ms (290 pps) | 0.0274 ms / 2.01 ms | 0 |
| elytra-goal | 3 | **0/3 (0%)** | 100% backend-active, player stationary 10797/10800 ticks | 28,616 | 61 pps | 11 pkts/100 ms (110 pps) | 0.0239 ms / 2.12 ms | 0 |
| short-mining | 3 | 3/3 (100%) | 100% | 1,071 | 81 pps | 16 pkts/100 ms (160 pps) | 0.1067 ms / 4.82 ms | 0 |
| frequent-repathing | 3 | 3/3 (100%), 15 repaths | 100% | 4,750 | 90 pps | 19 pkts/100 ms (190 pps) | 0.0489 ms / 5.36 ms | 0 |

Per-attempt outcomes were uniform within each scenario (every attempt of a
walking scenario succeeded; every elytra attempt timed out at the 3600-tick
limit), so attempt-to-attempt variance shows only in the packet/CPU figures
inside the raw harness reports.

Against the Baritone baseline on the identical harness: walking success rates
and path validity are identical (3/3 and 100% everywhere). Packet totals are
within a few percent in both directions (long-flat +867 packets, the other
walking scenarios slightly fewer). Peak sustained rates are equal or lower in
every scenario (99 vs 107 pps on long-flat, 91 vs 96 degraded, 81 vs 90
short-mining, 90 vs 90 frequent-repathing, 61 vs 64 elytra). Peak bursts are
lower except degraded-terrain (29 vs 21 pkts/100 ms). Harness CPU averages are
lower in every scenario; maxima are single-tick spikes. Grim flags are 0 for
both candidates in every scenario.

**Elytra-goal is, again, a genuine negative result, stated plainly:** 0/3
attempts reached the goal column — the same outcome as Baritone. The backend
reported itself active on 100% of sampled ticks, yet the player never left
the ground (stationary on 10797 of 10800 ticks, the same count Baritone
recorded), and every attempt timed out. No elytra success is claimed for
either candidate under this harness.

## Elytra gate (measured, not a footnote)

- **Native-library gate passes on the CI runner.** Every scenario client log
  records, at startup: `elytraProcess.isLoaded=true`. In Soprano 1.2.0 the
  elytra pathfinder is a pure-Java port of the former native library, and
  `isLoaded()` reports it usable; on the ubuntu-latest runner it returned
  true in all five scenario clients. The gate therefore does not block
  measurement — but passing it did not produce flight: see the 0/3 result
  above.
- **Terms gate is measurement-configured, and is a shipping decision.**
  Bench config sets `elytraTermsAccepted=true` (see below). In Soprano
  1.2.0 this setting only suppresses the `#elytra` chat command's gatekeep
  message; the API elytra path (`IElytraProcess.pathTo`) does not check it.
  Shipping elytra travel would still require the headless-step decision
  (ticket 22) on whether acceptance is surfaced or required before use.

## GUI cost (known integration cost if Soprano wins)

Soprano ships a ClickGUI: right-shift opens it by default (`guiKey` 344,
`guiKeyEnabled` true), and a `#gui` chat command always works. Bench config
sets **`guiKeyEnabled=false`** for measurement parity with Baritone, which
has no such GUI; the log line quoted above records it. The `#gui` command
remains functional in the measured artifact. Removing the GUI entirely —
no right-shift opening, no `#gui` command — is the headless step (ticket 22)
that must happen first if ADR-0001 selects Soprano.

## Bench config applied for this measurement

Exactly two Soprano settings are changed from the released defaults, by
`SopranoPathfindingBackend` at first use, and logged to the client log:

- `guiKeyEnabled=false` (right-shift ClickGUI key disabled; `#gui` remains)
- `elytraTermsAccepted=true` (measurement only; see gate note above)

No other settings are touched: Soprano runs with its released defaults for
pathing, sprinting, inventories and elytra behavior, through the same
`baritone.api` surface the Baritone adapter uses. Adapter differences
encountered were limited to these Soprano-only settings; the underlying
Baritone-API adapter is delegated to unchanged.

## Methodology and reproduction

- **Harness:** the ticket-18 benchmark (`;pathbench`, `BenchmarkSession`
  engine) run unchanged through the Pathfinding Backend interface, driven
  headlessly by the ticket-19 auto-driver (expected-backend id now derived
  from the active adapter, so reports label `backend=soprano` truthfully).
  The driver teleports to the origin, sends each scenario's documented setup
  commands, verifies the setup landed (stone below the player), starts the
  session through the same entry point as the manual command, teleports back
  to the start position between repeats, refills hunger between attempts
  (outside measured attempts), and respawns on death. All numbers come from
  the one session engine. The five scenarios ran in scenario order
  long-flat, degraded-terrain, elytra-goal, short-mining, frequent-repathing.
- **Server:** local Paper **1.21.11 build 132** (sha256
  `5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba`) + GrimAC
  **2.3.75-078259b**, offline mode, fresh superflat world (bedrock/dirt×2/grass,
  `features:false`), difficulty peaceful, view-distance 10, RCON on 25575,
  bench account(s) pre-OP'd. Client: Fabric dev client under Xvfb.
- **Where each scenario ran:** all five on GitHub Actions via
  `.github/workflows/pathbench.yml` (artifact `pathbench-soprano-8`, run
  48677247191, success). The workflow downloads the Soprano jar above and
  verifies its sha256 before running; the build repeats the same
  hash-verified fetch for plain `./gradlew build`. Local long runs were not
  attempted (host memory pressure, per ticket 19).
- **Setup:** identical to ticket 19, including its forceload/tiled-fill
  fixes; final terrain per scenario is unchanged.
- **Reproduce:** `./gradlew runClient` against the server above with the
  `VENDETTA_PATHBENCH_*` environment set (or run the `pathbench` workflow);
  reports land in `run/lambda/path-bench/`. Manual equivalent: build each
  setup from `;pathbench scenario <id>` and run `;pathbench run <scenario> 3 soprano`.

Raw harness reports (per-attempt lines) are preserved with the CI artifact
`pathbench-soprano-8` from run 48677247191.
