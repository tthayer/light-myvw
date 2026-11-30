# Authentication notes

## Flow implemented

The client follows the US myVW Android app flow:

1. `GET https://b-h-s.spr.us00.p.con-veh.net/oidc/v1/authorize`
   with PKCE (`S256`), client id `..._MYVW_ANDROID`, redirect `kombi:///login`.
2. Scrape the identity form at `identity.na.vwgroup.io`, submit email, then
   password. The password page has two known shapes: a normal
   `/login/authenticate` form, or a JavaScript bootstrap containing
   `csrf_token`, `relayState`, `hmac`, `email`, and `postAction`.
3. Follow redirects manually until `kombi:///login?...&code=...`.
4. Exchange the code at `/oidc/v1/token`.
5. `GET /account/v1/garage` for `userId`, `vwId`, vehicles, `tspProvider`, and
   `tspAccountNum`.
6. Mint a per-vehicle token: `/ss/v1/user/{userId}/challenge`, SHA-512 of
   `challenge + "." + S-PIN`, then `POST .../vehicle/{id}/session`.
7. Read `/rvs/v1/vehicle/{id}` and, for EVs,
   `/ev/v1/user/{userId}/vehicle/{id}/summary?tempUnit=f`.
8. Commands use the legacy `/mps/v1/vehicles/{account}/...` routes, with the
   EV `/ev/v1/.../pretripclimate/start|stop` route tried first for climate.

Reference implementations: `python-vw-carnet` 0.5.3 (US myVW, 2026) and
`thomasesmith/vw-car-net-api` (command routes). Both are unofficial.

## Why live sign-in often fails

Since roughly July 2026, users of independent clients report that everything up
to and including the authorization code works, then:

```
POST /oidc/v1/token -> HTTP 401
{"error":{"errorCode":"INVALID_REQUEST",
 "origin":"CarnetSPAuthorizationServer"}}
```

See `its-me-prash/vwgroup-connect-ha` issues #659 and #1165. The same accounts
still work in the official app. VW appears to require Play Integrity /
app-attestation on the token exchange, which cannot be produced by an
unmodified third-party client on a device without Play Services.

This tool does not attempt to forge attestation. It maps that response to
`VwApi.Kind.AuthBlocked` and shows a factual message.

## If VW changes the gate

Only `VwApi` should need changes. Keep `VwRepository` and the UI. If you use a
compatible backend/relay, replace `signIn`, `loadGarage`, `loadSnapshot`, and
`execute` with calls to it and keep the same models.

## Secrets

`SecureStore` uses a Keystore AES-256-GCM key. DataStore holds only
`iv || ciphertext` in Base64. Password and S-PIN are retained so a refresh-token
expiry can trigger a full login without retyping. Signing out removes both the
credential and session records.
