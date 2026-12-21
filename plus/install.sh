#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Eric Jalal
#
# SPDX-License-Identifier: EUPL-1.2
#
# Installs Encore Plus on a Linux server, with what it needs: Java 25, FFmpeg 8 or newer, MediaInfo and,
# for encore-web, a Redis 8 with the JSON and Search modules. Then it runs the doctor and starts the
# service. Asks as it goes; with --yes it asks nothing. Run it again to upgrade: settings and profiles
# are kept. See docs/install.md.

set -euo pipefail

FFMPEG_IMAGE=${FFMPEG_IMAGE:-docker.io/mwader/static-ffmpeg:9.0.2}
PLUS_DIR=$(cd "$(dirname "$0")" && pwd)
REPO_DIR=$(dirname "$PLUS_DIR")

ROLE=web JAR="" FFMPEG="" REDIS="" PORT=8080 ADMIN="" OPEN_FIREWALL=no START=yes YES=no
MEDIA=()

usage() {
    cat <<'EOF'
Usage: sudo plus/install.sh [options]

Without options it asks for each choice. With --yes it uses the options given and the defaults.

  --role web|worker        encore-web: the API, the web UI and transcoding (default). encore-worker:
                           transcoding only, for more machines working the same queue.
  --jar FILE               the encore-web or encore-worker boot jar. Default: the newest one built in
                           this checkout (./gradlew :encore-web:bootJar).
  --ffmpeg image|keep|DIR  image: copy ffmpeg and ffprobe out of the static build in
                           mwader/static-ffmpeg:9.0.2, with podman or docker (default).
                           keep: use the ffmpeg already on the PATH (default when it is 8 or newer).
                           DIR: copy ffmpeg and ffprobe from DIR, such as your own build with libfdk_aac.
  --redis local|URI        local: install Redis 8 from Redis' own packages on this machine (default for
                           encore-web). URI: use that Redis, such as redis://:password@redis.internal:6379
  --port N                 encore-web's HTTP port (default 8080)
  --media DIR              a folder Encore reads and writes media in; repeat for more (default /srv/media)
  --admin NAME             the admin user to create (default admin). Its password is asked, or read from
                           ENCORE_ADMIN_PASSWORD; with --yes and neither, one is made up and saved in
                           /etc/encore/admin-password
  --open-firewall          open the port in firewalld or ufw
  --no-start               install everything, but do not enable or start the service
  --yes                    ask nothing
  -h, --help               this text
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --role) ROLE=$2; shift ;;
        --jar) JAR=$2; shift ;;
        --ffmpeg) FFMPEG=$2; shift ;;
        --redis) REDIS=$2; shift ;;
        --port) PORT=$2; shift ;;
        --media) MEDIA+=("$2"); shift ;;
        --admin) ADMIN=$2; shift ;;
        --open-firewall) OPEN_FIREWALL=yes ;;
        --no-start) START=no ;;
        --yes | -y) YES=yes ;;
        -h | --help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

if [ -t 1 ]; then BOLD=$'\e[1m' DIM=$'\e[2m' RED=$'\e[31m' GREEN=$'\e[32m' YELLOW=$'\e[33m' OFF=$'\e[0m'; else BOLD="" DIM="" RED="" GREEN="" YELLOW="" OFF=""; fi
step() { printf '\n%s==> %s%s\n' "$BOLD" "$*" "$OFF"; }
say() { printf '    %s\n' "$*"; }
good() { printf '    %s%s%s\n' "$GREEN" "$*" "$OFF"; }
warn() { printf '    %s%s%s\n' "$YELLOW" "$*" "$OFF"; }
die() { printf '%sError: %s%s\n' "$RED" "$*" "$OFF" >&2; exit 1; }
run() { printf '    %s$ %s%s\n' "$DIM" "$*" "$OFF"; "$@"; }

