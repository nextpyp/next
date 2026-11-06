#! /bin/sh

# build the JVM args and show the environmental config
echo Starting MicroMon with:
jvmargs=

# set the JVM max heap size
echo "  JVM heap size: $NEXTPYP_HEAPMIB MiB"
jvmargs="$jvmargs -Xmx${NEXTPYP_HEAPMIB}M"

# explicitly pick the production logging configuration
# since sometimes logback likes to default to the testing one for some reason
jvmargs="$jvmargs -Dlogback.configurationFile=logback.xml"

if [ -n "$NEXTPYP_JMX" ]; then
  echo "  JMX remote monitoring ON"
  jvmargs="$jvmargs -Dcom.sun.management.jmxremote.ssl=false"
  jvmargs="$jvmargs -Dcom.sun.management.jmxremote.authenticate=false"
  jvmargs="$jvmargs -Dcom.sun.management.jmxremote.port=9010"
  jvmargs="$jvmargs -Dcom.sun.management.jmxremote.rmi.port=9011"
  jvmargs="$jvmargs -Djava.rmi.server.hostname=localhost"
  jvmargs="$jvmargs -Dcom.sun.management.jmxremote.local.only=false"
else
  echo "  JMX remote monitoring off"
fi

if [ -n "$NEXTPYP_OOMDUMP" ]; then
  echo "  Will perform heap dump on out-of-memory errors"
  jvmargs="$jvmargs -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp"
else
  echo "  Will not perform heap dump on out-of-memory errors"
fi

if [ -n "$NEXTPYP_LOGS" ]; then
  jvmargs="$jvmargs -Dlogback.configurationFile=logback-test.xml"
fi

# turn on headless mode so the JVM doesn't try to look for a display/GPU
jvmargs="$jvmargs -Djava.awt.headless=true"

# The JVM does not read https_proxy. install.env is passed in by systemd.
proxy_url=${https_proxy:-${HTTPS_PROXY:-}}
case "$proxy_url" in
  *://*)
    proxy_host=$(printf '%s' "$proxy_url" | sed -e 's#^[a-zA-Z][a-zA-Z0-9+.-]*://##' -e 's/@.*//' -e 's#/.*##' -e 's/:.*//')
    proxy_port=$(printf '%s' "$proxy_url" | sed -n 's#.*:\([0-9][0-9]*\).*#\1#p')
    if [ -n "$proxy_host" ]; then
      jvmargs="$jvmargs -Dhttps.proxyHost=$proxy_host"
      [ -n "$proxy_port" ] && jvmargs="$jvmargs -Dhttps.proxyPort=$proxy_port"
    fi
    ;;
esac
if [ -n "${no_proxy:-${NO_PROXY:-}}" ]; then
  jvmargs="$jvmargs -Dhttp.nonProxyHosts=$(printf '%s' "${no_proxy:-$NO_PROXY}" | tr ',' '|')"
fi

java $jvmargs @bin/classpath.txt edu.duke.bartesaghi.micromon.MainKt
