# Euler layout and run history (ABMT 2026, Fribourg 10 %)

Context file for Claude Code: what exists on the ETH Euler cluster and in the local `results/` folder, and how the
runs are named. Written 2026-12-10 from the scripts in `scripts/euler/` and from what was seen during the Euler
sessions. Items marked **(not verified)** were not seen directly. Refresh them with the commands at the end.

Since 2026-12-10 the PC has an SSH key for Euler (`Host euler` in `~/.ssh/config`, key `~/.ssh/id_euler`, loaded into
the Windows `ssh-agent`), so Claude Code can reach Euler from **PowerShell** (not from Git Bash, which does not see that
agent). That is access, not permission: upload, submit or delete on Euler only when the user asks for it. By default
the user starts every real-scenario run. Do not launch real-scenario simulations locally (see `CLAUDE.md`). Step by
step: `euler_runbook.md`.

## Account and paths

- Euler user: `jujansen` (ETH). Login node example: `eu-login-49`.
- Working root `$RUN_ROOT` = `/cluster/scratch/jujansen/abmt` (under `$SCRATCH`).
- Scratch is auto-deleted after about 2 weeks and has no backup. Anything worth keeping must be copied to the PC.
- Java: module `openjdk/25.0.2_10` with `stack/2024-06`. The default in `env.sh` (`openjdk/25`) is only an
  assumption, so the user exports `EULER_MODULES="stack/2024-06 openjdk/25.0.2_10"` before submitting.

## Directory tree on Euler

```
/cluster/scratch/jujansen/abmt/            $RUN_ROOT
├── data/                                  the scenario, uploaded as is (local data/Fribourg_10pct)
│   ├── fribourg_config*.xml               configs: s0 / s0a / s0b / s1 variants
│   ├── migrated/                          migrated mode parameters (S0a = new PT terms at zero, S0b = fitted)
│   ├── drt_s1_inputs/                     DRT inputs of S1
│   └── ...                                network, population, schedule, facilities
├── dist/                                  built locally by scripts/euler/build_dist.sh, then uploaded
│   ├── switzerland-2.0.0.jar              shaded jar (about 137 MB), copy of switzerland/target/switzerland.jar
│   ├── GIT_DESCRIBE, GIT_STATUS.sha256, JAR.sha256
├── scripts/euler/                         the *.sh and *.sbatch files synced from the PC (plus a few old *.py, unused)
│                                          (see "Updating the scripts on Euler"). The repo is NOT cloned on Euler
├── r/                                     one directory per submission, never reused
│   └── <run name>_<MMDD-HHMM>/
│       ├── jar/                           the run's own copy of the jar
│       ├── config/                        links to data/*; config, migrated/, drt_s1_inputs/ are copied
│       ├── meta/                          jar.sha256, config.sha256, inputs.sha256, git_describe.txt,
│       │                                  git_status.sha256, run.txt, command.txt
│       ├── output/                        the MATSim output (what is downloaded); meta/ is copied into it at the end
│       └── run.log                        stdout/stderr of the simulation
├── logs/                                  SLURM logs: abmt-<run name>-<job id>.log
└── run_base60.sh                          OLD single-run script, superseded. Do not use (see below)
```

## Local layout (PC)

```
abmt2026-projectcode/
├── dist/                                  output of build_dist.sh (gitignored), uploaded to $RUN_ROOT/dist
├── data/Fribourg_10pct/                   scenario, gitignored. Old outputs in it are NOT uploaded
└── results/                               gitignored; downloads from Euler
    ├── s1_60it/output/                    S1 run (output folder), superseded
    ├── s1_smoke_3it_seed518745/output/    smoke run with the fix
    ├── s1_60it_seed518745/output/         full S1 run with the fix (the valid S1)
    ├── s1_60it_seed518745/analysis/       its notebook figures and CSVs
    ├── s0a_60it_seed<seed>/, s1_60it_seed<seed>/   the 18 replications (output/, meta/, run.log)
    ├── seed_spread_10seeds.csv            S0a vs S1 over ten seeds
    ├── s1_60it/analysis/                  notebook figures and CSVs (analyse_s1.ipynb)
    ├── s0a_60it/                          S0a run, files directly inside (no output/ subfolder)
    ├── s0b_60it/                          S0b run, files directly inside
    ├── euler_run_records/                 run.log, meta and SLURM logs of the deleted runs
    └── s0_old_60it/output/                the notebook expects the old S0 run here (not verified that it exists)
```

Target for downloads: `results/<run name>/output` (the layout `submit.sh` prints). The S0a download was made with the
files directly in `results/s0a_60it`; the helper scripts accept both layouts.

## Runs on Euler

On 2026-12-10 the run folders `s0a_60it_1207-1531`, `s0b_60it_1207-1531`, `s1-1207-1251`, `s1_smoke-1207-1246` and
`s1-1207-1245` were **deleted from Euler**. The outputs of S0a, S0b and the old S1 are on the PC (checked file by file
with sha256); their `run.log`, `meta/` and the SLURM logs are in `results/euler_run_records/`. The old smoke run was
not kept. The table below is the history; of these runs, those of 2026-12-10 are still in `r/`.

