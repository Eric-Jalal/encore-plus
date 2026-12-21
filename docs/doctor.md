# Doctor

`encore doctor` checks that a machine has what Encore needs, and says what to do about anything that is missing. Run it after installing, after changing profiles or FFmpeg, and on every new worker host.

```bash
java -jar encore-web.jar doctor
```

```text
Encore doctor: encore-web on transcode-01
Linux 5.14.0-503.el9.x86_64 amd64, 16 CPUs, 62.5 GiB memory, Java 25.0.1+8-LTS

Programs
  [ OK ] ffmpeg     9.0.2 at /usr/local/bin/ffmpeg
  [ OK ] ffprobe    9.0.2 at /usr/local/bin/ffprobe
  [ OK ] mediainfo  25.10 at /usr/bin/mediainfo
  [ OK ] analysis   ffprobe and mediainfo read a test clip: 320x240 mpeg4, 2 channel aac

Profiles
  [ OK ] index  /etc/encore/profiles/profiles.yml names 2 profiles
  [ OK ] read   web, archive

FFmpeg build
  [ OK ] encoders    test encodes passed: libx264, aac, mjpeg
  [ OK ] filters     all 14 filters Encore and the profiles use are there
  [FAIL] libfdk_aac  not in this FFmpeg build; profile archive needs it
                     -> libfdk_aac is non-free: build FFmpeg yourself with --enable-nonfree --enable-libfdk-aac (that build may not be redistributed), or use codec aac in the profile.

Redis
  [ OK ] server       Redis 8.6.10 at redis.internal:6379
  [ OK ] modules      JSON and Search answer
  [ OK ] persistence  append-only file on

Storage
  [ OK ] temp folder  /var/tmp/encore, 412.7 GiB free

Security
  [ OK ] access  on: 1 user (1 admin), sign-in through entra

1 problem. Jobs that need what is missing will fail until the problems are fixed. (1874 ms)
```

## What it checks

| Group        | Checks                                                                                                                                                                                                                                                                  |
| ------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Settings     | Only shown when Encore's settings cannot be read, for example when `encore-settings.profile.location` is not set. Encore would not start with them either. The checks that do not depend on the settings still run.                                                    |
| Programs     | `ffmpeg`, `ffprobe` and `mediainfo` are on the `PATH`, run, and FFmpeg is version 8 or newer. `ffmpeg` and `ffprobe` come from the same build. A one second clip is made and read back the way Encore reads every input, with ffprobe and MediaInfo together.             |
| Profiles     | The profile index can be read and every profile in it parses. A profile that uses values from the job (`#{...}`) and fails without them is a warning, since it is checked again when a job uses it.                                                                     |
| FFmpeg build | Every encoder the profiles use is in the build and passes a short test encode. Every filter Encore and the profiles use is there: Encore's own, the deinterlace filter, `libvmaf` when VMAF is on, `dnenhance` or `dialoguenhance` for dialogue enhancement, and the filters named in `filters`. `drawtext`, used only by jobs with `debugOverlay`, is a warning. |
| Redis        | Encore can connect to `encore-settings.redis.uri` with a connection of its own, the server is Redis 8 or newer, the JSON and Search modules answer the commands Encore sends, and persistence is on. The password in the URI is never shown.                          |
| Storage      | The temp folder (`ENCORE_TMPDIR`, or the JVM's temp folder) and `encore-settings.shared-work-dir` exist, can be written to by the user that runs Encore, and have at least 2 GiB free.                                                                                   |
| Security     | encore-web only: whether sign-in is on, who can sign in, and whether anyone gets the Admin role.                                                                                                                                                                         |

Hardware encoders (`h264_nvenc`, `hevc_vaapi`, `h264_qsv` and others) are tested without the profile's device options. When that test fails, the doctor reports a warning rather than a problem, since the encoder may still work with the options the profile sets. Check that the device and its driver are visible to the user that runs Encore.

## Running it

The doctor reads the settings the same way the application does: `application.yml`, `./config/`, environment variables and `--name=value` arguments. It starts no web server and polls no queue, and for Redis it opens one short connection of its own, so it is safe to run next to a running instance and it still reports when Encore's settings or Redis are broken.

```bash
# encore-web, with its settings in ./config/application.yml
java -jar encore-web.jar doctor

# a worker host, with a setting on the command line
java -jar encore-worker.jar doctor --encore-settings.redis.uri=redis://redis.internal:6379

# the Docker setup in plus/
docker compose -f plus/compose.yml exec encore java -jar encore-web.jar doctor

# Kubernetes
kubectl exec deploy/encore-web -- java -jar /app/encore-web.jar doctor
```

The command runs from the jar. The GraalVM native binary does not have it; ask a running encore-web instead (below).

### Exit codes and JSON

| Exit code | Meaning                                   |
| --------- | ----------------------------------------- |
| `0`       | Nothing wrong, or only warnings           |
| `1`       | At least one problem                      |
| `2`       | The doctor could not run (native binary)  |

`--json` prints the report as JSON, and nothing else on stdout, for scripts and install pipelines:

```bash
java -jar encore-web.jar doctor --json | jq -r '.checks[] | select(.status != "OK") | "\(.status) \(.name): \(.detail)"'
```

## From a running encore-web

`GET /doctor` runs the same checks inside a running encore-web and returns the report as JSON. With [security](deployment.md#security) on, it needs the `ADMIN` role.

```bash
curl -u admin:password https://encore.example.com/doctor
```

In the [web UI](web-ui.md), admins find the same report under **Health**, with a **Check again** button.

!!! warning "Not a health probe"
    The doctor takes a second or more and runs FFmpeg. Keep liveness and readiness probes on `/actuator/health`, and run the doctor when something changed or something is wrong.
