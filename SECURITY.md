# Security policy

## Reporting a vulnerability

Please report security issues privately through GitHub's private vulnerability
reporting on the repository's Security tab ("Report a vulnerability"). Do not
open a public issue for anything sensitive.

Non-sensitive bugs and hardening suggestions can be filed in the public issue
tracker.

## Supported versions

Security fixes are made against the latest released version. Older releases
are not maintained.

## Scope

VidClipper requests no Android permissions, makes no network connections and
does not collect or transmit data. Relevant areas are file handling of opened
and saved URIs (including FileProvider sharing) and the Media3/Transformer
export path.
