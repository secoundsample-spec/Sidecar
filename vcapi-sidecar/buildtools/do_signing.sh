#!/bin/bash
#
# Usage:    do_signing.sh JAR-path JAR-file Signing-path Sign-Ready-Name Sign-Done-Name 'sudo clause'
#
# This script is invoked by an action to sign the provided JAR file.
#
# This script must run on the correct server under the correct account
# for signing server access. Steps:
#
#   1. Copy the JAR to 'Signing-path' - usually /w12-b1-esxi/d/Build/JarSigning/
#   2. Write the JAR filename to 'Signing-path/Sign-Ready-Name'
#   3. Sleep a few seconds, then wait for 'Signing-path/Sign-Done-Name'
#   4. Read status from that file, 0 for success
#   5. On success, pull the signed file back down
#
status=1

jar_path=$1
jar_file=$2
sign_path=$3
ready_file=$4
done_file=$5
sudo_pfx=$6

TEST_FILE=Jar-Attributes.txt

echo "JAR path: $jar_path   JAR: $jar_file    Sign Path: $sign_path   Readyfile: $ready_file   Donefile: $done_file"

unsigned_file="unsigned-${jar_file}"

do_sleep() {
  ping -c $1 127.0.0.1 >/dev/null 2>&1
}

# One-time loop to easily break out on error
doneonce=false
while [ $doneonce = false ]
do
  # One time only
  doneonce=true

  # If the test file doesn't exist, the CIFS mount is missing or broken
  if [ -e "${sign_path}/${TEST_FILE}" ]
    then
    echo "Normal state, ${sign_path}/${TEST_FILE} exists."
    else
    echo "Error: Static signing file not found on server: ${sign_path}/${TEST_FILE}"
    echo "       The CIFS Mount to the signing server is either missing or broken."
    status=1
    break
  fi

  # If the "done" file doesn't exist, someone else is running
  if [ -e "${sign_path}/${done_file}" ]
    then
    echo "Normal state, ${sign_path}/${done_file} exists."
    else
    echo "Another JAR signing action appears to be in progress...aborting."
    status=2
    break
  fi

  # Copy JAR to the signing server
  ${sudo_pfx} cp "${jar_path}"/"${jar_file}" "${sign_path}"/"${jar_file}"
  status=$?
  if [ $status -ne 0 ]
    then
    echo "JAR copy to signing server at ${sign_path}/${jar_file} failed with status $status"
    status=3
    break
  fi

  # Delay to let NFS settle
  echo "Waiting for 10 seconds..."
  do_sleep 10

  # Delete the DONE file before starting
  ${sudo_pfx} rm -f "${sign_path}/${done_file}"
  status=$?
  if [ $status -ne 0 ]
    then
    echo Failed to delete DONE flag file, build will probably fail. Status $status
  fi

  # Push the READY file to start signing
  echo "${jar_file}" | ${sudo_pfx} tee "${sign_path}"/"${ready_file}"
  status=$?
  if [ $status -ne 0 ]
    then
    echo Failed to trigger JAR signing, writing READY file failed with status $status
    status=4
    break
  fi

  # Wait for the DONE file and check its contents
  seconds=0
  while [ $seconds -lt 120 ]
  do
    # Sleep for 5 seconds
    do_sleep 10
    # Break out when DONE is there
    if [ -e "${sign_path}"/"${done_file}" ]
      then
      break
    fi
    echo "Waiting for DONE flag..."
    (( seconds += 10 ))
  done

  if [ ! -e "${sign_path}"/"${done_file}" ]
    then
    echo "JAR signing process didn't finish in $seconds seconds, aborting."
    status=5
    break
  fi

  # Read the DONE status, stripping Windows newlines
  status=$(tr -d '[:space:]' < "${sign_path}"/"${done_file}")
  if [ $status -ne 0 ]
    then
    echo "Signing process failed on signing server, status: $status"
    status=6
    break
  fi

  # Rename the unsigned JAR
  rm -f "${jar_path}"/"${unsigned_file}"
  mv "${jar_path}"/"${jar_file}" "${jar_path}"/"${unsigned_file}"
  status=$?
  if [ $status -ne 0 ]
    then
    echo Failed to rename unsigned JAR file with status: $status
    status=7
    break
  fi

  # Copy signed JAR from the signing server
  cp "${sign_path}"/"${jar_file}" "${jar_path}"/"${jar_file}" 
  status=$?
  if [ $status -ne 0 ]
    then
    echo Signed JAR copy from signing server failed with status $status
    status=8
    break
  fi

  # Check that the JAR is actually signed
  jarsigner -verify "${jar_path}"/"${jar_file}" | grep -q -E '^jar verified\.$'
  status=$?
  if [ $status -ne 0 ]
    then
    echo Signing verification failed for "${jar_path}"/"${jar_file}" using 'jarsigner -verify'
    status=9
    break
  fi

  # SHA256 the JAR file so it can be quickly checked
  pushd ./target
  sha256sum -b "${jar_file}" > ./sha256sum.txt
  status=$?
  popd
  if [ $status -ne 0 ]
    then
    echo sha256sum step failed on "${jar_path}"/"${jar_file}", not created.
    status=0
  fi

  # Add any additional checks here, before falling to the success exit

  echo JAR successfully signed: "${jar_path}"/"${jar_file}"
  echo Unsigned JAR renamed to: "${jar_path}"/"${unsigned_file}"

  status=0
done

echo Status $status being returned for $0 $1 $2 $3 $4 $5
exit $status