| Run directory under `r/` | Job id | Code (git) | Result |
|---|---|---|---|
| `s1-1207-1251` (made before the naming scheme) | 23919740 | `266a4c9` | S1, 60 iterations, 51 min, COMPLETED, exit 0 |
| `s0a_60it_1207-1531` | 23936001 | `eebdd16` | S0a, 60 iterations, 56 min, COMPLETED |
| `s0b_60it_1207-1531` | 23936013 | `eebdd16` | S0b, 60 iterations, 50 min, COMPLETED |
| `s1_smoke-1207-1246` (old name) | 23919080 | `266a4c9` | S1 smoke, 9 min, COMPLETED, exit 0 (superseded) |
| `s1-1207-1245` (old name) | none | none | no `run.txt` or `git_describe.txt`, looks like an aborted submission |
| `s1_smoke_3it_seed518745_1210-1436` | 24334432 | `afca4b1` | S1 smoke with the fix, 7 min, COMPLETED, exit 0 |
| `s1_60it_seed518745_1210-1452` | 24335921 | `afca4b1` | full S1 re-run with the fix, 60 iterations, 59 min, COMPLETED, exit 0 |
| `s0a_60it_seed<seed>_1210-1618/1619`, `s1_60it_seed<seed>_1210-1618/1619` | 24344024 to 24344137 | `afca4b1` | 18 replication runs (9 seeds x S0a, S1), 27 to 68 min, all COMPLETED, exit 0; downloaded 2026-12-10 |
| `s1town_smoke_3it_seed518745_1210-2330` | 24389669 | `afca4b1` | smoke run of S1 town-only (only line 533 replaced), submitted 2026-12-10 |
| `s1town_60it_seed518745_1210-2330` | 24389671 | `afca4b1` | full S1 town-only run, starts only if the smoke run passes, submitted 2026-12-10 |

- **The S1 run is superseded.** It was built from `266a4c9`, before commit `06f28e5`, which fixed wrong DRT ride times and
  distances. Its DRT service figures and mode-share effects are provisional. S0, S0a and S0b are not affected by the bug.
  Its re-run is `s1_60it_seed518745_1210-1452`, downloaded to the PC on 2026-12-10; use that one.
- **Smoke run with the fix (2026-12-10):** all checks of `check_s1_smoke.py` passed. Expected stop-pair ride time at
  iteration 0: median 7.6 min, max 28.1 min (superseded S1: 20.2 and 450.5). DRT requests of iterations 0 to 3
  (60, 76, 95, 103) are close to the superseded run (59, 74, 93, 101): four iterations say nothing yet about demand.
