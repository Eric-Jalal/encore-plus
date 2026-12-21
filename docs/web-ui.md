# Web UI

`encore-web` serves a web UI at `/ui/`. Opening the server's root address redirects there. People can use it to follow and manage jobs without calling the API by hand:

- **Jobs:** every job, newest first. Filter by status, or search by external id, base name or profile. Sort by creation time or priority, and page through the results. The list refreshes every five seconds while the tab is open.
- **Job:** live progress and run time, the request, inputs with their analyzed streams, output files, VMAF quality metrics, the failure message, and the full job as JSON. Admins can cancel a job, or **Run again** to open a copy of the request in the form.
- **New job:** a form for the common fields, and a JSON view with every field the API accepts. The help under each field comes from the API's own OpenAPI document, so it follows the API without anyone updating the UI.
- **Queue:** how many jobs and segments are waiting in each priority queue, in order.
- **Health:** for admins, the [doctor](doctor.md)'s report on this server: FFmpeg, MediaInfo, the profiles and the encoders and filters they need, Redis, storage and sign-in, each with what to do when something is off.

The UI is a thin client: it calls the same endpoints as any API client (`/encoreJobs`, `/queue`, `/queueCount`, `/doctor`) and adds no rules of its own. Encore does all the work.

## Design: nothing to maintain

The UI is plain HTML, CSS and JavaScript modules in `encore-web/src/main/resources/ui/`. There is no build step, no `package.json`, no framework and no third-party code, so there are no dependencies to update or audit. The files ship inside the `encore-web` jar, Docker image and native binary, and change only when Encore changes.

The UI uses only paths relative to itself. It keeps working behind a proxy that serves Encore under a path prefix, as long as the proxy forwards `X-Forwarded-Prefix` (Encore already sets `server.forward-headers-strategy: framework`).

## Signing in

