# Authentication notes

## What the official app does

Decompiled from myVW `2026.9.29-9674` (`com.vw.carnet.release`):

- There is no native username/password API. Login is a **WebView**:
  `AzsCallbackActivity` loads an OIDC authorize URL, enables JavaScript, and
  watches for a `kombi:///` URL.
- The authorize request is built in `LoginFragment.S()`:
  - `GET https://b-h-s.spr.us00.p.con-veh.net/oidc/v1/authorize`
  - `client_id=59992128-69a9-42c3-8621-7942041ba824_MYVW_ANDROID`
  - `scope=openid`, `response_type=code`, `prompt=login`
  - `redirect_uri=kombi:///login`
  - `state=<uuid>`
  - `code_challenge=<base64url(SHA-256(verifier))>`
  - `ui_locales=en-US`
  - no `code_challenge_method` (VW treats the challenge as S256)
- The verifier is two UUIDs concatenated with hyphens removed
  (`yun.d()`), so it is longer than the minimum PKCE length.
- On success, the WebView intercepts `kombi:///login?...&code=...` and hands
  the code to `AzsRequest`.
- The code exchange is
  `POST /oidc/v1/token` with form fields:
  `play_integrity_token`, `code`, `client_id`, `redirect_uri`,
  `code_verifier`, `grant_type=authorization_code`.
- Token refresh sends `play_integrity_token`, `refresh_token`, `client_id`,
  `code_verifier`, `grant_type=refresh_token`. The PKCE verifier is replayed,
  so it must be retained for the life of the refresh token.

## VW's current NA gate

VW's con-veh token endpoint began requiring a `play_integrity_token` field
around 2026-07-30. Maintained third-party NA clients report that it currently
checks **presence, not validity**, so they send the literal placeholder
`"unavailable"`. This client does the same. That is not a forged attestation.

If VW starts validating the value, the code exchange will return HTTP 401
`INVALID_REQUEST` from `CarnetSPAuthorizationServer`.

## Login form subtlety

The identity page is server-rendered but computes a fresh `hmac` in
JavaScript. The working flow is:

1. Parse the hidden fields from the **email** page: `_csrf`, `relayState`,
   `hmac` (and any other inputs).
2. POST the email with those fields.
3. On the password page, read the new `hmac` from the embedded
   `window._IDK` JSON.
4. POST to the email URL with `identifier` replaced by `authenticate`,
   sending the **original email-page fields** plus the new `hmac`, email and
   password. Do not blindly reuse the password page's form fields; that can
   produce a 200 error page instead of the OAuth redirect.
5. Follow redirects until `kombi:///login?code=...`.

This mirrors the decompiled app's WebView submission and the working
`vwgroup-connect-ha` + `python-vw-carnet` NA flows.

## Failure modes surfaced by this client

- HTTP 200 password page with `login.error.throttled`: VW rate limit.
- `email-otp` / `email-code` / `send-email-code`: emailed verification code.
- `two-factor` / `2fa`: TOTP or other second factor.
- `terms-and-conditions` / consent: the user must accept terms in the
  official app once.
- `register` with "set password": the email is not an existing myVW account.
- Missing code after redirects: the app reports the page title, host and HTTP
  status; it never logs or displays the password.

## Secrets

`SecureStore` uses a Keystore AES-256-GCM key. DataStore holds only
`iv || ciphertext` in Base64. Email, password, S-PIN, tokens and the PKCE
verifier are encrypted at rest. Signing out removes both records.

## References

- `python-vw-carnet` 0.5.3 (US myVW, 2026)
- `its-me-prash/vwgroup-connect-ha` (AGPL) NA OAuth/SPIN notes
- myVW `2026.9.29-9674` decompilation (`LoginFragment`,
  `AzsCallbackActivity`, `AzsRequest`, `AzsChallenge`, `yun.d()`)