- All completed runs used 12 CPUs, 24 GB, `-Xmx12g`; all but the 18 replications used seed 518745.
- Jar hashes: S1 `91d51f7e…`, S0a/S0b `c6108f0f…` (full hashes in each run's `meta/jar.sha256`).
- The S1 and S0a runs use different jars. The diff `266a4c9..eebdd16` only adds routing-mode trip labels to every run,
  shared qsim start settings, run naming, mail and docs. The `output_config.xml` files of S1 and S0a agree on startTime,
  simStarttimeInterpretation, delayInstantTeleportationArrivals, flow/storage capacity, threads and seed, so S0a vs S1 is a
  like-for-like comparison.
- First base-case runs outside `r/`: **(not verified)** whether anything of them is still there.
- Ten seeds per variant (S0a, S1): 518745 plus the replications 271828, 314159, 141421, 161803, 173205, 223606,
  264575, 577215, 662607 (`REPLICATION_SEEDS` in `env.sh`). The S0a run of seed 518745 used jar `eebdd16`, all others
  of S0a and S1 `afca4b1`; the Java code between the two differs only in `FreeFlowTimes` (DRT only, inactive in S0a).

## Naming and settings (single source: `scripts/euler/env.sh`)

- Variants: `s0a`, `s0b`, `s1`, `s1_smoke` (job script `<variant>.sbatch`, argument of `submit.sh`).
- Run name: `<variant>_<last iteration>it_seed<seed>`, e.g. `s0a_60it_seed518745`. Runs made before the seed was in the
  name are `s0a_60it`, `s0b_60it`, `s1_60it`, all seed 518745.
- SLURM job name `abmt-<run name>`. Run directory `r/<run name>_<MMDD-HHMM>`.
- Identical for all runs: 12 CPUs, `MEM_PER_CPU=2000M`, `JAVA_XMX=12g`, 6 h time limit, flow capacity 0.1, storage
  capacity 0.1778 (= 0.1^0.75), qsim start settings `00:00:00 / onlyUseStarttime / delayInstantTeleportationArrivals=true`.
- Iterations: 60 for S0a, S0b and S1; 3 for `s1_smoke`. Events and plans are written at the last iteration only.
- Mail: `END,FAIL` to the account's default address (`MAIL_USER` empty).
- Only the seed may differ between runs of a variant (`SEED=<n>` in the shell).

## Scripts

- `mvn package` alone does not update `dist/`: check the date of the jar there before uploading.
- `scripts/euler/build_dist.sh` builds `dist/` locally. It fails under the user's Git Bash because of the `JAVA_HOME` path
  format. The manual PowerShell equivalent is used instead: set `$env:JAVA_HOME`, run
  `mvn -B -o package -DskipTests -Pstandalone -pl core,switzerland "-Dmatsim.preferLocalDtds=true"` (the `-D` option must be
  quoted in PowerShell), copy `switzerland/target/switzerland.jar` to `dist/switzerland-2.0.0.jar`, then write
  `GIT_DESCRIBE`, `GIT_STATUS.sha256` and `JAR.sha256`.
- `scripts/euler/submit.sh <s0a|s0b|s1|s1_smoke> [--dry-run]` (on Euler) makes the run directory and calls `sbatch`.
- `scripts/euler/submit_seed.sh <seed>` submits S0a and S1 with the same seed.
- `scripts/euler/submit_chain.sh s1|s1town` submits a smoke run and the full run behind it (starts only if the smoke checks pass).
- `scripts/euler/common.sh` (`run_variant`) copies jar and config into the run, writes `meta/`, runs
  `org.eqasim.switzerland.ch_cmdp.RunSimulation`, and copies `meta/` into `output/`.
- Analysis helpers (local): `compare_runs.py`, `check_s1_smoke.py`, `cohort_check.py`, `seed_spread.py`, `run_outputs.py`,
  and the notebook `analyse_s1.ipynb`, which compares S1 with S0a.

## Updating the scripts on Euler (no git clone)

The Euler scripts change from time to time. Euler only needs the shell scripts, not the repository (no Java source, no
git history, no Python helpers: those run on the PC). `submit.sh` finds `env.sh`, `common.sh` and the `.sbatch` files
relative to its own location, so the folder can sit anywhere. We keep it at `$RUN_ROOT/scripts/euler`.

Run in PowerShell in the repository root. It converts the line endings to LF locally (CRLF breaks `sbatch`), packs
only `*.sh` and `*.sbatch`, uploads one archive and unpacks it over the old files:

```powershell
$R = (ssh euler 'bash -lc ''echo $SCRATCH''') + "/abmt"
$tmp = Join-Path $env:TEMP "euler_scripts"
Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory $tmp | Out-Null
Get-ChildItem scripts\euler\* -Include *.sh,*.sbatch | ForEach-Object {
    $text = [IO.File]::ReadAllText($_.FullName) -replace "`r`n", "`n"
    [IO.File]::WriteAllText((Join-Path $tmp $_.Name), $text, (New-Object Text.UTF8Encoding $false))
}
tar -czf "$env:TEMP\euler_scripts.tgz" -C $tmp .
scp "$env:TEMP\euler_scripts.tgz" "euler:$R/"
ssh euler "mkdir -p $R/scripts/euler && tar -xzf $R/euler_scripts.tgz -C $R/scripts/euler && rm $R/euler_scripts.tgz && chmod +x $R/scripts/euler/*.sh"
Remove-Item "$env:TEMP\euler_scripts.tgz", $tmp -Recurse -Force
```

Then check on Euler: `cd $SCRATCH/abmt && bash scripts/euler/submit.sh s1_smoke --dry-run`.

- Files with the same name are overwritten. A script deleted from the repo stays on Euler until removed by hand.
- Runs already made are not affected: each run has its own copy of the jar and the config in `r/<run>/`.
- Commands that other notes write as `cd ~/abmt-code && bash scripts/euler/submit.sh ...` become
  `cd $SCRATCH/abmt && bash scripts/euler/submit.sh ...` here.
- The jar is uploaded separately to `dist/` (via `build_dist.sh` or the manual PowerShell build). The scripts and the jar
  are built from the same local working tree, so they cannot drift apart as they could with a `git pull`.

## Pitfalls already met

- Do not clone the repo on Euler. A runbook from Claude Code suggests `git clone ... ~/abmt-code`. It is not needed (see above),
  needs GitHub access from Euler, and a `git pull` only brings what was pushed, not the local working tree the jar was built from.

- Entry point must be `ch_cmdp.RunSimulation`, not `ch.RunSimulation`.
- Files with CRLF line endings break `sbatch`. Fix with `sed -i 's/\r$//' <file>`.
- `overwriteFiles=deleteDirectoryIfExists`: MATSim deletes an existing output directory. Never reuse a run directory.
- `run_base60.sh` on Euler points to a folder that was renamed and would delete an existing output directory. Use
  `submit.sh` instead.
- `scp` once hung at "Sending subsystem: sftp" after the password prompt. It worked again after the folders were opened in
  MobaXterm. Cause not established. Workarounds: `scp -O`, tar over ssh, MobaXterm SFTP.
- Do not run PowerShell commands (`scp ...`) inside the Euler ssh session.

## Refresh this file (run on Euler, paste the output back)

```bash
cd /cluster/scratch/jujansen/abmt
ls -la . data dist scripts/euler r logs
du -sh r/*
sacct -u jujansen -S 2026-12-01 --format=JobID,JobName%40,State,Elapsed,ExitCode
for d in r/*/; do echo "$d"; head -3 "$d/output/meta/run.txt" 2>/dev/null; done
```
