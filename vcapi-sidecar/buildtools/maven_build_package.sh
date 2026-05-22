#!/bin/bash
#
# Usage:    maven_build_package.sh
#
# This script is invoked by an action to perform the "clean" and "package"
# Maven build steps, which produces the JAR artifact.
#
# This script assumes the environment variables USER_AUTHNAME and
# USER_AUTHTOKEN have been set. These are used in ./settings-gitea.xml
# for server authentication.
#
status=0

echo "Executing Maven clean and package for sidecar..."

# One-time loop to easily break out on error
doneonce=false
while [ $doneonce = false ]
do
  # One time only
  doneonce=true

  # 1. Just run it
  mvn clean package --settings ./settings-gitea.xml
  status=$?
  if [ $status -ne 0 ]
    then
    echo Maven operations failed on sidecar, status: $status
    status=1
    break
  fi
  echo "Successful Maven build"

done

echo Status $status being returned for $0
exit $status