# ask VAR "question" default: sets VAR to the answer, or to the default with --yes or an empty answer.
ask() {
    local answer
    if [ "$YES" = yes ]; then printf -v "$1" '%s' "$3"; return; fi
    read -r -p "    $2 [$3]: " answer </dev/tty || true
    printf -v "$1" '%s' "${answer:-$3}"
}
confirm() {
    local answer
    [ "$YES" = yes ] && return 0
    read -r -p "    $1 [Y/n]: " answer </dev/tty || true
    case "${answer:-y}" in [Yy]*) return 0 ;; *) return 1 ;; esac
}

[ "$(id -u)" -eq 0 ] || die "run it as root: sudo $0 $*"
case "$ROLE" in web | worker) ;; *) die "--role is web or worker" ;; esac
[ -r /etc/os-release ] || die "this does not look like a Linux distribution (no /etc/os-release)"

# --- Which Linux -------------------------------------------------------------------------------------

# shellcheck source=/dev/null
. /etc/os-release
case " ${ID:-} ${ID_LIKE:-} " in
    *" rhel "* | *" centos "*)
        FAMILY=el MAJOR=${VERSION_ID%%.*}
        case "$MAJOR" in 8 | 9 | 10) ;; *) die "$PRETTY_NAME is not one the installer knows; follow docs/install.md by hand" ;; esac
        ;;
    *" debian "* | *" ubuntu "*)
        FAMILY=deb CODENAME=${VERSION_CODENAME:-}
        [ -n "$CODENAME" ] || die "cannot tell which $PRETTY_NAME release this is (no VERSION_CODENAME)"
        ;;
    *) die "$PRETTY_NAME is not one the installer knows (it knows RHEL, Rocky, Alma, Oracle Linux, CentOS Stream, Debian and Ubuntu); follow docs/install.md by hand" ;;
esac
case "$(uname -m)" in
    x86_64) ARCH=amd64 ;;
    aarch64 | arm64) ARCH=arm64 ;;
    *) die "$(uname -m) is not supported: the static FFmpeg build exists for x86_64 and aarch64" ;;
esac
SYSTEMD=no
[ -d /run/systemd/system ] && SYSTEMD=yes

pkg_install() {
    if [ "$FAMILY" = el ]; then run dnf -y -q install "$@"; else DEBIAN_FRONTEND=noninteractive run apt-get -y -qq -o Dpkg::Use-Pty=0 install "$@" >/dev/null; fi
}
apt_updated=no
apt_update() {
    [ "$FAMILY" = deb ] || return 0
    DEBIAN_FRONTEND=noninteractive run apt-get -q update >/dev/null
    apt_updated=yes
}

# java_major PATH: the Java feature version PATH runs, or 0.
java_major() {
    "$1" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1 | grep . || echo 0
}
# find_java: a Java 25 or newer, by a path that survives updates (jre-25 is an alternatives link on
# RHEL; Debian's and Temurin's folders carry no patch version), not the versioned folder behind it.
find_java() {
    local candidate
    for candidate in /usr/lib/jvm/jre-25/bin/java /usr/lib/jvm/java-25/bin/java /usr/lib/jvm/java-25-openjdk-"$ARCH"/bin/java \
        /usr/lib/jvm/temurin-25-jre*/bin/java /usr/lib/jvm/temurin-25-jdk*/bin/java $(command -v java 2>/dev/null) /usr/lib/jvm/*/bin/java; do
        [ -x "$candidate" ] || continue
        if [ "$(java_major "$candidate")" -ge 25 ]; then echo "$candidate"; return 0; fi
    done
    return 1
}
ffmpeg_major() {
    local version
    version=$("$1" -hide_banner -version 2>/dev/null | sed -n '1s/^[^ ]* version n\{0,1\}\([0-9]*\)\..*/\1/p')
    echo "${version:-0}"
}

# --- Choices -----------------------------------------------------------------------------------------

printf '%sEncore Plus installer%s: %s, %s, encore-%s\n' "$BOLD" "$OFF" "$PRETTY_NAME" "$ARCH" "$ROLE"

if [ -z "$JAR" ]; then
    # shellcheck disable=SC2012 # jar names are ours, and ls -t sorts by time
    JAR=$(ls -t "$REPO_DIR"/encore-"$ROLE"/build/libs/encore-"$ROLE"-*-boot.jar 2>/dev/null | head -n 1 || true)
