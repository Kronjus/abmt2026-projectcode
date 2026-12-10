# Euler runbook: re-running S1 after the free-flow routing fix

S1 runs made before commit `06f28e5` used wrong DRT ride times and distances. This walks through re-running them.
S0, S0a and S0b are not affected by the bug. What exists on Euler and how runs are named: `EULER_LAYOUT.md`.

Blocks marked `powershell` run on your PC, in the repository root. Blocks marked `bash` run on Euler, inside
`ssh euler`. Do not paste one into the other. Outside the ETH network, connect the ETH VPN first.

Variables such as `$R` only last as long as the PowerShell window. In a new window, set them again:

```powershell
$R = (ssh euler 'bash -lc ''echo $SCRATCH''') + "/abmt"
$R                                                    # /cluster/scratch/jujansen/abmt
```

## 0. One-time SSH setup

```powershell
ssh-keygen -t ed25519 -f "$HOME\.ssh\id_euler"        # set a passphrase

Add-Content "$HOME\.ssh\config" @'

Host euler
    HostName euler.ethz.ch
    User jujansen
    IdentityFile ~/.ssh/id_euler
'@

# install the public key on Euler (asks for your ETH password once)
Get-Content "$HOME\.ssh\id_euler.pub" |
    ssh euler "mkdir -p ~/.ssh && chmod 700 ~/.ssh && tr -d '\r' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
```

Never put your ETH password in a file. So that you type the passphrase only once, in an **administrator** PowerShell:

```powershell
Set-Service ssh-agent -StartupType Automatic; Start-Service ssh-agent
```

Then in a normal PowerShell:

```powershell
ssh-add "$HOME\.ssh\id_euler"
ssh euler hostname                                    # should print a login node name
```

## 1. Build the jar (a few minutes)

`scripts/euler/build_dist.sh` fails under Git Bash here (`JAVA_HOME` path format), so this is its PowerShell
equivalent. `JAVA_HOME` must point to a JDK of version 25 or later.

```powershell
git checkout drt-implementation; git pull
$env:JAVA_HOME                                        # e.g. C:\Users\jj\.jdks\openjdk-26
mvn -B -o package -DskipTests -Pstandalone -pl core,switzerland "-Dmatsim.preferLocalDtds=true"
```

Only if it ends in `BUILD SUCCESS`:

```powershell
New-Item -ItemType Directory -Force dist | Out-Null
& "C:\Program Files\Git\bin\bash.exe" -c 'mkdir -p dist && cp switzerland/target/switzerland.jar dist/switzerland-2.0.0.jar && git describe --always --dirty --tags > dist/GIT_DESCRIBE && (git status --porcelain; git diff HEAD) | sha256sum > dist/GIT_STATUS.sha256 && cd dist && sha256sum switzerland-2.0.0.jar > JAR.sha256'
Get-Content dist\GIT_DESCRIBE                         # must be 06f28e5 or later
```

Check the date of `dist\switzerland-2.0.0.jar`: it must be from this build.

If the build fails on a missing dependency, run `mvn -B dependency:go-offline` once.

## 2. Sync the scripts to Euler

The repository is **not** cloned on Euler. Only `*.sh` and `*.sbatch` go to `$R/scripts/euler`, with LF line endings
(CRLF breaks `sbatch`).

```powershell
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

## 3. Upload the jar and the data

```powershell
ssh euler "mkdir -p $R/dist $R/data"

# the jar (every time the code changes)
scp (Get-ChildItem dist).FullName "euler:$R/dist/"

# the scenario data (the fix does not change it; upload again anyway, Euler deletes old files on $SCRATCH)
tar -czf "$env:TEMP\abmt_data.tgz" --exclude=*.log --exclude=*.exit -C data/Fribourg_10pct .
scp "$env:TEMP\abmt_data.tgz" "euler:$R/"
ssh euler "tar -xzf $R/abmt_data.tgz -C $R/data && rm $R/abmt_data.tgz"
Remove-Item "$env:TEMP\abmt_data.tgz"
```

Euler removes files on `$SCRATCH` after about two weeks. If `scp` hangs at `Sending subsystem: sftp`, use `scp -O`.

## 4. Smoke run first

```bash
cd $SCRATCH/abmt
export EULER_MODULES="stack/2024-06 openjdk/25.0.2_10"     # needed in every new Euler session
bash scripts/euler/submit.sh s1_smoke --dry-run            # checks that everything is there
bash scripts/euler/submit.sh s1_smoke
squeue -u $USER                                            # empty = the job has ended
```

`submit.sh` prints the run directory, `r/s1_smoke_3it_seed518745_<MMDD-HHMM>`. When the job has ended:

```bash
grep exit_code <run directory>/output/meta/run.txt         # must be exit_code=0
tail -n 30 <run directory>/run.log                         # if it is not
```

## 5. Check the smoke run

```powershell
$RUN = "s1_smoke_3it_seed518745"
$STAMP = "<MMDD-HHMM>"                                # from the run directory name
New-Item -ItemType Directory -Force "results\$RUN" | Out-Null
scp -r "euler:$R/r/${RUN}_$STAMP/output" "results\$RUN\"

