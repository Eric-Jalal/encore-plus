# Web UI

`encore-web` serves a web UI at `/ui/`. Opening the server's root address redirects there. People can use it to follow and manage jobs without calling the API by hand:

- **Jobs:** every job, newest first. Filter by status, or search by external id, base name or profile. Sort by creation time or priority, and page through the results. The list refreshes every five seconds while the tab is open.
- **Job:** live progress and run time, the request, inputs with their analyzed streams, output files, VMAF quality metrics, the failure message, and the full job as JSON. Admins can cancel a job, or **Run again** to open a copy of the request in the form.
- **New job:** a form for the common fields, and a JSON view with every field the API accepts. The help under each field comes from the API's own OpenAPI document, so it follows the API without anyone updating the UI.
- **Queue:** how many jobs and segments are waiting in each priority queue, in order.

The UI is a thin client: it calls the same endpoints as any API client (`/encoreJobs`, `/queue`, `/queueCount`) and adds no rules of its own. Encore does all the work.

## Design: nothing to maintain

The UI is plain HTML, CSS and JavaScript modules in `encore-web/src/main/resources/ui/`. There is no build step, no `package.json`, no framework and no third-party code, so there are no dependencies to update or audit. The files ship inside the `encore-web` jar, Docker image and native binary, and change only when Encore changes.

The UI uses only paths relative to itself. It keeps working behind a proxy that serves Encore under a path prefix, as long as the proxy forwards `X-Forwarded-Prefix` (Encore already sets `server.forward-headers-strategy: framework`).

## Signing in

With [security](deployment.md#security) off, the UI is open, the same as the API. A yellow **Open access** badge in the top bar is a reminder of that.

With security on, people sign in with a user from `encore-settings.security.users`. The UI follows the same roles as the API:

| Role    | In the UI                                                      |
| ------- | -------------------------------------------------------------- |
| `USER`  | Sees jobs and the queue. Shown as **Viewer**.                  |
| `ADMIN` | Also creates, runs again and cancels jobs. Shown as **Admin**. |

After signing in, the browser holds a session cookie (`HttpOnly`, `SameSite=Lax`). Every change made through a session also needs a CSRF token, which the UI sends for you. API clients are not affected: they still send HTTP basic auth on each request, need no token, and get a `401` basic auth challenge when they send no credentials.

### Several `encore-web` replicas

Sessions are kept in the memory of the `encore-web` instance that created them. With more than one replica behind a load balancer, turn on session affinity (sticky sessions) for the UI, or a request that reaches another replica will ask the person to sign in again. Examples:

- Kubernetes ingress-nginx: `nginx.ingress.kubernetes.io/affinity: cookie`
- A Kubernetes `Service`: `sessionAffinity: ClientIP`

The idle timeout is Spring Boot's `server.servlet.session.timeout` (default `30m`).

## Settings

| Property                     | Default | Description                                                                        |
| ---------------------------- | ------- | ---------------------------------------------------------------------------------- |
| `encore-settings.ui.enabled` | `true`  | Serve the UI. When `false`, nothing under `/ui/` is served and `/` stays unmapped. |

`encore-worker` has no web server and is not affected.

## Security headers

Every UI response carries a strict `Content-Security-Policy`: scripts, styles and API calls may come only from Encore itself, no other site may frame the UI, and there is no inline script. The UI builds every page with DOM calls and never inserts text from the API as HTML.