fi
if [ -z "$JAR" ]; then
    die "no encore-$ROLE jar. Build it first, as yourself and not as root, with JDK 25:
    ./gradlew :encore-$ROLE:bootJar -x test
or pass --jar with one built elsewhere."
fi
[ -f "$JAR" ] || die "$JAR does not exist"

if [ -z "$FFMPEG" ]; then
    if command -v ffmpeg >/dev/null && [ "$(ffmpeg_major "$(command -v ffmpeg)")" -ge 8 ]; then
        ask FFMPEG "FFmpeg $(ffmpeg_major "$(command -v ffmpeg)") is installed. Keep it, or copy the static build from the image (keep/image/DIR)" keep
    else
        ask FFMPEG "Where FFmpeg comes from: the static build in $FFMPEG_IMAGE, or a folder with your own ffmpeg and ffprobe (image/DIR)" image
    fi
fi
case "$FFMPEG" in
    image | keep) ;;
    *) [ -x "$FFMPEG/ffmpeg" ] && [ -x "$FFMPEG/ffprobe" ] || die "$FFMPEG has no ffmpeg and ffprobe to copy" ;;
esac

if [ -z "$REDIS" ]; then
    if [ "$ROLE" = web ]; then
        ask REDIS "Redis: install Redis 8 on this machine, or the URI of one you have (local/URI)" local
    else
        ask REDIS "The URI of the Redis encore-web uses, such as redis://:password@redis.internal:6379" ""
        [ -n "$REDIS" ] || die "a worker needs the Redis encore-web uses: --redis URI"
    fi
fi
if [ "$REDIS" = local ]; then REDIS_URI=redis://localhost:6379; else REDIS_URI=$REDIS; fi

if [ "$ROLE" = web ]; then
    [ "$YES" = yes ] || ask PORT "HTTP port for encore-web" "$PORT"
    ask ADMIN "Name of the admin user who signs in to the web UI" "${ADMIN:-admin}"
