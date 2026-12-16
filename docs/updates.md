# Updating qenlo-memory

## Desktop

If `qenlo-memory --version` is unavailable or predates 0.6.0, rerun the [desktop installer](https://a3ro-dev.github.io/qenlo-memory/#install) once per machine and restart your agents. The installer tracks `main`. The updater follows published stable releases.

| Command | Effect |
| --- | --- |
| `qenlo-memory update --check --json` | Read the stable release metadata from GitHub. No writes, package download or daemon startup. |
| `qenlo-memory update --enable` | Check now and download verified wheels daily while the local daemon runs. |
| `qenlo-memory update --disable` | Stop scheduled downloads. Already downloaded files remain in the update cache. |
| `qenlo-memory update` | Download the newest stable wheel if it is newer than the installed version. |
| `qenlo-memory update --apply` | Recheck the release and wheel, then update the desktop uv tool. Windows prints the PowerShell commands to run after the executable exits. |

Close active MCP clients before applying. On macOS and Linux run `qenlo-memory install` afterwards to refresh agent instructions. Restart your agents. Use your own package manager for other installation types. For hosted deployments, rebuild and redeploy the server image.

Background downloads default to off. Checks request a fixed public GitHub URL. No memories, queries, usernames or project names are included. GitHub sees the network request. The CLI checks SHA-256 against the release manifest. This trusts the repository and GitHub over HTTPS. The checksum detects corruption and does not authenticate the publisher independently. Installation requires an explicit action. Git pushes, drafts and prereleases do not trigger installs.

## Android

Install the signed `qenlo-memory.apk` from [Releases](https://github.com/a3ro-dev/qenlo-memory/releases) once a signed build is available. Open **Profile → Add to Obtainium** to subscribe in [Obtainium](https://obtainium.imranr.dev/). Review and save the source. You can also enter `https://github.com/a3ro-dev/qenlo-memory` in Obtainium directly. It handles polling and notifications. Android may ask you to approve installation. For manual updates choose **Profile → View releases**.

Android accepts an in-place upgrade only for the same application ID and compatible signing key. CI debug builds are for testing. If you have a debug build, keep it installed until you have saved any important memories elsewhere. Uninstalling erases the local store. The app has no automatic backup or migration from a different signer.

## Preparing a stable release

1. Use the existing Android release keystore if an installed production build exists. For a first release, create a dedicated Android signing key and keep a secure offline backup. Follow [Android's signing guide](https://developer.android.com/studio/publish/app-signing). Losing the key prevents compatible updates.
2. In the GitHub `release` environment, restrict deployments to `main`. Configure secrets `ANDROID_KEYSTORE_BASE64` (base64 of the keystore), `ANDROID_KEY_ALIAS`, `ANDROID_STORE_PASSWORD` and `ANDROID_KEY_PASSWORD`. Set the environment variable `ANDROID_CERT_SHA256` to the signing certificate's lowercase SHA-256 hex digest without colons. Verify it independently against the original certificate.
3. Increase the stable version in the Python package, project metadata, Android build and website. Refresh the lockfile. Android encodes major × 1,000,000 + minor × 1,000 + patch. Keep each minor and patch below 1,000. Never reuse a published version.
4. Once CI passes on main, run **Actions → Prepare OTA release**. The build job has no signing secrets. The signing job verifies the certificate and APK permissions, then prepares a draft containing the APK, wheel, `ota.json` and `SHA256SUMS`.
5. Review the draft, test an upgrade from the previous signed APK and verify the wheel in a disposable uv tool directory. Publish as the latest stable release to distribute it. If a release is faulty, withdraw it and publish a higher fixed version. Both platforms reject automatic downgrades.
