#!/bin/sh

set -e 
(
  cd "$(dirname "$0")" 
  mvn -q -B package -Ddir=/tmp/xTorr
)

exec java -jar /tmp/xTorr/xTorr.jar "$@"