With [security](deployment.md#security) off, the UI is open, the same as the API. A yellow **Open access** badge in the top bar is a reminder of that.

With security on, people sign in with a user from `encore-settings.security.users`, or through the organization's identity provider (see [Single sign-on](#single-sign-on)). The UI follows the same roles as the API:

| Role    | In the UI                                                      |
| ------- | -------------------------------------------------------------- |
| `USER`  | Sees jobs and the queue. Shown as **Viewer**.                  |
| `ADMIN` | Also creates, runs again and cancels jobs. Shown as **Admin**. |

After signing in, the browser holds a session cookie (`HttpOnly`, `SameSite=Lax`). Every change made through a session also needs a CSRF token, which the UI sends for you. API clients are not affected: they still send HTTP basic auth on each request, need no token, and get a `401` basic auth challenge when they send no credentials.

## Single sign-on

People can sign in with the organization's own identity provider instead of an Encore password: Google, Microsoft Entra ID, Okta, Keycloak, or any other OpenID Connect provider. Encore uses Spring Security's standard OpenID Connect client, so a provider is configured with the usual `spring.security.oauth2.client.*` properties, and Encore has no provider-specific code to maintain.

Each provider becomes a **Continue with …** button on the sign-in page. Register this redirect URI with the provider, using the registration id you choose (`google`, `entra` and so on):

```
https://<your-encore>/login/oauth2/code/<registration-id>
```

### Who gets which role

Signing in proves who someone is; it grants nothing by itself. Encore gives a role only when a rule under `encore-settings.security.sso` matches a claim the provider vouched for, such as an email address, a Google Workspace domain, a group or an app role:

```yaml
encore-settings:
  security:
    enabled: true
    sso:
      admin:              # rules that grant ADMIN (which includes USER)
        - claim: email
          values: [alice@example.com, bob@example.com]
      user:               # rules that grant USER
        - provider: google
          claim: hd
          values: [example.com]
```

| Field      | Description                                                                                                                       |
| ---------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `claim`    | A claim of the signed-in person: `email`, `hd`, `groups`, `roles`, … A dotted path such as `realm_access.roles` reads a nested claim. |
| `values`   | The rule matches when the claim, or any element of a list claim, equals one of these. `email` ignores case; other claims match exactly. |
| `provider` | Optional: the registration id the rule applies to. Without it, the rule applies to every configured provider.                     |

Someone who signs in but matches no rule sees a **No access yet** page and can do nothing.

!!! warning "Email addresses"
    An `email` rule matches only when the provider marks the address verified (`email_verified: true`). Microsoft Entra ID does not send that claim, so for Entra use groups or app roles. For a whole Google Workspace domain, use the `hd` claim: an `email` ending in your domain can also belong to a personal Google account.

### Provider examples

=== "Google"

    ```yaml
    spring.security.oauth2.client.registration.google:
      client-id: ${GOOGLE_CLIENT_ID}
      client-secret: ${GOOGLE_CLIENT_SECRET}
      scope: openid,email,profile
    encore-settings.security.sso.user:
      - provider: google
        claim: hd
        values: [example.com]
    ```

    Spring knows Google's endpoints from the registration id `google`.

=== "Microsoft Entra ID"

    ```yaml
    spring.security.oauth2.client:
      registration.entra:
        client-name: Microsoft
        client-id: ${ENTRA_CLIENT_ID}
        client-secret: ${ENTRA_CLIENT_SECRET}
        scope: openid,profile,email
      provider.entra:
        issuer-uri: https://login.microsoftonline.com/<tenant-id>/v2.0
    encore-settings.security.sso:
      admin:
        - provider: entra
          claim: roles
          values: [Encore.Admin]
      user:
        - provider: entra
          claim: roles
          values: [Encore.User]
    ```

    Define `Encore.Admin` and `Encore.User` as app roles on the app registration and assign people or groups to them. A `groups` claim with group object ids works as well, once the app registration emits it.

=== "Okta"

    ```yaml
    spring.security.oauth2.client:
      registration.okta:
        client-name: Okta
        client-id: ${OKTA_CLIENT_ID}
        client-secret: ${OKTA_CLIENT_SECRET}
        scope: openid,profile,email,groups
      provider.okta:
        issuer-uri: https://<your-org>.okta.com/oauth2/default
    encore-settings.security.sso.user:
      - provider: okta
        claim: groups
        values: [encore-users]
    ```

    Add a `groups` claim to the authorization server's ID token.

=== "Keycloak"

    ```yaml
    spring.security.oauth2.client:
      registration.keycloak:
        client-name: Keycloak
        client-id: encore
        client-secret: ${KEYCLOAK_CLIENT_SECRET}
        scope: openid,profile,email
      provider.keycloak:
        issuer-uri: https://<keycloak>/realms/<realm>
    encore-settings.security.sso.admin:
      - provider: keycloak
        claim: realm_access.roles
        values: [encore-admin]
    ```

### Password sign-in alongside

The users in `encore-settings.security.users` can still sign in to the UI with their password, below the provider buttons. To make people use the provider, turn that off with `encore-settings.ui.password-sign-in: false`. Those users keep working for API clients with basic auth. With a provider configured, `users` may be empty.

Signing out ends the Encore session only; the person stays signed in at the provider. Failed provider sign-ins are logged by `encore-web` with the reason, and the UI shows that sign-in did not complete. Successful ones are logged with the person's name and roles, and jobs they create or cancel are logged with their name, the same as for password users.

### Several `encore-web` replicas

Sessions are kept in the memory of the `encore-web` instance that created them. That includes a provider sign-in in progress, so the provider's redirect back must reach the same instance. With more than one replica behind a load balancer, turn on session affinity (sticky sessions) for the UI, or a request that reaches another replica will ask the person to sign in again. Examples:

- Kubernetes ingress-nginx: `nginx.ingress.kubernetes.io/affinity: cookie`
- A Kubernetes `Service`: `sessionAffinity: ClientIP`

The idle timeout is Spring Boot's `server.servlet.session.timeout` (default `30m`).

## Settings

| Property                     | Default | Description                                                                        |
| ---------------------------- | ------- | ---------------------------------------------------------------------------------- |
| `encore-settings.ui.enabled` | `true`  | Serve the UI. When `false`, nothing under `/ui/` is served and `/` stays unmapped. |
| `encore-settings.ui.password-sign-in` | `true` | Offer password sign-in in the UI for `encore-settings.security.users`. |

`encore-worker` has no web server and is not affected.

## Security headers

Every UI response carries a strict `Content-Security-Policy`: scripts, styles and API calls may come only from Encore itself, no other site may frame the UI, and there is no inline script. The UI builds every page with DOM calls and never inserts text from the API as HTML.
