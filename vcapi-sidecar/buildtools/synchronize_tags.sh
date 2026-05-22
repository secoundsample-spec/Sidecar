#!/bin/bash
#
# Usage:    synchronize_tags.sh tag_id
#
# This script is invoked by an action to synchronize the "version" tag in the
# following project files:
#   - ./pom.xml <version> tag
#
status=1

VERSION=$1

echo "Syncing version: $VERSION"

# One-time loop to easily break out on error
doneonce=false
while [ $doneonce = false ]
do
  # One time only
  doneonce=true

  # 1. Rename pom.xml so we can patch the version
  PBK=./pom_${RANDOM}.xml
  mv ./pom.xml $PBK
  status=$?
  if [ $status -ne 0 ]
    then
    echo Failed to rename pom.xml to $PBK, status: $status
    status=1
    break
  fi

  # 2. Use xmlstarlet to update just the <project><version> field and
  #    not touch others.
  xmlstarlet ed -N x="http://maven.apache.org/POM/4.0.0" -u "/x:project/x:version" -v "$VERSION" $PBK > ./pom.xml
  status=$?
  if [ $status -ne 0 ]
    then
    echo Failed to inject tag $VERSION into pom.xml, status: $status
    status=2
    break
  fi
  echo "Updated ./pom.xml"

done

echo Status $status being returned for $0 $1
exit $status
