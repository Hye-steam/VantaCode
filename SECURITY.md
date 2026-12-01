# Security Policy

## Supported Versions

Only the latest release of each product is supported with security fixes:

| Product | Latest |
|---|---|
| VantaCode Desktop (Windows) | 1.5.4 |
| VantaCode Android | v5.9.15 |
| VantaGate Android | 2.19 |
| VantaGate Desktop (Windows) | v2.17.0 |

Older releases are not patched. Upgrade to the latest release first and
check whether the issue still reproduces.

## Reporting a Vulnerability

Do **not** open a public GitHub issue for a security vulnerability.

Report it privately, in either of these ways:

1. Open a GitHub issue and mark it as private / security-sensitive if that
   option is available, or
2. Bring it up in the QQ group **1094669183** and ask the maintainer
   (辉夜 / Hye-steam) for a private contact channel.

Include: the product and version, what you did, what you expected, what
happened, and logs or screenshots if they help. Do not include account
passwords, tokens, or other credentials in the report.

## What Happens Next

The maintainer will confirm the report, fix it in the affected product
branch, and publish a new release. Public disclosure follows the release,
not before it, so users are not left exposed while a fix is in progress.

## Scope Notes

- The desktop pet is an optional store plugin, off by default; plugin
  crashes (for example a Node.js plugin exiting silently) are a stability
  issue, not a security issue, unless they expose data outside the app.
- Root permission on Android is optional and off by default. Enabling it
  gives the agent uid 0; that is by design, and the risk is the user's
  own choice. Do not report "root can read other apps' data" as a
  vulnerability when the user explicitly enabled it.
