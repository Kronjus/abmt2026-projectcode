#!/bin/bash
# Local build of what goes to Euler (no simulation): the shaded jar, the git describe of the code and a hash of the working
# tree state. Writes dist/ at the repository root; upload that folder to $RUN_ROOT/dist on Euler.
set -euo pipefail
cd "$(dirname "$0")/../.."
mvn -B -o package -DskipTests -Pstandalone -pl core,switzerland -Dmatsim.preferLocalDtds=true
mkdir -p dist
cp switzerland/target/switzerland.jar dist/switzerland-2.0.0.jar   # -Pstandalone names the shaded jar switzerland.jar; switzerland-2.0.0.jar may be stale
git describe --always --dirty --tags > dist/GIT_DESCRIBE
# uncommitted changes are part of the code that made the run: hash the status and the diff
( git status --porcelain; git diff HEAD ) | sha256sum > dist/GIT_STATUS.sha256
( cd dist && sha256sum switzerland-2.0.0.jar > JAR.sha256 )
echo "dist/ ready:"; ls -la dist
