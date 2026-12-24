#!/usr/bin/env bash
# =============================================================================
#  Web Insight Report — Docker Test Runner
#  Builds the JMeter image and runs the plugin inside a container (E16, E17), and
#  drives JMeter's own window on a virtual display in one (E38 to E41): the
#  listener's panel, Start, Stop and the Rebuild button, with a real mouse and
#  keyboard, never on this machine's screen (M-WIR-COMPATIBILITY-01).
#
#  --only E16,E38 runs the scenarios listed.
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

ONLY=""
case "${1:-}" in
    "") ;;
    --only) ONLY=",${2:-},"
            [[ "$ONLY" != ",," ]] || { echo "--only takes ids, like E16,E38" >&2; exit 2; } ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
esac
wanted() { [[ -z "$ONLY" || "$ONLY" == *",$1,"* ]]; }

# Keep the JMeter version in one place: it names the image tag AND the in-container
# install path. Overriding IMAGE_NAME alone used to leave CONTAINER_EXT pointing at
# 5.6.3, so the plugin was mounted somewhere the image never scans and every test
# failed with "report not generated".
JMETER_VERSION="${JMETER_VERSION:-5.6.3}"
IMAGE_NAME="${IMAGE_NAME:-jmeter-webinsight-test:$JMETER_VERSION}"
DOCKER_RESULTS="$RESULTS_DIR/docker"
# Path the plugin is mounted to inside the container.
CONTAINER_EXT="/opt/apache-jmeter-$JMETER_VERSION/lib/ext"

# Docker wants HOST paths in native form and CONTAINER paths in POSIX form. On Git Bash
# (MSYS) any argument that looks like a POSIX path is rewritten before it reaches docker,
# so "-v /d/x:/opt/y" arrives as "-v D:\x;C:\Program Files\Git\opt\y" and the mount is
# silently wrong. Disable that rewriting and convert the host side ourselves.
#
# The suppression is applied per docker invocation via `docker_cmd`, NOT exported for the
# whole script: MSYS2_ARG_CONV_EXCL='*' turns off argument conversion for every command,
# and Maven's Git Bash wrapper needs it — with the variable exported, `mvn` dies with
# "Could not find or load main class org.codehaus.plexus.classworlds.launcher.Launcher"
# and build_plugin fails before a single container starts.
#
# DOCKER_USER exists for a related reason: a bind mount shadows the image's ownership, so on a
# Linux host the container's uid must match the invoking user or /results is not writable and
# the report cannot be written. On Docker Desktop (Windows/macOS) the mount is translated and
# a host uid would be meaningless, so it stays empty there.
DOCKER_USER=()
DOCKER_ENV=()
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*)
        DOCKER_ENV=(MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*')
        host_path() { cygpath -m "$1"; }
        ;;
    Darwin*)
        host_path() { printf '%s\n' "$1"; }
        ;;
    *)
        host_path() { printf '%s\n' "$1"; }
        if command -v id >/dev/null 2>&1; then
            DOCKER_USER=(--user "$(id -u):$(id -g)")
        fi
        ;;
esac

# Run docker with the path-conversion suppression scoped to this one command.
docker_cmd() { env ${DOCKER_ENV[@]+"${DOCKER_ENV[@]}"} docker "$@"; }

print_banner "Docker Test Runner — Web Insight Report"

if ! docker_cmd info >/dev/null 2>&1; then
    echo "ERROR: Docker daemon is not running. Start Docker Desktop and retry." >&2
    exit 1
fi

# --- Build plugin (host-side; the container only runs it) ---
# SKIP_BUILD=1: the caller built this tree's JAR, as run-family-g-tests.sh already allows. Under
# run-release.sh it must: the other runners use target/ while this one runs, and build_plugin's
# `mvn clean` pulled it out from under the regression's own Maven run (2026-11-25).
if [[ "${SKIP_BUILD:-0}" == "1" ]]; then
    echo "[BUILD] SKIP_BUILD=1 — using the plugin ${PLUGIN_VERSION} already built"
else
    build_plugin || exit 1
fi
require_plugin_jar

# --- Build image ---
echo "[DOCKER] Building JMeter image $IMAGE_NAME ..."
if ! docker_cmd build -t "$IMAGE_NAME" --build-arg "JMETER_VERSION=$JMETER_VERSION" \
        -f "$(host_path "$PROJECT_DIR/docker/Dockerfile.jmeter")" "$(host_path "$PROJECT_DIR/docker")"; then
    echo "[DOCKER] Image build FAILED" >&2
    exit 1
fi

