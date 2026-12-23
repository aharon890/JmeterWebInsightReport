#!/usr/bin/env bash
# =============================================================================
#  A published release, checked as a user gets it (WIR-W90, M-WIR-INSTALL-01).
#
#    ./test-plans/scripts/check-release-package.sh [vX.Y.Z] [--no-docker]
#
#  Every other suite builds the tree and tests that. This one downloads what the release page serves (default: the
#  tag of pom.xml's version) and holds it to its tag:
#    - each file against GitHub's digest, the tag's own files, and a build of the tag on this machine;
#    - NOTICE, LICENSE and the licence texts inside the archives against what they really bundle;
#    - the README's install into a clean JMeter (downloaded, sha512-checked, never the project's own), then one
#      report by `jmeter -g` and one by the listener, their numbers held to JMeter's Aggregate Report (R07's referee);
#    - the example bundle by its own README and by its hook, wir-collect.sh as a lone copy, the standalone zip with
#      no JMeter, README's "Build from source" twice, and a run in the image of docker/Dockerfile.jmeter.
#  release-package.js judges all of it and lists the failures already written up (KNOWN).
#
#  Run it after a release is published, on each system: it needs the network, so no suite and no release lane runs
#  it. About 2 minutes, of which the example's own run is 60 s. Nothing it starts listens on a port. Needs curl, git,
#  node, Python 3, Maven and a JDK 21; Docker unless --no-docker.
#
#  Writes $RESULTS_DIR/release-package/<tag>/ (results.jsonl: one line a check, then a summary). Exit 0: every
#  check passed or failed as known; 1: not; 2: could not run.
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

TAG="" DOCKER=1
for a in "$@"; do
    case "$a" in
        --no-docker) DOCKER=0 ;;
        v[0-9]*)     TAG="$a" ;;
        *)           echo "usage: $0 [vX.Y.Z] [--no-docker]" >&2; exit 2 ;;
    esac
done
TAG="${TAG:-v$PLUGIN_VERSION}"
VERSION="${TAG#v}"
REPO="aharon890/JmeterWebInsightReport"
SITE="https://aharon890.github.io/JmeterWebInsightReport"
JM_VERSION="${JMETER_VERSION:-5.6.3}"
JAR_NAME="jmeter-web-insight-report-$VERSION.jar"
ROOT="$RESULTS_DIR/release-package"
OUT="$ROOT/$TAG"
IMAGE="jmeter-webinsight-release-check:$JM_VERSION"
HERE="$TEST_PLANS/scripts"
export STARTED; STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

die() { echo "[RELEASE] $1" >&2; exit 2; }
# A path for a program that gets no MSYS conversion inside an --option=value argument
np() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
get() { curl -fsSL --retry 3 --max-time 300 -o "$2" "$1" || die "could not download $1"; }
unpack() { mkdir -p "$2" && (cd "$2" && jar xf "$(np "$1")") || die "could not unpack $1"; }

for tool in curl git node mvn jar java javac tar; do
    command -v "$tool" >/dev/null 2>&1 || die "$tool is not on PATH"
done
require_python || exit 2
git -C "$PROJECT_DIR" rev-parse -q --verify "$TAG^{commit}" >/dev/null || die "no tag $TAG in this clone: git fetch --tags"
[[ $DOCKER -eq 0 ]] || docker info >/dev/null 2>&1 || die "Docker is not running (--no-docker leaves the container out)"

rm -rf "${OUT:?}"
mkdir -p "$OUT/assets" "$OUT/site" "$OUT/tag" "$OUT/source" "$OUT/runs" "$OUT/counts"
echo "[RELEASE] $TAG into $OUT"

# ---- what the release serves, and the tag --------------------------------------------------------------------
get "https://api.github.com/repos/$REPO/releases/tags/$TAG" "$OUT/release.json"
node "$(np "$HERE/release-package.js")" digests "$(np "$OUT/release.json")" > "$OUT/digests.txt" || die "no file list in the release's record"
while read -r _ name; do get "https://github.com/$REPO/releases/download/$TAG/$name" "$OUT/assets/$name"; done < "$OUT/digests.txt"
for schema in report-annotations run-data; do get "$SITE/schema/$schema.schema.json" "$OUT/site/$schema.schema.json"; done
get "https://github.com/$REPO/archive/refs/tags/$TAG.tar.gz" "$OUT/source.tar.gz"
tar -xzf "$OUT/source.tar.gz" -C "$OUT/source" --strip-components 1 || die "could not unpack the source archive"
git -C "$PROJECT_DIR" archive "$TAG" | tar -x -C "$OUT/tag" || die "could not write the tag's tree"