fi
if [ ${#MEDIA[@]} -eq 0 ]; then
    media_answer=""
    ask media_answer "Folders Encore reads and writes media in, separated by spaces" /srv/media
    read -r -a MEDIA <<<"$media_answer"
fi
for dir in "${MEDIA[@]}"; do case "$dir" in /*) ;; *) die "media folders need absolute paths: $dir" ;; esac; done

step "The plan"
say "Java 25        $(find_java || echo "install it")"
say "MediaInfo      $(command -v mediainfo || echo "install it")"
case "$FFMPEG" in
    keep) say "FFmpeg         keep $(command -v ffmpeg || echo "(none on the PATH!)")" ;;
    image) say "FFmpeg         copy the static build from $FFMPEG_IMAGE to /usr/local/bin" ;;
    *) say "FFmpeg         copy $FFMPEG/ffmpeg and ffprobe to /usr/local/bin" ;;
esac
if [ "$REDIS" = local ]; then say "Redis          install Redis 8 from packages.redis.io"; else say "Redis          use $(printf '%s' "$REDIS_URI" | sed 's|//[^@]*@|//***@|')"; fi
say "Encore         $(basename "$JAR") to /opt/encore/encore-$ROLE.jar, settings in /etc/encore"
say "Media          ${MEDIA[*]}"
[ "$ROLE" = web ] && say "Web            port $PORT, admin user $ADMIN"
say "Service        encore-$ROLE.service$([ "$START" = yes ] && echo ", started when the doctor finds no problems")"
confirm "Go ahead?" || { say "Nothing was changed."; exit 0; }

# --- Java 25 -----------------------------------------------------------------------------------------

step "Java 25"
if JAVA=$(find_java); then
    good "already here: $JAVA"
elif [ "$FAMILY" = el ]; then
    if ! pkg_install java-25-openjdk-headless; then
        warn "java-25-openjdk-headless is not in this release's repositories; using Eclipse Temurin"
        cat >/etc/yum.repos.d/adoptium.repo <<EOF
[Adoptium]
name=Adoptium
baseurl=https://packages.adoptium.net/artifactory/rpm/rhel/$MAJOR/\$basearch
enabled=1
gpgcheck=1
gpgkey=https://packages.adoptium.net/artifactory/api/gpg/key/public
EOF
        pkg_install temurin-25-jre-headless
    fi
    JAVA=$(find_java) || die "Java 25 was installed, but no java 25 binary was found under /usr/lib/jvm"
else
    apt_update
    pkg_install ca-certificates curl gpg
    if apt-cache show openjdk-25-jre-headless >/dev/null 2>&1; then
        pkg_install openjdk-25-jre-headless
    else
        say "this release has no OpenJDK 25 package; using Eclipse Temurin from packages.adoptium.net"
        curl -fsSL https://packages.adoptium.net/artifactory/api/gpg/key/public | gpg --dearmor --yes -o /usr/share/keyrings/adoptium.gpg
        echo "deb [signed-by=/usr/share/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $CODENAME main" >/etc/apt/sources.list.d/adoptium.list
        apt_update
        pkg_install temurin-25-jre
    fi
    JAVA=$(find_java) || die "Java 25 was installed, but no java 25 binary was found under /usr/lib/jvm"
fi
good "$JAVA ($("$JAVA" -version 2>&1 | head -n 1))"

# --- MediaInfo ---------------------------------------------------------------------------------------

step "MediaInfo"
if command -v mediainfo >/dev/null; then
    good "already here: $(command -v mediainfo)"
elif [ "$FAMILY" = el ]; then
    if ! rpm -q epel-release >/dev/null 2>&1 && ! rpm -q "oracle-epel-release-el$MAJOR" >/dev/null 2>&1; then
        say "MediaInfo comes from EPEL"
        case "$ID" in
            rhel)
                subscription-manager repos --enable "codeready-builder-for-rhel-$MAJOR-$(uname -m)-rpms" >/dev/null 2>&1 ||
                    warn "could not enable CodeReady Builder; EPEL may miss a dependency"
                pkg_install "https://dl.fedoraproject.org/pub/epel/epel-release-latest-$MAJOR.noarch.rpm"
                ;;
            ol) pkg_install "oracle-epel-release-el$MAJOR" ;;
            *)
                pkg_install dnf-plugins-core epel-release
                if [ "$MAJOR" = 8 ]; then dnf config-manager --set-enabled powertools >/dev/null 2>&1 || true; else dnf config-manager --set-enabled crb >/dev/null 2>&1 || true; fi
                ;;
        esac
    fi
    pkg_install mediainfo
else
    [ "$apt_updated" = yes ] || apt_update
    pkg_install mediainfo
fi
good "$(mediainfo --Version | tail -n 1)"

# --- FFmpeg ------------------------------------------------------------------------------------------

step "FFmpeg"
case "$FFMPEG" in
    keep)
        command -v ffmpeg >/dev/null || die "there is no ffmpeg on the PATH to keep"
        ;;
    image)
        RUNTIME=$(command -v podman || command -v docker || true)
        if [ -z "$RUNTIME" ]; then
            say "copying FFmpeg out of the image needs podman or docker"
            confirm "Install podman for that?" || die "pass --ffmpeg DIR with your own ffmpeg and ffprobe instead"
            [ "$FAMILY" = deb ] && [ "$apt_updated" = no ] && apt_update
            pkg_install podman
            RUNTIME=$(command -v podman)
        fi
        had_image=no
        "$RUNTIME" image inspect "$FFMPEG_IMAGE" >/dev/null 2>&1 && had_image=yes
        run "$RUNTIME" pull -q --platform "linux/$ARCH" "$FFMPEG_IMAGE" >/dev/null
        container=$("$RUNTIME" create --platform "linux/$ARCH" "$FFMPEG_IMAGE" /ffmpeg)
        run "$RUNTIME" cp "$container:/ffmpeg" /usr/local/bin/ffmpeg
        run "$RUNTIME" cp "$container:/ffprobe" /usr/local/bin/ffprobe
        "$RUNTIME" rm "$container" >/dev/null
        [ "$had_image" = yes ] || "$RUNTIME" rmi "$FFMPEG_IMAGE" >/dev/null 2>&1 || true
        chmod 0755 /usr/local/bin/ffmpeg /usr/local/bin/ffprobe
        ;;
    *)
        run install -m 0755 "$FFMPEG/ffmpeg" "$FFMPEG/ffprobe" /usr/local/bin/
        ;;
esac
command -v restorecon >/dev/null && restorecon /usr/local/bin/ffmpeg /usr/local/bin/ffprobe 2>/dev/null || true
FFMPEG_BIN=$(command -v ffmpeg) || die "ffmpeg is not on the PATH"
good "$("$FFMPEG_BIN" -hide_banner -version | head -n 1 | cut -d' ' -f1-3) at $FFMPEG_BIN"

# --- Redis -------------------------------------------------------------------------------------------

step "Redis"
if [ "$REDIS" != local ]; then
    good "using $(printf '%s' "$REDIS_URI" | sed 's|//[^@]*@|//***@|'); the doctor checks it below"
else
    if [ "$FAMILY" = el ]; then
        if ! grep -q '^redis-[89]\|^redis-[1-9][0-9]' <<<"$(rpm -q redis 2>/dev/null)"; then
            say "Redis 8 with the JSON and Search modules comes from Redis' own repository"
            run rpm --import https://packages.redis.io/keys/rpm
            cat >/etc/yum.repos.d/redis.repo <<EOF
[Redis]
name=Redis
baseurl=https://packages.redis.io/rpm/rockylinux$MAJOR
enabled=1
gpgcheck=1
gpgkey=https://packages.redis.io/keys/rpm
EOF
            # EL8 hides packages that its own redis module stream also provides.
            [ "$MAJOR" = 8 ] && dnf -y -q module disable redis >/dev/null 2>&1 || true
            pkg_install redis
        fi
        REDIS_SERVICE=redis
    else
        if ! grep -q '^6:[89]\|^6:[1-9][0-9]' <<<"$(dpkg-query -W -f '${Version}' redis-server 2>/dev/null)"; then
            say "Redis 8 with the JSON and Search modules comes from Redis' own repository"
            [ "$apt_updated" = yes ] || apt_update
            pkg_install ca-certificates curl gpg
            curl -fsSL https://packages.redis.io/keys/deb | gpg --dearmor --yes -o /usr/share/keyrings/redis-archive-keyring.gpg
            chmod 644 /usr/share/keyrings/redis-archive-keyring.gpg
            echo "deb [signed-by=/usr/share/keyrings/redis-archive-keyring.gpg] https://packages.redis.io/deb $CODENAME main" >/etc/apt/sources.list.d/redis.list
            apt_update
            pkg_install redis
        fi
        REDIS_SERVICE=redis-server
    fi
    if [ "$SYSTEMD" = yes ]; then
        run systemctl enable --now "$REDIS_SERVICE"
        good "$(redis-server --version | cut -d' ' -f1-3), listening on localhost:6379"
    else
        warn "no systemd here: start Redis with its packaged config, which loads the modules: redis-server /etc/redis/redis.conf"
    fi
fi

# --- Encore ------------------------------------------------------------------------------------------

step "Encore"
NOLOGIN=$(command -v nologin || echo /sbin/nologin)
if ! id encore >/dev/null 2>&1; then
    run useradd --system --user-group --home-dir /var/lib/encore --shell "$NOLOGIN" encore
fi
install -d -m 0755 /opt/encore /etc/systemd/system
install -d -m 0750 -o root -g encore /etc/encore /etc/encore/profiles
install -d -m 0750 -o encore -g encore /var/lib/encore /var/lib/encore/tmp
run install -m 0644 "$JAR" "/opt/encore/encore-$ROLE.jar"
for dir in "${MEDIA[@]}"; do
    if [ ! -d "$dir" ]; then
        install -d -m 0775 -o encore -g encore "$dir"
        say "made $dir, owned by encore"
    elif ! runuser -u encore -- test -w "$dir"; then
        warn "$dir exists but encore cannot write to it; give the encore user or group access"
    fi
done
if [ ! -e /etc/encore/profiles/profiles.yml ]; then
    install -m 0640 -o root -g encore "$PLUS_DIR"/profiles/*.yml /etc/encore/profiles/
    say "sample profiles in /etc/encore/profiles (web: 720p and 360p H.264 with thumbnails)"
fi

if [ -e /etc/encore/application.yml ]; then
    say "keeping /etc/encore/application.yml"
else
    security=""
    if [ "$ROLE" = web ]; then
        password=${ENCORE_ADMIN_PASSWORD:-}
        if [ -z "$password" ] && [ "$YES" = no ]; then
            read -r -s -p "    Password for $ADMIN (empty: make one up): " password </dev/tty || true
            echo
            if [ -n "$password" ]; then
                read -r -s -p "    Once more: " again </dev/tty || true
                echo
                [ "$password" = "$again" ] || die "the passwords differ"
            fi
        fi
        if [ -z "$password" ]; then
            password=$(head -c 18 /dev/urandom | base64 | tr -d '/+=')
            umask 077
            printf '%s\n' "$password" >/etc/encore/admin-password
            umask 022
            say "the password for $ADMIN is in /etc/encore/admin-password (only root can read it)"
        fi
        hash=$(printf '%s\n' "$password" | "$JAVA" -jar "/opt/encore/encore-$ROLE.jar" hash-password)
        unset password again
        security="  security:
    enabled: true
    users:
      $ADMIN:
        password: \"$hash\"
        role: ADMIN"
    fi
    {
        echo "# Written by plus/install.sh on $(date -u +%F). Every setting: docs/configuration.md"
        [ "$ROLE" = web ] && printf 'server:\n  port: %s\n' "$PORT"
        echo "encore-settings:"
        echo "  redis:"
        echo "    uri: \"$REDIS_URI\""
        echo "  profile:"
        echo "    location: file:/etc/encore/profiles/profiles.yml"
        [ "$ROLE" = worker ] && echo "  worker-drain-queue: true"
        [ -n "$security" ] && echo "$security"
        true
    } >/etc/encore/application.yml
    chown root:encore /etc/encore/application.yml
    chmod 0640 /etc/encore/application.yml
    good "settings in /etc/encore/application.yml"
fi

cat >/etc/encore/encore.env <<EOF
# Read by encore-$ROLE.service and by the encore command. Written by plus/install.sh.
SPRING_CONFIG_ADDITIONAL_LOCATION=file:/etc/encore/
ENCORE_TMPDIR=/var/lib/encore/tmp
JAVA_OPTS="-XX:MaxRAMPercentage=50 --enable-native-access=ALL-UNNAMED"
EOF

read_write_paths="/var/lib/encore"
for dir in "${MEDIA[@]}"; do read_write_paths="$read_write_paths -$dir"; done
if [ "$ROLE" = web ]; then restart="on-failure"; else restart="always"; fi
# Only a port below 1024 needs a capability; everything else runs with none.
capabilities=""
[ "$ROLE" = web ] && [ "$PORT" -lt 1024 ] && capabilities="CAP_NET_BIND_SERVICE"
cat >/etc/systemd/system/encore-"$ROLE".service <<EOF
# Written by plus/install.sh; running it again rewrites this file. Local changes: systemctl edit encore-$ROLE
[Unit]
Description=Encore Plus (encore-$ROLE)
Documentation=https://github.com/Eric-Jalal/encore-plus/blob/master/docs/install.md
After=network-online.target redis.service redis-server.service
Wants=network-online.target

[Service]
User=encore
Group=encore
EnvironmentFile=/etc/encore/encore.env
WorkingDirectory=/var/lib/encore
ExecStart=$JAVA \$JAVA_OPTS -jar /opt/encore/encore-$ROLE.jar
SuccessExitStatus=143
Restart=$restart
RestartSec=10
LimitNOFILE=65536
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=strict
ProtectHome=read-only
ReadWritePaths=$read_write_paths
ProtectKernelTunables=yes
ProtectKernelModules=yes
ProtectKernelLogs=yes
ProtectControlGroups=yes
ProtectClock=yes
ProtectHostname=yes
ProtectProc=invisible
RestrictSUIDSGID=yes
RestrictNamespaces=yes
RestrictRealtime=yes
RestrictAddressFamilies=AF_UNIX AF_INET AF_INET6 AF_NETLINK
LockPersonality=yes
RemoveIPC=yes
KeyringMode=private
SystemCallArchitectures=native
SystemCallFilter=@system-service
CapabilityBoundingSet=$capabilities
AmbientCapabilities=$capabilities
# Not set, on purpose: MemoryDenyWriteExecute (the JVM's JIT compiler writes code), PrivateDevices (hardware
# encoders need /dev/dri or the GPU's device files).

[Install]
WantedBy=multi-user.target
EOF

cat >/usr/local/bin/encore <<EOF
#!/bin/sh
# Written by plus/install.sh. encore doctor [--json] | $([ "$ROLE" = web ] && echo "hash-password | ")status | logs | restart | stop | start
set -a
. /etc/encore/encore.env
set +a
JAR=/opt/encore/encore-$ROLE.jar
case "\${1:-}" in
    doctor)
        shift
        if [ "\$(id -u)" -eq 0 ]; then exec runuser -u encore -- $JAVA \$JAVA_OPTS -jar "\$JAR" doctor "\$@"; fi
        exec $JAVA \$JAVA_OPTS -jar "\$JAR" doctor "\$@"
        ;;
$([ "$ROLE" = web ] && echo "    hash-password) exec $JAVA -jar \"\$JAR\" hash-password ;;")
    status | restart | stop | start) exec systemctl "\$1" encore-$ROLE ;;
    logs) exec journalctl -u encore-$ROLE -f ;;
    *) echo "usage: encore doctor [--json] | $([ "$ROLE" = web ] && echo "hash-password | ")status | logs | restart | stop | start" >&2; exit 2 ;;
esac
EOF
chmod 0755 /usr/local/bin/encore
good "encore-$ROLE.service, and the encore command (encore doctor, encore logs, ...)"

if [ "$OPEN_FIREWALL" = yes ] && [ "$ROLE" = web ]; then
    if command -v firewall-cmd >/dev/null && firewall-cmd --state >/dev/null 2>&1; then
        run firewall-cmd -q --permanent --add-port="$PORT/tcp"
        run firewall-cmd -q --reload
    elif command -v ufw >/dev/null; then
        run ufw allow "$PORT/tcp"
    else
        warn "no firewalld or ufw running; nothing to open"
    fi
fi

# --- Doctor and start --------------------------------------------------------------------------------

step "Doctor"
set +e
/usr/local/bin/encore doctor
doctor=$?
set -e

if [ "$SYSTEMD" = yes ]; then systemctl daemon-reload; fi
if [ "$doctor" -ne 0 ]; then
    printf '\n%sThe doctor found problems.%s Fix them, run %sencore doctor%s again, then: systemctl enable --now encore-%s\n' "$YELLOW" "$OFF" "$BOLD" "$OFF" "$ROLE"
    exit 1
fi
if [ "$START" = no ] || [ "$SYSTEMD" = no ]; then
    printf '\n%sInstalled.%s Start it with: systemctl enable --now encore-%s\n' "$GREEN" "$OFF" "$ROLE"
    exit 0
fi
step "Starting encore-$ROLE"
run systemctl enable --now "encore-$ROLE"
systemctl restart "encore-$ROLE"
if [ "$ROLE" = web ]; then
    for _ in $(seq 1 60); do
        curl -fsS -o /dev/null "http://localhost:$PORT/actuator/health" 2>/dev/null && break
        sleep 1
    done
    if curl -fsS -o /dev/null "http://localhost:$PORT/actuator/health" 2>/dev/null; then
        printf '\n%sEncore is running.%s Open http://%s:%s/ and sign in as %s.\n' "$GREEN" "$OFF" "$(hostname -f 2>/dev/null || hostname)" "$PORT" "$ADMIN"
    else
        die "encore-web did not answer on port $PORT within a minute; see: encore logs"
    fi
else
    printf '\n%sThe worker is running.%s It works the queue in %s; see: encore logs\n' "$GREEN" "$OFF" "$(printf '%s' "$REDIS_URI" | sed 's|//[^@]*@|//***@|')"
fi
