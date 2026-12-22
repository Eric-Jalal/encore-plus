<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="plus/assets/logo-dark.svg">
    <img src="plus/assets/logo-light.svg" alt="Encore Plus" width="400">
  </picture>
</p>

<p align="center">
  <b>Video transcoding as a service, built on FFmpeg and Spring Boot.</b><br>
  Now with a web UI, sign-in with the accounts your company already has,<br>
  an installer for plain Linux servers and a doctor for when things look off.
</p>

<p align="center">
  <a href="LICENSE"><img alt="License EUPL-1.2" src="https://img.shields.io/badge/license-EUPL--1.2-1f7a3a"></a>
  <img alt="Java 25" src="https://img.shields.io/badge/Java-25-1f7a3a">
  <img alt="Kotlin 2.3" src="https://img.shields.io/badge/Kotlin-2.3-1f7a3a">
  <img alt="Spring Boot 4.1" src="https://img.shields.io/badge/Spring%20Boot-4.1-1f7a3a">
  <img alt="FFmpeg 9" src="https://img.shields.io/badge/FFmpeg-9-1f7a3a">
  <a href="https://github.com/svt/encore"><img alt="Built on svt/encore" src="https://img.shields.io/badge/built%20on-svt%2Fencore-57606a"></a>
</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="plus/assets/jobs-dark.png">
  <img src="plus/assets/jobs-light.png" alt="The job list: queued, running, failed, cancelled and finished jobs, with live progress">
</picture>

