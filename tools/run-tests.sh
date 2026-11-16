#!/usr/bin/env bash
set -u
cd /home/kali/Desktop/wifitester
# Self-heal the sandbox-local gradle cache (workspace is writable; $HOME isn't).
if [ ! -d .gradle-home/caches ]; then
  mkdir -p .gradle-home
  cp -a --reflink=auto /home/kali/.gradle/caches .gradle-home/
  cp -a --reflink=auto /home/kali/.gradle/native .gradle-home/ 2>/dev/null || true
fi
mkdir -p .robohome
ln -sfn /home/kali/.m2 .robohome/.m2
export JAVA_HOME=/home/kali/.ac-toolchain/jdk-17
export GRADLE_USER_HOME=$PWD/.gradle-home
export JAVA_TOOL_OPTIONS="-Duser.home=$PWD/.robohome"
/home/kali/.ac-toolchain/gradle-8.14.5/bin/gradle test --console=plain --no-watch-fs > .gradle.log 2>&1
echo gradle_rc=$?
f=$(find app/build/test-results -name 'TEST-*.xml' 2>/dev/null)
t=$(grep -ho 'tests="[0-9]*"' $f | grep -o '[0-9]*' | awk '{s+=$1} END{print s+0}')
fl=$(grep -ho 'failures="[0-9]*"' $f | grep -o '[0-9]*' | awk '{s+=$1} END{print s+0}')
e=$(grep -ho 'errors="[0-9]*"' $f | grep -o '[0-9]*' | awk '{s+=$1} END{print s+0}')
echo TOTAL tests=$t failures=$fl errors=$e
