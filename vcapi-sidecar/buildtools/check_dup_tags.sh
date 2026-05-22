#!/bin/bash
#
# Usage:    ./buildtools/check_dup_tags.sh $TAG_VERSION $PKG_DESTINATION $PKG_REPO_AUTH_USER $PKG_REPO_AUTH_PW $ARTIFACT_DESTINATION
#
# PKG_DESTINATION is the base URL for the repository's generic repository, such as:
#
#	https://gitea-server.vertical.com:3000/api/packages/Applications/generic/VCAPI_Sidecar
#
# $ARTIFACT_DESTINATION is the base path for the CIF server for storing archives. A "n.m.o" directory is appended.
#
#
status=1

tag_version=$1
pkg_dest=$2
auth_user=$3
auth_pw=$4
copy_path=$5

echo "Package destination: $pkg_dest  Version: $tag_version   Artifact path: $copy_path"

# One-time loop for easy breakout
doneonce=false
while [ $doneonce = false ]
do
  doneonce=true

  # If the sha256sum.txt exists in the repo, that's a duplicate
  respcode=$(curl -o /dev/null --user "$auth_user:$auth_pw" -s -w "%{http_code}\n" ${pkg_dest}/${tag_version}/sha256sum.txt)
  if [ "${respcode}" == "200" ]
    then
    echo "Version $tag_version already existing in the $pkg_dest repository. Aborting."
    status=1
    break
  fi
  echo "Resource $tag_version not found in package repo, proceeding."

  # If the release directory exists on the NFS server, that's a duplicate
  if [ -d "${copy_path}/${tag_version}" ]
    then
    echo "Artifact directory ${copy_path}/${tag_version} already exists. Aborting."
    status=2
    break
  fi
  echo "Directory $tag_version not found on file server, proceeding."

  # Add any additional checks here, before falling to the success exit

  status=0
done


echo Status $status being returned for $0 $1 $2 $3 $4 $5
exit $status