Encore Plus is [SVT's Encore](https://github.com/svt/encore) with the parts we wanted for running it inside a company: a web UI for the people who don't live in Swagger, sign-in through the identity provider you already pay for, an installer for servers without Kubernetes, a doctor that finds what's missing before your first job does, and a handful of bug fixes.

Underneath it is still Encore, and that's the point. FFmpeg behind a REST API, jobs queued in Redis with priorities, reusable YAML transcoding profiles, progress callbacks, segmented encoding, VMAF, and as many workers as your cluster can afford. Our additions live in their own corners of the code, so keeping up with upstream stays boring. Boring is good.

## What's extra

|                          | Encore                                  | Encore Plus                                                                                          |
| ------------------------ | --------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| **Web UI**               | Swagger UI                              | Jobs, job details, a new-job form and the queue, all updating live, plus a Health page for admins     |
| **Sign-in**              | HTTP basic auth                         | Basic auth for API clients as before, plus browser sign-in with Google, Microsoft Entra ID, Okta, Keycloak or any OpenID Connect provider |
| **Who can do what**      | A role per configured user              | The same, plus roles from your provider: Workspace domain, group, app role or verified email          |
| **Searching jobs**       | Fails on `:` `@` `.` `/` or spaces      | Finds them                                                                                           |
| **Segmented jobs**       | `%`, spaces or `'` in the name break them; a failed segment shows as Cancelled | Work, and failures show as Failed                                       |
| **Thumbnails and VMAF**  | Some file and folder names break them   | Fixed                                                                                                |
| **Worker draining**      | Grows the stack with every job          | Constant stack, however long the queue                                                               |
| **Installing on servers** | Docker images, or by hand             | [A wizard](docs/install.md) for RHEL, Rocky, Alma, Debian and Ubuntu: Java, FFmpeg, MediaInfo and Redis, then the doctor, then a locked-down systemd service |
| **Checking an install**  | Wait for the first job to fail          | [`doctor`](docs/doctor.md): FFmpeg, MediaInfo, the encoders and filters your profiles need, Redis and storage, checked in one go |
| **Passwords in config**  | Plain text, or a hash you make yourself | `hash-password` prints a `{bcrypt}` hash to paste in                                                  |
| **Run it locally**       | Pulls SVT's image                       | [`plus/`](plus) builds this repository, FFmpeg included                                              |

The exact difference, always up to date: [compare with svt/encore](https://github.com/svt/encore/compare/master...Eric-Jalal:encore-plus:master).

## The web UI

Open your Encore and you get this instead of an error page. Follow jobs as they run, find any job by its external id, base name or profile, read why something failed, cancel what shouldn't run and run again what should. Admins create jobs with a form, or with the raw JSON when the form isn't enough. Viewers see everything and can break nothing.

<table>
  <tr>
    <td width="50%">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="plus/assets/job-dark.png">
        <img src="plus/assets/job-light.png" alt="A finished job: progress, the request, the analyzed input and five output files">
      </picture>
    </td>
    <td width="50%">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="plus/assets/new-dark.png">
        <img src="plus/assets/new-light.png" alt="The new job form, with help text taken from the API">
      </picture>
    </td>
  </tr>
</table>

It's plain HTML, CSS and JavaScript modules served by `encore-web` itself, about 2,250 lines. No npm, no framework, no build step, no third-party code. There is nothing to upgrade and nothing for Dependabot to nag you about, and it ships inside the same jar and image as the rest of Encore. The help text in the form is read from the API's own OpenAPI document, so it keeps up with the API without anyone touching the UI.

It is careful in the boring ways too: a strict Content-Security-Policy, CSRF protection for browser sessions, light and dark themes, keyboard focus that survives the live refresh, and it still works behind a proxy that serves Encore under a path prefix.

More in [docs/web-ui.md](docs/web-ui.md).

## Sign in with the accounts you already have

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="plus/assets/signin-dark.png">
  <img align="right" width="340" src="plus/assets/signin-light.png" alt="The sign-in page, with a company SSO button and a password form">
</picture>

Configure your provider the standard Spring way and it shows up as a button. Encore runs the OpenID Connect flow, checks the signed ID token, and then gives out roles only where you said so. Signing in by itself gets you exactly nothing, which is how it should be.

```yaml
spring.security.oauth2.client.registration.google:
  client-id: your-client-id
  client-secret: your-client-secret
  scope: openid,email,profile

encore-settings:
  security:
    enabled: true
    sso:
      admin:
        - claim: email
          values: [alice@example.com]
      user:
        - provider: google
          claim: hd
          values: [example.com]
```

Email rules only count when the provider says the address is verified. Ofcourse you can mix in Entra app roles, Okta groups or Keycloak realm roles; there are ready configs for all of them in [docs/web-ui.md](docs/web-ui.md#single-sign-on). API clients keep using basic auth, so your pipelines don't notice a thing. Their passwords don't have to sit in the config in plain text either: `java -jar encore-web.jar hash-password` asks for one and prints a `{bcrypt}` hash to use instead.

<br clear="right">

## Ask the doctor

Encore needs FFmpeg 8 or newer, ffprobe, MediaInfo and Redis 8 with the JSON and Search modules. Your profiles may want more: libfdk_aac, libvmaf, SVT's patched `dnenhance` filter. The FFmpeg your distribution ships is probably older than 8 anyway. Normally you find all of this out from the first failed job, at the worst possible moment. Now you can find out before:

```bash
java -jar encore-web.jar doctor
```

```text
FFmpeg build
  [ OK ] encoders    test encodes passed: libx264, aac, mjpeg
  [FAIL] libfdk_aac  not in this FFmpeg build; profile archive needs it
                     -> libfdk_aac is non-free: build FFmpeg yourself with --enable-nonfree --enable-libfdk-aac ...
```

It reads the same settings Encore reads, parses every profile, makes a one second test clip and reads it back with ffprobe and MediaInfo, test-encodes with every encoder your profiles use, and pokes Redis with the commands Encore actually sends. Every problem comes with what to do about it. It exits with 1 when something is wrong and has `--json` for your pipelines, and admins get the same report in the web UI under **Health**. It runs the same way on worker hosts, wich is where the missing codec usually hides.

More in [docs/doctor.md](docs/doctor.md).

## Try it

You need Docker. That's it.

```bash
git clone https://github.com/Eric-Jalal/encore-plus.git
cd encore-plus
docker compose -f plus/compose.yml up --build
```

The first build takes a few minutes while Gradle downloads a good part of Maven Central. Then open <http://localhost:8080>, drop a video into `plus/media`, and create a job with the profile `web`, output folder `/media/out` and input `/media/<your file>`. You get a 720p and a 360p MP4 and a few thumbnails in `plus/media/out`. Or skip the UI:

```bash
curl -X POST http://localhost:8080/encoreJobs \
  -H 'Content-Type: application/json' \
  -d '{"profile": "web", "baseName": "my_video", "outputFolder": "/media/out",
       "inputs": [{"type": "AudioVideo", "uri": "/media/my_video.mp4"}]}'
```

Locally, security is off and the UI says so with a yellow **Open access** badge. To turn on sign-in, or change anything else, edit [`plus/config/application.yml`](plus/config/application.yml); it has the examples commented in. Your own profiles go in [`plus/profiles`](plus/profiles). After changing either, ask the doctor what it thinks:

```bash
docker compose -f plus/compose.yml exec encore java -jar encore-web.jar doctor
```

Running it for real? It's still Encore: [deployment](docs/deployment.md), [transcoding profiles](docs/transcoding-profiles.md), [the API](docs/api-guide.md), [all settings](docs/configuration.md). [`plus/Dockerfile`](plus/Dockerfile) builds the image with FFmpeg 9 and MediaInfo, if you don't want to bring your own base image.

## Put it on a server

Not everyone has a Kubernetes cluster lying around, and Encore doesn't need one. Build the jar with JDK 25, on the server or anywhere else, then run the installer as root on RHEL, Rocky, Alma, Oracle Linux, CentOS Stream, Debian or Ubuntu:

```bash
./gradlew :encore-web:bootJar -x test
sudo plus/install.sh
```

It asks a few questions (web or worker, port, where your media lives, a local Redis or one you already have), shows you the plan, and changes nothing untill you say yes. Then it:

- installs Java 25 from the distribution, or Eclipse Temurin where the distribution has none
- installs MediaInfo from EPEL or apt
- copies a static FFmpeg 9 out of a container image, because no distribution ships FFmpeg 8 or newer yet
- installs Redis 8 from Redis' own repository, because the distribution packages come without the JSON and Search modules
- runs Encore as its own `encore` user in a locked-down systemd unit (`systemd-analyze security` rates it 1.9, lower is better)
- asks the doctor, and starts the service only when the doctor finds no problems

For Ansible and friends, `--yes` and a few flags skip the questions. A worker on another machine is the same with `:encore-worker:bootJar` and `--role worker --redis redis://...`. Afterwards there is an `encore` command for the daily chores:

```bash
encore doctor          # is everything still in place
encore logs            # follow the service log
encore hash-password   # a {bcrypt} hash for another user
```

You don't need mp4split, MP4Box, Bento4, Vulkan or an AC-3 library: Encore runs `ffmpeg`, `ffprobe` and `mediainfo` and nothing else. GPU drivers only matter when a profile uses a hardware encoder. The options, upgrading and the rest: [docs/install.md](docs/install.md).

## Things to know

- **The installer has been tried** on Rocky 8 and 9, Alma 10, Debian 12 and 13 and Ubuntu 24.04, and on Debian 13 with a real systemd, all the way to a finished transcode under the locked-down service. Not yet with SELinux enforcing, or on a RHEL with a real subscription. Tell us how it goes.
- **No published images or releases.** Build with [`plus/Dockerfile`](plus/Dockerfile), or with Gradle and Java 25 (`./gradlew build`). The images under `ghcr.io/svt` are upstream Encore, without any of the above.
- **Sessions live in memory.** With several `encore-web` replicas behind a load balancer, turn on session affinity, or people get asked to sign in again on every other request.
- **API clients use basic auth.** Tokens from your identity provider work for people in the browser, not for API calls.
- **Signing out of Encore** doesn't sign you out of Google. That one is between you and Google.
- **The docs site at svt.github.io/encore** describes upstream Encore. The files in [`docs/`](docs) here are the same docs plus the extras.

## Credits

Encore is made by [SVT](https://www.svt.se), Sweden's public service television, and has run their transcoding in production since 2019. The hard parts are theirs: the queueing, the profiles, the FFmpeg plumbing. Encore Plus is an independent fork and is not made, endorsed or supported by SVT. Bugs that also exist in Encore are worth reporting to [svt/encore](https://github.com/svt/encore/issues) as well, so everyone gets the fix and not just a seperate copy of it.

Issues and pull requests are welcome here. The usual rules apply: [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[EUPL-1.2-or-later](LICENSE), like Encore. Copyright 2020-2026 Sveriges Television AB and the Encore Plus contributors.
