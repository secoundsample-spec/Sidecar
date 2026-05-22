# Gitea Workflows

This directory contains Github-style workflows to be executed by the Gitea server.

## build_sign_publish.yaml

This workflow uses the scripts under the *buildtools* directory to check the versioning, build the VCAPI-Sidecar
using Maven, push the JAR to W12-B1-ESXi for signing, then publish in one or more forms for consumption.
