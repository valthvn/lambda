# Baritone baseline measurements (ticket 19)

Measured candidate: **Baritone**, the Pathfinding Backend Lambda actually loads at
runtime, resolved artifact **`com.github.rfresh2:baritone-fabric` version
`1.21.11-20261201.054651-5`** (the concrete snapshot pinned by `baritoneVersion`
in `gradle.properties` since ticket 01, not the dynamic `1.21.11-SNAPSHOT`
coordinate). The loom-remapped runtime jar loaded by the measured clients is
`baritone-fabric-16c8840d-1.21.11-20261201.054651-5.jar`, and the client mod list
reports `baritone 1.21.11`. These numbers are the baseline ADR-0001 (ticket 21)
must cite for Baritone, and the bar any challenger has to beat.

## Results

Repeats: 3 attempts per scenario. Packet rates are expressed in Packet Budget form
(ADR-0002): peak sustained packets/second (1 s window) plus peak burst (packets per
100 ms window, with per-second equivalent). **No numeric Packet Budget threshold
exists yet** — the spec derives thresholds from these baselines — so no budget
violation can be asserted here; the peaks below are recorded for ADR-0001 to
judge. Grim flags were counted by tailing the test server's own log (source noted
per report), not assumed zero.

| Scenario | Attempts | Success | Path validity | Total packets | Peak sustained | Peak burst | CPU avg / max per tick | Grim flags |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| long-flat | 3 | 3/3 (100%) | 100% | 20,548 | 107 pps | 31 pkts/100 ms (310 pps) | 0.0414 ms / 32.61 ms | 0 |
| degraded-terrain | 3 | 3/3 (100%) | 100% | 5,047 | 96 pps | 21 pkts/100 ms (210 pps) | 0.0423 ms / 3.99 ms | 0 |
| elytra-goal | 3 | **0/3 (0%)** | 100% backend-active, player stationary 10797/10800 ticks | 28,685 | 64 pps | 14 pkts/100 ms (140 pps) | 0.0373 ms / 3.11 ms | 0 |
| short-mining | 3 | 3/3 (100%) | 100% | 1,087 | 90 pps | 21 pkts/100 ms (210 pps) | 0.1039 ms / 4.90 ms | 0 |
| frequent-repathing | 3 | 3/3 (100%), 15 repaths | 100% | 4,859 | 90 pps | 23 pkts/100 ms (230 pps) | 0.0676 ms / 5.72 ms | 0 |

Per-attempt outcomes were uniform within each scenario (every attempt of a walking
scenario succeeded; every elytra attempt timed out at the 3600-tick limit), so
attempt-to-attempt variance shows only in the packet/CPU figures inside the raw
harness reports. The long-flat CPU maximum (32.6 ms, attempt 1) is a single-tick
spike against a 0.04 ms average.

**Elytra-goal is a genuine negative result, stated plainly:** 0/3 attempts reached
the goal column. The setup is verified to have landed (server chat confirms the
filled floor and `Replaced a slot on Steve with [Elytra]`), and the backend
reported itself active on 100% of sampled ticks, yet the player never left the
ground (stationary on 10797 of 10800 ticks) and every attempt timed out. No elytra
success is claimed for this candidate under this harness.

## Methodology and reproduction

- **Harness:** the ticket-18 benchmark (`;pathbench`, `BenchmarkSession` engine)
  run unchanged through the Pathfinding Backend interface, driven headlessly by
  the ticket-19 auto-driver (`VENDETTA_PATHBENCH_AUTO` / `VENDETTA_PATHBENCH_REPEATS`
  / `VENDETTA_PATHBENCH_GRIMFILE` / `VENDETTA_PATHBENCH_SERVER`; see
  `PathBenchmarkAutoPlan` / `PathBenchmarkAutoDriver`). The driver teleports to the
  origin, sends each scenario's documented setup commands, verifies the setup
  landed (stone below the player), starts the session through the same entry point
  as the manual command, teleports back to the start position between repeats,
  refills hunger between attempts (outside measured attempts), and respawns on
  death. All numbers come from the one session engine.
- **Server:** local Paper **1.21.11 build 132** (sha256
  `5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba`) + GrimAC
  **2.3.75-078259b**, offline mode, fresh superflat world (bedrock/dirt×2/grass,
  `features:false`), difficulty peaceful, view-distance 10, RCON on 25575,
  bench account(s) pre-OP'd. Client: Fabric dev client under Xvfb.
- **Where each scenario ran:** short-mining locally (valid report
  `short-mining-baritone-20261210-193444.txt`); the other four on GitHub Actions
  via `.github/workflows/pathbench.yml` (artifact `pathbench-baritone-5`, run
  48655347488; an earlier CI run 48646956250 measured the same three walking
  scenarios with matching outcomes). Local long-flight runs were abandoned after
  repeated client-bootstrap deaths under local memory pressure.
- **Setup fixes found while measuring** (ticket-18 scenario definitions, fixed
  here): long-range setups forceload their chunks before filling (fills fail
  atomically on unloaded chunks beyond view distance); the elytra forceload is
  sized to the server's 256-chunk limit (240 chunks); elytra floor/air fills are
  tiled to stay under the 32768-block `/fill` limit. Final terrain per scenario
  is unchanged. Unit tests assert both server limits for every scenario.
- **Reproduce:** `./gradlew runClient` against the server above with the
  `VENDETTA_PATHBENCH_*` environment set (or run the `pathbench` workflow);
  reports land in `run/lambda/path-bench/`. Manual equivalent: build each setup
  from `;pathbench scenario <id>` and run `;pathbench run <scenario> 3 baritone`.

Raw harness reports (per-attempt lines) are preserved with the CI artifacts
`pathbench-baritone-3` / `pathbench-baritone-5` and, for short-mining, in the
local `run/lambda/path-bench/` directory from the measurement session.
