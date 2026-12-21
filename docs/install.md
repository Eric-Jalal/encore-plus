# Installing on Linux servers

There are two ways to run Encore Plus:

- **In containers.** [`plus/compose.yml`](https://github.com/Eric-Jalal/encore-plus/blob/master/plus/compose.yml) for one machine, or the image from [`plus/Dockerfile`](https://github.com/Eric-Jalal/encore-plus/blob/master/plus/Dockerfile) on Kubernetes or any other container platform (see [Deployment](deployment.md)). The image already has FFmpeg and MediaInfo. Use this when you have a container platform.
- **Straight on the servers**, with the installer [`plus/install.sh`](https://github.com/Eric-Jalal/encore-plus/blob/master/plus/install.sh). It installs what Encore needs on RHEL, Rocky Linux, AlmaLinux, Oracle Linux, CentOS Stream, Debian and Ubuntu, runs the [doctor](doctor.md), and starts Encore as a systemd service. This page is about that way.

## What Encore needs

| What                      | Why                                                                                                                    |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| Java 25                   | Encore is a Java application (Kotlin and Spring Boot).                                                                 |
| FFmpeg 8 or newer         | `ffmpeg` does every transcode; `ffprobe` reads every input. Both from the same build.                                  |
| MediaInfo                 | `mediainfo` reads every input too, next to ffprobe.                                                                    |
| Redis 8, JSON and Search  | Jobs and queues live in Redis, stored with the JSON module and found with the Search module. Only encore-web's machine needs it, or none if you have one. |
| Storage                   | Every machine that transcodes sees the inputs and outputs under the same paths, such as an NFS or SMB mount.          |

Encore runs exactly three programs, `ffmpeg`, `ffprobe` and `mediainfo`, by name from the `PATH`. Nothing else.

## What it does not need

- **MP4Box, mp4info, Bento4 or Unified Streaming's mp4split.** Packaging into HLS or DASH is not Encore's job. Encore writes the files your profiles ask for (MP4 by default) and leaves packaging to the next step in your chain.
- **Vulkan, CUDA, VAAPI or other GPU drivers**, unless a profile uses a hardware encoder (`h264_nvenc`, `hevc_vaapi`, `h264_qsv`) or a GPU filter. The sample profile and SVT's profiles encode with libx264 and libx265 on the CPU.
- **An AC-3 library.** FFmpeg's own `ac3` and `eac3` encoders are built in.
- **libfdk_aac**, unless a profile sets `codec: libfdk_aac`. It is non-free: FFmpeg builds that include it may not be passed on, so no public build has it. Build FFmpeg yourself with `--enable-nonfree --enable-libfdk-aac`, or use `codec: aac`.
- **libvmaf**, unless a profile turns VMAF on. The static build below has it.

## What the distributions ship

What the package repositories offered in December 2026, checked on each release:

| Release                 | Java 25                                         | MediaInfo              | FFmpeg                                  | Redis 8 with the modules |
| ----------------------- | ----------------------------------------------- | ---------------------- | --------------------------------------- | ------------------------ |
| RHEL, Rocky, Alma 10    | `java-25-openjdk-headless`                      | EPEL, 25.07            | EPEL `ffmpeg-free` 7.1: too old         | packages.redis.io        |
| RHEL, Rocky, Alma 9     | `java-25-openjdk-headless`                      | EPEL, 23.09            | EPEL `ffmpeg-free` 7.1: too old         | packages.redis.io        |
| RHEL, Rocky, Alma 8     | none: Eclipse Temurin from packages.adoptium.net | EPEL, 23.09           | too old                                 | packages.redis.io        |
| Debian 13               | `openjdk-25-jre-headless`                       | 25.04                  | 7.1: too old                            | packages.redis.io        |
| Debian 12               | none: Eclipse Temurin from packages.adoptium.net | 23.04                 | too old                                 | packages.redis.io        |
| Ubuntu 24.04            | `openjdk-25-jre-headless`                       | 24.01                  | 6.1: too old                            | packages.redis.io        |

Two things follow from that table:

- **FFmpeg comes from elsewhere on every release.** The installer copies the static build from the `mwader/static-ffmpeg` image, the same FFmpeg 9 that `plus/Dockerfile` uses. It is one self-contained binary for x86_64 or aarch64 with libx264, libx265, SVT-AV1, libvmaf and most other codecs, and it runs on any Linux. Copying it needs podman or docker on the machine for a moment; the installer offers to install podman if neither is there.
- **Redis comes from Redis' own repository** (packages.redis.io). The distributions' own Redis packages (6.2 on RHEL 9, 7.0 on Ubuntu 24.04, 8.0 on Debian 13) come without the modules, and RHEL 10 ships only Valkey, which Encore is not tested with. Redis' packages include the JSON and Search modules and load them from their own config, `/etc/redis/redis.conf`, which their systemd service uses. A `redis-server` started by hand without that file has no modules, and the doctor will say so.

## The installer

### 1. Build Encore

There are no published releases of Encore Plus yet, so build the jar first, as a normal user, with JDK 25:

```bash
git clone https://github.com/Eric-Jalal/encore-plus.git
cd encore-plus
./gradlew :encore-web:bootJar -x test        # or :encore-worker:bootJar for a worker
```

Build it on the server, or on a build machine and copy the checkout (or just `plus/` and the jar) to the server.

### 2. Run it

```bash
sudo plus/install.sh
```

It asks for each choice, with a default for every one: where FFmpeg comes from, which Redis, the HTTP port, the admin user and their password, and the folders Encore reads and writes media in. Then it shows the plan and waits for a yes before it changes anything:

```text
Encore Plus installer: Rocky Linux 9.7 (Blue Onyx), arm64, encore-web

==> The plan
    Java 25        install it
    MediaInfo      install it
    FFmpeg         copy the static build from docker.io/mwader/static-ffmpeg:9.0.2 to /usr/local/bin
    Redis          install Redis 8 from packages.redis.io
    Encore         encore-web-1.1.1-boot.jar to /opt/encore/encore-web.jar, settings in /etc/encore
    Media          /srv/media
    Web            port 8080, admin user admin
    Service        encore-web.service, started when the doctor finds no problems
    Go ahead? [Y/n]
```

It ends with the doctor's report. With no problems it starts the service; otherwise it stops and says what to fix:

```text
==> Doctor
Encore doctor: encore-web on transcode-01
...
Everything Encore needs is in place. (853 ms)

==> Starting encore-web
    $ systemctl enable --now encore-web

Encore is running. Open http://transcode-01:8080/ and sign in as admin.
```

### Without questions

For Ansible, cloud-init and other automation, `--yes` takes the options given and the defaults for the rest:

```bash
sudo ENCORE_ADMIN_PASSWORD='…' plus/install.sh --yes --media /mnt/media --open-firewall
```

Without `ENCORE_ADMIN_PASSWORD`, it makes up a password and saves it in `/etc/encore/admin-password`, readable by root only. The exit code is `0` when Encore was installed and the doctor found no problems, and `1` otherwise.

| Option                    | Meaning                                                                                                                                                                                      |
| ------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `--role web\|worker`      | `web` (default): encore-web with the API, the web UI and transcoding. `worker`: encore-worker, transcoding only.                                                                            |
| `--jar FILE`              | The boot jar to install. Default: the newest one built in this checkout.                                                                                                                     |
| `--ffmpeg image\|keep\|DIR` | `image`: copy the static build out of `mwader/static-ffmpeg:9.0.2` (default). `keep`: use the `ffmpeg` already on the `PATH` (default when it is 8 or newer). `DIR`: copy `ffmpeg` and `ffprobe` from `DIR`, such as your own build. Another image: `FFMPEG_IMAGE=…`. |
| `--redis local\|URI`      | `local`: install Redis 8 on this machine (default for encore-web). Or the URI of a Redis you have, such as `redis://:password@redis.internal:6379`.                                          |
| `--port N`                | encore-web's HTTP port (default 8080).                                                                                                                                                       |
| `--media DIR`             | A folder Encore reads and writes media in; repeat for more (default `/srv/media`). A missing folder is made and owned by `encore`; an existing one is left as it is.                        |
| `--admin NAME`            | The admin user to create (default `admin`).                                                                                                                                                  |
| `--open-firewall`         | Open the port in firewalld or ufw.                                                                                                                                                           |
| `--no-start`              | Install everything, but do not enable or start the service.                                                                                                                                  |
| `--yes`                   | Ask nothing.                                                                                                                                                                                 |

### What it puts where

| Path                                  | What                                                                                                    |
| ------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| `/opt/encore/encore-web.jar`          | Encore (or `encore-worker.jar`)                                                                         |
| `/etc/encore/application.yml`         | The settings: Redis, the profile location, the port and the admin user with a bcrypt hash of the password. Written once, never overwritten. See [Configuration](configuration.md). |
| `/etc/encore/profiles/`               | The profiles, starting with the sample `web` profile. Written once.                                     |
| `/etc/encore/encore.env`              | Environment for the service: where the settings are, `ENCORE_TMPDIR`, `JAVA_OPTS`                      |
| `/etc/systemd/system/encore-web.service` | The service, rewritten by every run. Change it with `systemctl edit encore-web`.                    |
| `/usr/local/bin/ffmpeg`, `ffprobe`    | The static FFmpeg                                                                                       |
| `/usr/local/bin/encore`               | `encore doctor`, `encore logs`, `encore status`, `encore restart`, `encore hash-password`               |
| `/var/lib/encore/tmp`                 | Temporary files                                                                                         |
| `/etc/yum.repos.d/redis.repo` or `/etc/apt/sources.list.d/redis.list` | Redis' repository, when it installs Redis. Likewise EPEL on the RHEL family, and Adoptium's repository where the release has no Java 25. |

Encore runs as the system user `encore`, with no login shell.

### The service

The unit runs Encore with no capabilities (unless the port is below 1024), a read-only system apart from `/var/lib/encore` and the media folders, a private `/tmp`, no access to home folders, and a system call filter. `systemd-analyze security encore-web` rates it 1.9 out of 10, where lower is better. Two settings are left out on purpose: `MemoryDenyWriteExecute` would stop the JVM's JIT compiler, and `PrivateDevices` would hide the GPU from hardware encoders.

```bash
encore status          # systemctl status encore-web
encore logs            # journalctl -u encore-web -f
encore doctor          # the doctor, as the encore user, with the service's settings
encore hash-password   # a {bcrypt} hash for another user in application.yml
encore restart         # after changing the settings
```

### More machines

encore-web transcodes too, so one machine is a complete installation. For more capacity, add workers that take jobs from the same Redis:

```bash
./gradlew :encore-worker:bootJar -x test
sudo plus/install.sh --role worker --redis redis://:password@transcode-01:6379 --media /mnt/media
```

- The Redis the installer sets up listens on localhost only. To share it with workers, set `bind` and `requirepass` in `/etc/redis/redis.conf`, restart it, put the password in encore-web's `encore-settings.redis.uri` too, and let only the workers reach port 6379.
- Every machine needs the media under the same paths: a job names its input and output folders, and any machine may run it.
- A worker works the queue until it is empty and exits; systemd starts it again ten seconds later. See [Scaling workers](deployment.md#scaling-workers) for priorities and queues.

### Upgrading

Build the new jar and run the installer again. It keeps `/etc/encore/application.yml` and the profiles, rewrites the service, runs the doctor, and restarts Encore.

### Removing

```bash
sudo systemctl disable --now encore-web
sudo rm -r /opt/encore /etc/encore /var/lib/encore /usr/local/bin/encore /etc/systemd/system/encore-web.service
sudo userdel encore
```

FFmpeg, MediaInfo, Java and Redis stay; remove them with the package manager (FFmpeg: `/usr/local/bin/ffmpeg` and `ffprobe`).

## Your own FFmpeg

Build your own FFmpeg when profiles need something the static build lacks, such as libfdk_aac, or SVT's `dnenhance` filter for neural dialogue enhancement (SVT's [`ffmpeg-encore`](https://github.com/svt/homebrew-avtools) formula builds FFmpeg with it, and Homebrew runs on Linux too). Put `ffmpeg` and `ffprobe` in one folder and run the installer with `--ffmpeg /that/folder`, or install them anywhere on the `PATH` of the `encore` user and use `--ffmpeg keep`. Then ask the doctor: it test-encodes with every encoder your profiles name.

## Hardware encoders

Install the vendor's driver, give the `encore` user the device (for VAAPI and Quick Sync usually `sudo usermod -aG render,video encore`; for NVENC, a working `nvidia-smi`), and use an FFmpeg built with that encoder. The static build has Intel Quick Sync (`h264_qsv`, `hevc_qsv`, `av1_qsv`) and V4L2 (`h264_v4l2m2m`), but not NVENC or VAAPI. The doctor tries each hardware encoder a profile names; when that fails without the profile's device options, it reports a warning, not a problem.
