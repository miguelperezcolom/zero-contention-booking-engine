#!/bin/sh
# Runs inside a shard pod: (re)starts the search node on one share of the catalog.
#   node.sh DESTINATIONS [extra -D options...]
# Same JVM settings for every share (heap sized for the whole catalog) so only the share changes.
# Waits until the node listens and prints its start-up line (catalog build or Kafka bootstrap).
cd /work
dest=$1; shift
pkill -f search-node.jar 2>/dev/null
while pgrep -f search-node.jar > /dev/null; do sleep 0.2; done
nohup java -Xms1400m -Xmx1400m -XX:+AlwaysPreTouch -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError \
  -Dzcbe.hotels='25,100,400*24' -Dzcbe.destinations="$dest" -Dzcbe.threads=2 "$@" \
  -jar search-node.jar > node.log 2>&1 &
until grep -q -e listening -e Exception node.log; do sleep 0.5; done
cat node.log