# -----------------------------------------------------------------------------
#  run_docker_test <id> <name> <jmx> <extra args...>
#
#  Only the shaded fat JAR is mounted — it already contains jmeter-report-core,
#  so mounting core separately would risk duplicate classes on the classpath.
# -----------------------------------------------------------------------------
run_docker_test() {
    local id="$1" name="$2" jmx="$3"
    shift 3
    local out_dir="$DOCKER_RESULTS/$id"
    mkdir -p "$out_dir"

    echo ""
    echo "--- $id: $name ---"
    docker_cmd run --rm ${DOCKER_USER[@]+"${DOCKER_USER[@]}"} \
        -v "$(host_path "$PLUGIN_JAR"):$CONTAINER_EXT/$(basename "$PLUGIN_JAR")" \
        -v "$(host_path "$TEST_PLANS/$jmx"):/test/$jmx" \
        -v "$(host_path "$out_dir"):/results" \
        "$IMAGE_NAME" \
        -n -t "/test/$jmx" \
        -l /results/results.jtl \
        -Jwebinsight.report.output=/results \
        -Jwebinsight.report.filename="$id-docker-report.html" \
        -Jwebinsight.report.title="$id: $name" \
        "$@"

    if file_exists "$out_dir/$id-docker-report.html"; then
        record "$id" "$name" PASS "report generated"
    else
        record "$id" "$name" FAIL "report not generated"
    fi
}

wanted E16 && run_docker_test E16 "Docker Basic Test" docker-test.jmx \
    -Jthreads=10 -Jduration=30 -Jrampup=5

wanted E17 && run_docker_test E17 "Docker Full Load" full-load-test.jmx \
    -Jthreads_browse=20 -Jthreads_shop=15 -Jthreads_api=10 -Jthreads_admin=5 \
    -Jduration=120 -Jrampup=20

# -----------------------------------------------------------------------------
#  E38 to E41 — JMeter's window (M-WIR-COMPATIBILITY-01)
#
#  An image with a virtual display on top of the one above. The plan replays the
#  goldens' plain.jtl as live samples (test-plans/gui/replay-plan.js), so a run in
#  the window and one without it hold the same samples and must write the same
#  files. test-plans/gui/GuiDriver.java clicks and types, gui-run.js says what and
#  judges what the window showed and what the runs left.
# -----------------------------------------------------------------------------
GUI_IMAGE="${GUI_IMAGE:-jmeter-webinsight-gui-test:$JMETER_VERSION}"
GUI="$TEST_PLANS/gui"
GUI_DRIVER="$DOCKER_RESULTS/gui-driver"

gui_setup() {
    local tool
    for tool in node javac jar; do
        command -v "$tool" >/dev/null 2>&1 || { echo "$tool is not on PATH"; return 1; }
    done
    rm -rf "$GUI_DRIVER" && mkdir -p "$GUI_DRIVER/classes" || { echo "could not make $GUI_DRIVER"; return 1; }
    printf 'Premain-Class: GuiDriver\n' > "$GUI_DRIVER/manifest.txt"
    # The image's Java is 21, whatever this machine's is
    javac --release 21 -d "$(host_path "$GUI_DRIVER/classes")" "$(host_path "$GUI/GuiDriver.java")" > "$GUI_DRIVER/javac.log" 2>&1 \
        && jar cfm "$(host_path "$GUI_DRIVER/gui-driver.jar")" "$(host_path "$GUI_DRIVER/manifest.txt")" \
            -C "$(host_path "$GUI_DRIVER/classes")" . >> "$GUI_DRIVER/javac.log" 2>&1 \
        || { echo "the driver did not compile, see $GUI_DRIVER/javac.log"; return 1; }
    echo "[DOCKER] Building the image with a display, $GUI_IMAGE ..." >&2
    docker_cmd build -t "$GUI_IMAGE" --build-arg "BASE_IMAGE=$IMAGE_NAME" \
        -f "$(host_path "$PROJECT_DIR/docker/Dockerfile.jmeter-gui")" "$(host_path "$PROJECT_DIR/docker")" \
        > "$GUI_DRIVER/image.log" 2>&1 || { echo "the image with a display did not build, see $GUI_DRIVER/image.log"; return 1; }
}

