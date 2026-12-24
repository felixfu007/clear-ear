#!/bin/sh
# Backlog #13 feedback scan harness (NOT part of CI). Builds the harness against:
#   v03  = AudioProcessor at a9c5cb3 (proposal 0.3, main)
#   v04  = AudioProcessor at wip/13-feedback-v04 (proposal 0.4, rejected)
#   v05  = AudioProcessor in the working tree
# Run from the repository root:  sh tools/feedback-scan/build.sh
set -e
# JDK 17 (same as the project build); override with JDK17_HOME.
export PATH="${JDK17_HOME:-/c/Program Files/Eclipse Adoptium/jdk-17.0.19.10-hotspot}/bin:$PATH"
H=tools/feedback-scan/com/clearear
mkdir -p build/harness/src03 build/harness/src04
git show a9c5cb3:app/src/main/java/com/clearear/AudioProcessor.java > build/harness/src03/AudioProcessor.java
javac -encoding UTF-8 -d build/harness/v03 build/harness/src03/AudioProcessor.java $H/FeedbackScan.java
if git rev-parse --verify -q wip/13-feedback-v04 > /dev/null; then
  git show wip/13-feedback-v04:app/src/main/java/com/clearear/AudioProcessor.java > build/harness/src04/AudioProcessor.java
  javac -encoding UTF-8 -d build/harness/v04 build/harness/src04/AudioProcessor.java $H/FeedbackScan.java
fi
javac -encoding UTF-8 -d build/harness/v05 app/src/main/java/com/clearear/AudioProcessor.java $H/*.java
echo built
