#!/bin/sh
set -eu
cd -- "$(dirname -- "$0")"
java=java
if [ -n "${JAVA_HOME:-}" ]; then java="$JAVA_HOME/bin/java"; fi
exec "$java" "-Xms${ARCANA_XMS:-2G}" "-Xmx${ARCANA_XMX:-4G}" -jar fabric-server-launch.jar nogui "$@"
