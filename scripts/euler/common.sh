#!/bin/bash
# Common logic of the job scripts: prepares a per-run directory, runs the simulation, writes the metadata.
# Not to be called directly. The job scripts (s0a, s0b, s1, s1_smoke .sbatch) call run_variant.
set -euo pipefail
source "${ABMT_SCRIPTS:?Submit through scripts/euler/submit.sh}/env.sh"

log() { echo "[$(date -Iseconds)] $*"; }
fail() { log "ERROR: $*"; exit 2; }

# run_variant <variant> <config file in the data folder> [extra RunSimulation arguments ...]
# The last iteration and the run name come from env.sh (last_iteration, run_name), so they cannot drift apart.
run_variant() {
	local variant="$1" config="$2"
	shift 2
	local last_iteration name
	last_iteration=$(last_iteration "$variant") || fail "unknown variant $variant"
	name=$(run_name "$variant")

	[ -n "${SCRATCH:-}" ] || fail "SCRATCH is not set"
	: "${RUN_DIR:?RUN_DIR is set by submit.sh}"

	local module
	for module in $EULER_MODULES; do
		module load "$module" || fail "cannot load module $module (edit EULER_MODULES in env.sh)"
	done
	local major
	major=$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+).*/\1/')
	[ "$major" -ge "$JAVA_MIN_MAJOR" ] || fail "Java $major found, Java $JAVA_MIN_MAJOR or later is needed"

	[ -f "$DATA_DIR/$config" ] || fail "$DATA_DIR/$config not found"
	[ -f "$DIST_DIR/$JAR_NAME" ] || fail "$DIST_DIR/$JAR_NAME not found (scripts/euler/build_dist.sh, then upload dist/)"

	mkdir -p "$RUN_DIR/jar" "$RUN_DIR/config" "$RUN_DIR/meta"

	# chained run (submit_chain.sh): the checks of the smoke run must pass before this one starts
	if [ -n "${SMOKE_RUN_DIR:-}" ]; then
		python3 "$ABMT_SCRIPTS/check_s1_smoke.py" "$SMOKE_RUN_DIR" > "$RUN_DIR/meta/smoke_check.txt" 2>&1 \
			|| { cat "$RUN_DIR/meta/smoke_check.txt"; fail "smoke checks of $SMOKE_RUN_DIR failed, not starting"; }
		log "smoke checks of $SMOKE_RUN_DIR passed"
	fi

	# the jar of the run: a copy, so that the run is not changed by a later upload
	cp "$DIST_DIR/$JAR_NAME" "$RUN_DIR/jar/$JAR_NAME"
	( cd "$RUN_DIR/jar" && sha256sum "$JAR_NAME" ) > "$RUN_DIR/meta/jar.sha256"

	# the config of the run: the data files are linked, the config and the small input folders are copied, and the
	# simulation runs inside this folder, so that run_config.xml and all relative paths stay inside the run
	local entry
	for entry in "$DATA_DIR"/*; do
		ln -s "$entry" "$RUN_DIR/config/$(basename "$entry")"
	done
	cp --remove-destination "$DATA_DIR/$config" "$RUN_DIR/config/$config"
	for entry in migrated drt_s1_inputs drt_s1town_inputs; do
		if [ -d "$DATA_DIR/$entry" ]; then
			rm -rf "$RUN_DIR/config/$entry"   # a link (or copy) to the data folder: removes the link, not the target
			cp -r "$DATA_DIR/$entry" "$RUN_DIR/config/$entry"
		fi
	done
	( cd "$RUN_DIR/config" && sha256sum "$config" ) > "$RUN_DIR/meta/config.sha256"
	( cd "$RUN_DIR/config" && { find migrated drt_s1_inputs drt_s1town_inputs -type f 2>/dev/null || true; } | sort | xargs -r sha256sum ) \
		> "$RUN_DIR/meta/inputs.sha256"

	# what code made the run: git describe (and a hash of the working tree state) from the local build
	cp "$DIST_DIR/GIT_DESCRIBE" "$RUN_DIR/meta/git_describe.txt" 2>/dev/null || echo "unknown" > "$RUN_DIR/meta/git_describe.txt"
	cp "$DIST_DIR/GIT_STATUS.sha256" "$RUN_DIR/meta/git_status.sha256" 2>/dev/null || true
	{
		echo "run=$name"
		echo "variant=$variant"
		echo "config=$config"
		echo "last_iteration=$last_iteration"
		echo "seed=$RANDOM_SEED"
		echo "threads=$THREADS qsim_threads=$QSIM_THREADS cpus=$CPUS xmx=$JAVA_XMX"
		echo "flow_capacity_factor=$FLOW_CAP_FACTOR storage_capacity_factor=$STORAGE_CAP_FACTOR"
		echo "modules=$EULER_MODULES"
		echo "slurm_job_id=${SLURM_JOB_ID:-} node=$(hostname) started=$(date -Iseconds)"
		java -version 2>&1
	} > "$RUN_DIR/meta/run.txt"

	log "Run $name: config $config, iterations 0 to $last_iteration, run directory $RUN_DIR"
	local command=(java -Xmx"$JAVA_XMX" -cp "$RUN_DIR/jar/$JAR_NAME" org.eqasim.switzerland.ch_cmdp.RunSimulation
		--config-path "$config"
		--config:controller.lastIteration "$last_iteration"
		--config:controller.outputDirectory "$RUN_DIR/output"
		--config:global.randomSeed "$RANDOM_SEED"
		--config:global.numberOfThreads "$THREADS"
		--config:qsim.numberOfThreads "$QSIM_THREADS"
		--config:qsim.flowCapacityFactor "$FLOW_CAP_FACTOR"
		--config:qsim.storageCapacityFactor "$STORAGE_CAP_FACTOR"
		--config:qsim.startTime "$QSIM_START_TIME"
		--config:qsim.simStarttimeInterpretation "$QSIM_START_INTERPRETATION"
		--config:qsim.delayInstantTeleportationArrivals "$QSIM_DELAY_INSTANT_TELEPORT_ARRIVALS"
		--config:controller.writeEventsInterval "$last_iteration"
		--config:controller.writePlansInterval "$last_iteration"
		"$@")
	printf '%q ' "${command[@]}" > "$RUN_DIR/meta/command.txt"
	echo >> "$RUN_DIR/meta/command.txt"

	cd "$RUN_DIR/config"
	set +e
	"${command[@]}" > "$RUN_DIR/run.log" 2>&1
	local code=$?
	set -e

	# MATSim deletes an existing output folder at the start, so the metadata is copied into it only now
	mkdir -p "$RUN_DIR/output/meta"
	cp -r "$RUN_DIR/meta/." "$RUN_DIR/output/meta/"
	echo "exit_code=$code finished=$(date -Iseconds)" >> "$RUN_DIR/output/meta/run.txt"
	log "Run $name finished with exit code $code"
	exit "$code"
}
