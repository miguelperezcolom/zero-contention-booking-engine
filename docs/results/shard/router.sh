#!/bin/sh
# Runs inside the router pod: (re)starts the router on a shard map file.
#   router.sh MAPFILE
cd /work
pkill -f io.mateu.zcbe.node.Router 2>/dev/null
while pgrep -f io.mateu.zcbe.node.Router > /dev/null; do sleep 0.2; done
nohup java -Xms512m -Xmx512m -XX:+UseG1GC -Dzcbe.shards="$1" \
  -cp search-node.jar io.mateu.zcbe.node.Router > router.log 2>&1 &
until grep -q -e listening -e Exception router.log; do sleep 0.5; done
cat router.log
