#!/usr/bin/env bash
# Runs the phase 3 benchmark suite on another machine over ssh and brings the results back.
#
#   scripts/bench-remote.sh <ssh-host> <label> [quick|full] [extra JVM -D flags...]
#
# Examples:
#   scripts/bench-remote.sh pi@raspberrypi.local pi5 full -Dzcbe.heap=1g -Dzcbe.threads=1,2,4
#   scripts/bench-remote.sh root@<hetzner-ip>   cax11 full -Dzcbe.heap=1g -Dzcbe.threads=1,2
#
# Requirements on the remote host: Java 21+ on the PATH. Run inside tmux/screen locally if the
# full profile (~80 min, longer on small machines) may outlive your ssh session.
set -euo pipefail

host="${1:?ssh host}"
label="${2:?machine label}"
profile="${3:-quick}"
shift $(( $# >= 3 ? 3 : $# ))
flags=("$@")

root="$(cd "$(dirname "$0")/.." && pwd)"
jar="$root/engine-bench/target/benchmarks.jar"
[[ -f "$jar" ]] || { echo "build first: mvn -B -DskipTests install" >&2; exit 1; }

remote_dir="zcbe-bench"
ssh "$host" "mkdir -p $remote_dir"
scp -q "$jar" "$host:$remote_dir/benchmarks.jar"
ssh "$host" "cd $remote_dir && java -version 2>&1 | head -1 && \
  java ${flags[*]:-} -Dzcbe.label=$label -Dzcbe.out=results -jar benchmarks.jar $profile"
mkdir -p "$root/docs/results/phase3"
scp -q "$host:$remote_dir/results/phase3-$profile-$label.md" "$root/docs/results/"
scp -q "$host:$remote_dir/results/phase3/*-$label.json" "$root/docs/results/phase3/"
echo "results in docs/results/phase3-$profile-$label.md"
