# Maintenance

This plugin is maintained on a two-week cycle. Each cycle keeps it current with Kiosk Satellite and makes small improvements. The plugin's purpose doesn't change. A bigger feature is proposed in an issue first, never added during a cycle.

## What a cycle covers

- **Required:** the vendored plugin SDK and tools are refreshed from [kiosk-satellite-plugins](https://github.com/jxlarrea/kiosk-satellite-plugins). The cycle follows any new manifest or API rules and updates wording that no longer matches Kiosk Satellite.
- **Adopt:** a new Kiosk Satellite API is used when it directly serves what the plugin already does.
- **Minor:** small fixes and polish, including bugs reported in issues.

If nothing changed upstream and there's nothing to fix, there's no release.

## How a change is made

1. **Plan:** what changed upstream, what changes here, and how it's tested.
2. **Review:** two independent AI reviewers check the plan adversarially. It's revised until both agree it's ready.
3. **Code:** the smallest complete change, with tests. New logic is mutation-checked, so a test fails when the logic breaks.
4. **Review:** the same two reviewers check the code until both agree it's ready.
5. **Release:** only after the maintainer approves. The tag is built by GitHub Actions, and the release has to pass the Community Plugins check.

## Rules every release follows

- **Versions:** a patch version for an SDK refresh, fixes or wording; a minor version for a newly adopted API or a new setting. `minAppVersion` stays the same where possible, so a new feature falls back on older Kiosk Satellite releases instead of blocking the update.
- **Settings:** every setting description fits in 400 characters, which Kiosk Satellite requires and `tools/test.py` checks. Select options are never renamed, because older Kiosk Satellite releases refuse that update.
- **Permissions:** every capability the plugin asks for is listed in the manifest and explained under Data and privacy in the README.
- **Tests:** `tools/test.py` passes on Python 3.12, the version CI uses, and the plugin builds for Android platform 35.
