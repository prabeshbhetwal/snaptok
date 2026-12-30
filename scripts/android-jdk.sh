# Sourced by the build and package commands with project set to the checkout root.
if [ -z "${JAVA_HOME:-}" ]; then
    for jdk in "$project/work/toolchain/jdk-17.0.20.1+1/Contents/Home" /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home; do
        if [ -x "$jdk/bin/java" ]; then
            export JAVA_HOME="$jdk"
            break
        fi
    done
fi