# JMeter as Apache serves it, kept beside the results so a second run downloads nothing; checked every time
TGZ="$ROOT/apache-jmeter-$JM_VERSION.tgz"
[[ -f "$TGZ" ]] || get "https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-$JM_VERSION.tgz" "$TGZ"
get "https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-$JM_VERSION.tgz.sha512" "$OUT/jmeter.sha512"
node -e 'const fs=require("fs"),c=require("crypto");const [f,s]=process.argv.slice(1);
    process.exit(c.createHash("sha512").update(fs.readFileSync(f)).digest("hex")===fs.readFileSync(s,"utf8").slice(0,128)?0:1)' \
    "$(np "$TGZ")" "$(np "$OUT/jmeter.sha512")" || { rm -f "$TGZ"; die "JMeter's download does not match its sha512"; }
for home in jmeter jmeter-source; do
    mkdir -p "$OUT/$home" && tar -xzf "$TGZ" -C "$OUT/$home" --strip-components 1 || die "could not unpack JMeter"
done

# ---- a build of the tag ---------------------------------------------------------------------------------------
echo "[RELEASE] building the tag"
cp -R "$OUT/tag" "$OUT/build"
(cd "$OUT/build" && mvn -B -q clean package dependency:list -DskipTests -DincludeScope=runtime \
    -DoutputFile=target/runtime-libraries.txt) > "$OUT/build.log" 2>&1 || die "the tag does not build: $OUT/build.log"
cp "$OUT/build/jmeter-web-insight-report/target/runtime-libraries.txt" "$OUT/runtime-libraries.txt"
unpack "$OUT/build/jmeter-web-insight-report/target/$JAR_NAME" "$OUT/built-jar"
unpack "$OUT/assets/$JAR_NAME" "$OUT/released-jar"
unpack "$OUT/assets/jmeter-web-insight-report-$VERSION-standalone.zip" "$OUT/standalone"
unpack "$OUT/assets/server-data-example-$VERSION.zip" "$OUT/released-example"
unpack "$OUT/assets/server-data-example-$VERSION.zip" "$OUT/example"
# Maven Central's own sha1 of each library the tag's module pom puts into the standalone zip
node -e 'const p=require("fs").readFileSync(process.argv[1],"utf8"),r=require("fs").readFileSync(process.argv[2],"utf8");
    for (const m of p.matchAll(/<artifactItem>\s*<groupId>(.*?)<\/groupId>\s*<artifactId>(.*?)<\/artifactId>\s*<version>\$\{(.*?)\}<\/version>/g)) {
        const v=r.match(new RegExp("<"+m[3].replace(/\./g,"\\.")+">(.*?)<"))[1];
        console.log(m[1].replace(/\./g,"/")+"/"+m[2]+"/"+v, m[2]+"-"+v+".jar"); }' \
    "$(np "$OUT/tag/jmeter-web-insight-report/pom.xml")" "$(np "$OUT/tag/pom.xml")" > "$OUT/libraries.txt"
while read -r folder name; do
    get "https://repo1.maven.org/maven2/$folder/$name.sha1" "$OUT/one.sha1"
    printf '%s %s\n' "$(cut -c1-40 "$OUT/one.sha1")" "$name"
done < "$OUT/libraries.txt" > "$OUT/central.sha1"

# ---- the README's install into a clean JMeter ------------------------------------------------------------------
echo "[RELEASE] installing into a clean JMeter $JM_VERSION, then the runs"
export JMETER_HOME="$OUT/jmeter"
JMETER="$JMETER_HOME/bin/jmeter"; JMETER_EXT="$JMETER_HOME/lib/ext"
NO_PORT="-Jjmeterengine.nongui.port=0"
PROPS="$JMETER_HOME/bin/reportgenerator.properties"
SMOKE="$OUT/tag/test-plans/quick-smoke-test.jmx"
SHORT=(-Jduration=8 -Jrampup=1)
cp "$OUT/tag/test-plans/goldens/plain.jtl" "$OUT/runs/plain.jtl"