.venv\Scripts\python.exe scripts\euler\check_s1_smoke.py "results\$RUN\output"

# the check for this bug: the longest stop-pair ride time
.venv\Scripts\python.exe -c "import pandas as pd; d=pd.read_csv('results/$RUN/output/drt_pseudo_schedule_iter0.csv.gz'); print((d.ride_s/60).describe())"
```

Expected for the last command: max about **30 min** (22.7 min fastest path x detour factor 1.3) and median about
8 min. Before the fix they were 450 and 20 min. If you still see hundreds of minutes, the old jar ran: stop here.

## 6. Full S1 run (about 1 h)

```bash
cd $SCRATCH/abmt
export EULER_MODULES="stack/2024-06 openjdk/25.0.2_10"
bash scripts/euler/submit.sh s1
```

You get a mail when it ends. Check `exit_code=0` as in step 4.

## 7. Download (about 1 GB)

```powershell
$RUN = "s1_60it_seed518745"
$STAMP = "<MMDD-HHMM>"
New-Item -ItemType Directory -Force "results\$RUN" | Out-Null
scp -r "euler:$R/r/${RUN}_$STAMP/output" "results\$RUN\"
```

The old `results\s1_60it` (superseded) stays untouched, for comparison.

**Several runs at once (decided 2026-12-10).** Do not copy them with `scp -r`: a run has about 3,100 files, copied one
at a time (18 runs, about 17 GB, took well over half an hour). Pack each run into one `tar` on Euler instead. No
compression: about 88 % of the bytes are already `.gz` or `.png`. Or download only the files the analysis needs.
The speed-up has not been measured, and neither have these commands:

```powershell
ssh euler "tar -cf $R/$RUN.tar -C $R/r/${RUN}_$STAMP output meta run.log"
New-Item -ItemType Directory -Force "results\$RUN" | Out-Null
scp "euler:$R/$RUN.tar" "results\$RUN\"
tar -xf "results\$RUN\$RUN.tar" -C "results\$RUN"
```

The archive stays on `$SCRATCH` and in `results\$RUN`; delete both once the extracted files are checked.

## 8. Analyse

1. In the first code cell of `scripts/drtpt/analyse_s1.ipynb`, change both `results/s1_60it` paths (`RUN_DIR`,
   `FIG_DIR`) to `results/s1_60it_seed518745`.
2. Run all cells.
3. Cohort check:

```powershell
.venv\Scripts\python.exe scripts\euler\cohort_check.py --s0a results\s0a_60it --s1 results\s1_60it_seed518745
```

## 9. Optional: second seed, for the seed-to-seed spread

On Euler (submits S0a and S1 with seed 271828):

```bash
cd $SCRATCH/abmt
export EULER_MODULES="stack/2024-06 openjdk/25.0.2_10"
bash scripts/euler/submit_seed.sh 271828 --dry-run
bash scripts/euler/submit_seed.sh 271828
```

Download both runs as in step 7 (`$RUN = "s0a_60it_seed271828"` and `$RUN = "s1_60it_seed271828"`), then:

```powershell
.venv\Scripts\python.exe scripts\euler\seed_spread.py `
    --s0a results\s0a_60it results\s0a_60it_seed271828 `
    --s1  results\s1_60it_seed518745 results\s1_60it_seed271828
```

## Afterwards

Replace the old S1 numbers in `NOTES_discovery.md` (section 22) and `DRT_IMPLEMENTATION_SUMMARY.md`, and in your
report. Update the run table in `EULER_LAYOUT.md`.
