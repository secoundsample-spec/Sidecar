#!/bin/bash
#
# Usage:    ./buildtools/push_packages.sh $PKG_DESTINATION $TAG_VERSION $DOWNLOAD_DIR $PKG_REPO_AUTH_USER $PKG_REPO_AUTH_PW $ARTIFACT_DESTINATION
#
# PKG_DESTINATION is the base URL for the repository's generic repository, such as:
#
#	https://gitea-server.vertical.com:3000/api/packages/Applications/generic/VCAPI-Sidecar
#
# DOWNLOAD_DIR is the path to the directory where the package files are located.
# ARTIFACT_DESTINATION is the path to the NFS archive. The tag version directory is created under this.
#
#
status=1

pkg_dest=$1
tag_version=$2
local_dir=$3
auth_user=$4
auth_pw=$5
copy_path=$6

echo "Package destination: $pkg_dest  Version: $tag_version"
echo "Local directory: $local_dir   Copy path: $copy_path"

# One-time loop for easy breakout
doneonce=false
while [ $doneonce = false ]
do
  doneonce=true
  lclfiles=( VCAPI-Sidecar-${tag_version}.jar \
             sha256sum.txt )
  rmtfiles=( VCAPI-Sidecar-${tag_version}.jar \
             sha256sum.txt )

  # Push to the repository using curl
  for i in 0 1
  do
    curl -X PUT --fail \
         --user "$auth_user:$auth_pw" \
         --upload-file ${local_dir}/${lclfiles[$i]} \
         ${pkg_dest}/${tag_version}/${rmtfiles[$i]}
    status=$?
    if [ $status -ne 0 ]; then
      echo Error uploading package file ${local_dir}/${lclfiles[$i]} to repository ${pkg_dest}/${tag_version}/${rmtfiles[$i]}, status: $status
      status=1
      break
    fi
  done

  # Create NFS versioned directory
  mkdir -p "${copy_path}/${tag_version}"
  status=$?
  if [ $status -ne 0 ]; then
    echo "Failed to create archive directory ${copy_path}/${tag_version}, aborting."
    status=2
    break
  fi

  # Copy to the NFS store
  for i in 0 1
  do
    cp ${local_dir}/${lclfiles[$i]} ${copy_path}/${tag_version}/${rmtfiles[$i]}
    status=$?
    if [ $status -ne 0 ]; then
      echo Error copying package file ${local_dir}/${lclfiles[$i]} to file server ${copy_path}/${tag_version}/${rmtfiles[$i]}, status: $status
      break
    fi
  done

  # Add any additional checks here, before falling to the success exit

  status=0
done


echo Status $status being returned for $0 $1 $2 $3 $4 $5 $6
exit $status