# in_folder <name> <folder> <command...>: run it there; runs/<name>.txt gets the console, runs/<name>.exit the code
in_folder() {
    local name="$1" folder="$2"
    shift 2
    mkdir -p "$folder"
    (cd "$folder" && "$@") > "$OUT/runs/$name.txt" 2>&1
    echo $? > "$OUT/runs/$name.exit"
}

cp "$OUT/assets/$JAR_NAME" "$JMETER_EXT/"
in_folder before "$OUT/runs/before" "$JMETER" -g "$OUT/runs/plain.jtl" -o report
# The line exactly as the README of the tag prints it
sed -n 's/^ *\(jmeter\.reportgenerator\.exporter\.webinsight\.classname=.*\)$/\1/p' "$OUT/tag/README.md" | head -1 >> "$PROPS"

run_after() { in_folder after "$OUT/runs/after" "$JMETER" -g "$OUT/runs/plain.jtl" -o report; }
run_listener() {
    in_folder listener "$OUT/runs/listener" "$JMETER" -n -t "$SMOKE" -l results.jtl "${SHORT[@]}" $NO_PORT \
        -Jin_test_plan_results_file=in-test-plan.jtl
}
run_example() {   # the bundle's README, command by command, then its hook
    local dir="$OUT/example/server-data"
    in_folder example-run "$dir" "$JMETER" -n -t plan.jmx -l results.jtl -q run.properties $NO_PORT
    in_folder example-csv "$dir" node gen-csv.js results.jtl server.csv
    in_folder example-report "$dir" "$JMETER" -g results.jtl -o report -q run.properties
    PATH="$JMETER_HOME/bin:$PATH" in_folder example-hook "$dir" bash hooks/after-run.sh web-insight-report.json results.jtl report-hook
}
run_jar() {
    local dir="$OUT/runs/collect" goldens="$OUT/tag/test-plans/goldens" two="$OUT/two-jars" common
    in_folder help "$OUT/runs" java -jar "$(np "$JMETER_EXT/$JAR_NAME")" --help
    mkdir -p "$dir" "$two/lib/ext"
    cp "$OUT/assets/wir-collect.sh" "$dir/"
    common=(--jtl "$(np "$OUT/runs/plain.jtl")" --annotations "$(np "$goldens/gate-server.json")" --csv "$(np "$goldens/server-metrics.csv")" --step 1s --no-wait)
    in_folder collect-wrapper "$dir" bash wir-collect.sh "${common[@]}" --out wrapper.json
    in_folder collect-jar "$dir" java -jar "$(np "$JMETER_EXT/$JAR_NAME")" "${common[@]}" --out jar.json
    # Two plugin JARs: in a folder of its own with JMeter's lib/, so nothing else runs beside them
    cp "$JMETER_HOME"/lib/*.jar "$two/lib/"
    cp "$OUT/assets/$JAR_NAME" "$two/lib/ext/"
    cp "$OUT/assets/$JAR_NAME" "$two/lib/ext/jmeter-web-insight-report-0.0.1.jar"
    in_folder two-jars "$dir" java -jar "$(np "$two/lib/ext/$JAR_NAME")" "${common[@]}" --out two.json
}
run_standalone() {
    local k1; k1="$(np "$OUT/tag/test-plans/run-data/K1")"
    in_folder standalone "$OUT/runs/standalone" env -u JMETER_HOME java -jar "$(np "$OUT/standalone/$JAR_NAME")" build-report --from k6 \
        --k6-results "$k1/results.csv.gz" --k6-summary "$k1/summary.json" --annotations "$k1/k1-annotations.json" \
        --out report --write-run-data --property webinsight.report.title=K1
}
run_source() {   # README, "Build from source", into the second clean JMeter, twice
    local n
    cp -R "$OUT/tag" "$OUT/source-build"
    for n in 1 2; do
        JMETER_HOME="$OUT/jmeter-source" in_folder "source-$n" "$OUT/source-build" env -u PLUGIN_VERSION -u RESULTS_DIR ./scripts/build-and-deploy.sh
        { ls "$OUT/jmeter-source/lib/ext" | grep insight
          echo "exporter lines: $(grep -c '^jmeter.reportgenerator.exporter.webinsight.classname=' "$OUT/jmeter-source/bin/reportgenerator.properties")"
        } > "$OUT/runs/source-$n.state"
    done
}
run_docker() {
    local dir="$OUT/runs/docker" env=() user=()
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*) env=(MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*') ;;
        Darwin*) ;;
        *) user=(--user "$(id -u):$(id -g)") ;;
    esac
    dock() { env ${env[@]+"${env[@]}"} docker "$@"; }
    mkdir -p "$dir"
    dock build -t "$IMAGE" --build-arg "JMETER_VERSION=$JM_VERSION" -f "$(np "$OUT/tag/docker/Dockerfile.jmeter")" \
        "$(np "$OUT/tag/docker")" > "$OUT/runs/docker-build.txt" 2>&1 || { echo "[RELEASE] the image does not build: $OUT/runs/docker-build.txt" >&2; return; }
    dock version --format '{{.Server.Os}}/{{.Server.Arch}}' > "$OUT/runs/docker-host.txt"
    dock run --rm --entrypoint sh "$IMAGE" -c 'echo "linux/$(uname -m | sed "s/aarch64/arm64/;s/x86_64/amd64/"); $(id -un); $(basename "$JMETER_HOME" | sed "s/.*-//"); $(java -XshowSettings:properties -version 2>&1 | sed -n "s/ *java.specification.version = //p")"' \
        > "$OUT/runs/docker-image.txt" 2>&1
    dock run --rm ${user[@]+"${user[@]}"} -v "$(np "$OUT/assets/$JAR_NAME"):/opt/apache-jmeter-$JM_VERSION/lib/ext/$JAR_NAME" \
        -v "$(np "$SMOKE"):/test/plan.jmx" -v "$(np "$dir"):/results" "$IMAGE" -n -t /test/plan.jmx -l /results/results.jtl "${SHORT[@]}" $NO_PORT \
        -j /results/jmeter.log -Jin_test_plan_results_file=/results/in-test-plan.jtl -Jwebinsight.report.output=/results > "$OUT/runs/docker.txt" 2>&1
    echo $? > "$OUT/runs/docker.exit"
    dock image rm "$IMAGE" > /dev/null 2>&1
}
run_after & run_listener & run_example & run_jar & run_standalone & run_source &
[[ $DOCKER -eq 0 ]] || run_docker &
wait

# ---- the numbers, by JMeter's own classes -----------------------------------------------------------------------
echo "[RELEASE] the reports' numbers against JMeter's Aggregate Report"
if referee_compile "$OUT/counts"; then
    # hold <name> <report.json> <results> <in-test-plan results> [run data]
    hold() { referee_check "$1" "$2" "$3" "$4" "" "${5:-}" > "$OUT/counts/$1.log" 2>&1; echo $? > "$OUT/counts/$1.exit"; }
    hold after "$OUT/runs/after/report/web-insight-report.json" "$OUT/runs/plain.jtl" "$OUT/runs/plain.jtl"
    for run in listener docker; do
        [[ ! -d "$OUT/runs/$run" ]] || hold "$run" "$OUT/runs/$run/web-insight-report.json" "$OUT/runs/$run/results.jtl" "$OUT/runs/$run/in-test-plan.jtl"
    done
    hold standalone "$OUT/runs/standalone/report/web-insight-report.json" "$OUT/tag/test-plans/run-data/K1/results.jtl" \
        "$OUT/tag/test-plans/run-data/K1/in-test-plan.jtl" "$OUT/runs/standalone/report/web-insight-report-run-data.jsonl.gz"
fi

# ---- the verdict ------------------------------------------------------------------------------------------------
SUITE_COMMIT="${SUITE_COMMIT:-$(git -C "$PROJECT_DIR" rev-parse --short HEAD)}" \
ENVIRONMENT="${ENVIRONMENT:-$(uname -sm), JMeter $JM_VERSION, Java $(java -XshowSettings:properties -version 2>&1 | sed -n 's/ *java.version = //p')}" \
    node "$(np "$HERE/release-package.js")" judge --out "$(np "$OUT")" --tag "$TAG" $([[ $DOCKER -eq 1 ]] || echo --no-docker)