# gui_container <image> <scenario dir> <log> <language flags> <JMeter arguments...>
# Everything in UTC. The English flags are JMeter's own default, written out so that every run says its language.
gui_container() {
    local image="$1" dir="$2" log="$3" language="$4" agent=""
    shift 4
    [[ "$image" != "$GUI_IMAGE" ]] || agent=" -javaagent:/driver/gui-driver.jar=/results/steps.txt"
    # A window that never ends its steps must not hang the suite
    docker_cmd run --rm --stop-timeout 1 ${DOCKER_USER[@]+"${DOCKER_USER[@]}"} \
        -e "JMETER_LANGUAGE=$language" -e "JVM_ARGS=-Duser.timezone=UTC$agent" \
        -v "$(host_path "$PLUGIN_JAR"):$CONTAINER_EXT/$(basename "$PLUGIN_JAR"):ro" \
        -v "$(host_path "$TEST_PLANS/goldens"):/goldens:ro" \
        -v "$(host_path "$GUI_DRIVER"):/driver:ro" \
        -v "$(host_path "$dir"):/results" \
        "$image" -j "/results/$log" -Jreplay.file=/goldens/plain.jtl "$@" > "$dir/$log.console" 2>&1
}

ENGLISH="-Duser.language=en -Duser.region=EN"

# gui_reference <scenario dir> <results file the rebuild read>: the two runs the window's are held to. Both write to
# /results/report, as the window's did, so nothing in the files differs but the moment.
gui_reference() {
    local dir="$1" results="$2"
    rm -rf "$dir/report" "$dir/results.jtl"
    gui_container "$IMAGE_NAME" "$dir" without-gui.log "$ENGLISH" -n -t /results/plan.jmx -Jjmeterengine.nongui.port=0
    mv "$dir/report" "$dir/without-gui" 2>/dev/null
    rm -rf "$dir/report"
    gui_container "$IMAGE_NAME" "$dir" dash-g.log "$ENGLISH" -g "/results/$results" -o /results/report \
        -Jjmeter.reportgenerator.temp_dir=/tmp/report-generator \
        -Jjmeter.reportgenerator.exporter.webinsight.classname=com.jmeterwebinsightreport.report.exporter.WebInsightDataExporter \
        -q /results/dash-g.properties   # what the panel's fields say
    mv "$dir/report" "$dir/dash-g" 2>/dev/null
}

# run_gui_test <id> <name> <results file> <language code> <language flags> <JMeter arguments...>
run_gui_test() {
    local id="$1" name="$2" results="$3" code="$4" language="$5" dir="$DOCKER_RESULTS/${1}${4}" summary
    local scenario="$id"
    shift 5
    wanted "$id" || return 0
    echo ""
    echo "--- $id: $name ---"
    rm -rf "$dir" && mkdir -p "$dir"
    # On a Linux host the container's user is another one
    chmod 777 "$dir"
    if [[ -n "$GUI_PROBLEM" ]]; then record "$id" "$name" FAIL "$GUI_PROBLEM"; return 0; fi
    if ! node "$GUI/gui-run.js" prepare "$dir" "$scenario" > "$dir/prepare.log" 2>&1; then
        record "$id" "$name" FAIL "the scenario was not written: $(tail -1 "$dir/prepare.log")"; return 0
    fi
    printf '%s' "$code" > "$dir/language"
    gui_container "$GUI_IMAGE" "$dir" gui.log "$language" -t /results/plan.jmx "$@"
    [[ -z "$results" ]] || gui_reference "$dir" "$results"
    node "$GUI/gui-run.js" judge "$dir" "$scenario" > "$dir/judge.log" 2>&1
    grep -v '^PASS ' "$dir/judge.log" | cut -c1-400 | sed 's/^/    /'
    summary="$(tail -1 "$dir/judge.log")"
    if grep -q '^[0-9]* checks: .*, 0 fail$' "$dir/judge.log"; then
        record "$id" "$name" PASS "$summary -- see $dir/judge.log"
    else
        record "$id" "$name" FAIL "$summary -- see $dir/judge.log"
    fi
}

if wanted E38 || wanted E39 || wanted E40 || wanted E41; then
    GUI_PROBLEM="$(gui_setup)" || GUI_PROBLEM="${GUI_PROBLEM:-the GUI scenarios could not be set up}"
    run_gui_test E38 "GUI: the panel, Start twice, Rebuild" second-run.jtl "" "$ENGLISH"
    run_gui_test E39 "GUI: Stop in the middle" stopped.jtl "" "$ENGLISH" -Jreplay.delay=20
    run_gui_test E40 "GUI: a plan of expressions, opened and saved" "" "" "$ENGLISH"
    run_gui_test E41 "GUI: JMeter in German" first-run.jtl de "-Duser.language=de -Duser.country=DE"
    run_gui_test E41 "GUI: JMeter in Thai" first-run.jtl th "-Duser.language=th -Duser.country=TH"
    run_gui_test E41 "GUI: JMeter in Arabic" first-run.jtl ar "-Duser.language=ar -Duser.country=EG"
fi

print_summary "DOCKER TEST SUMMARY"
echo ""
echo "  Results: $DOCKER_RESULTS"

exit $FAIL
