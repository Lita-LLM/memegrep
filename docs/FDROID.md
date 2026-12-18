# MemeGrep for F-Droid

The public Android package is `io.github.lita_llm.memegrep`. The packaging recipe is a draft for review. Its presence here does not mean F-Droid has accepted the application. The Lab package (`dev.memegrep.lab`) is independent, with its own private data, signature and index.

## Build from source

Use OpenJDK 17, Android SDK platform 36 and build tools 35.0.0. Configure `ANDROID_HOME` and add the SDK build tools directory to `PATH`. From the repository root run

```sh
./gradlew -Pfdroid :app:assembleRelease :app:testDebugUnitTest checks:test :app:lintRelease
python3 tools/check_fdroid.py
```

The output is `app/build/outputs/apk/release/app-release-unsigned.apk`. F-Droid uses the `fdroid` Gradle property and supplies its own build environment and signing process. The property selects the Lite asset set, standard ONNX Runtime from Maven Central, the public application ID and the model source disclosure. This path requires no model directory, developer credentials, signing keys or Qualcomm artifacts. Debug APKs are for local testing. Do not sign the production package with a debug key.

The standard runtime supports CPU and optional WebGPU or NNAPI, depending on the phone. The separate Snapdragon QNN variant and preloaded models are excluded. The package contains a list of model versions and checksums. Users explicitly choose each download or import a local ZIP. Search, OCR and indexing can work offline once the chosen models are installed. Network downloads bypass the F-Droid review process. The recipe conservatively discloses Hugging Face under NonFreeNet. Reviewers decide which flags apply. The optional home server is independently deployable and disabled by default.

The Android code is [GPL-3.0-or-later](../LICENSE). The separate companion in [server](../server/LICENSE) is AGPL-3.0-or-later. Check [third-party notices](../THIRD_PARTY.md) and [model licenses](MODELS.md) before redistributing any additional content. Application packages must be accompanied by corresponding source and the applicable notices. Keep the source tag and build instructions available.

## Prepare an upstream release

1. Verify the public repository, license, issue tracker and contact links from a signed-out session. Test the release candidate on real devices. For a new stable version, increase `versionCode`, adjust `versionName`, add matching changelogs under `fastlane/metadata/android`, and update the build recipe.
2. Choose the signing strategy before releasing an APK on another channel. Standard F-Droid builds are signed with the F-Droid key. A GitHub APK signed with another key cannot normally update that installation. For a shared signature, agree on [reproducible builds](https://f-droid.org/en/docs/Reproducible_Builds/) with F-Droid and keep the upstream release key under the developer’s control.
3. Add screenshots of the actual release using example media that may be distributed. Use `fastlane/metadata/android/en-US/images/phoneScreenshots/1.png` and consecutive numbers. Review the icon at release time. See [upstream metadata](https://f-droid.org/en/docs/All_About_Descriptions_Graphics_and_Screenshots/).
4. Tag the exact public source commit as `v<versionName>`. The [recipe](../distribution/fdroid/io.github.lita_llm.memegrep.yml) currently targets `v0.4.0-beta3`. Before submission make sure the tag exists on the public repository. Use the full public commit hash in the submitted recipe if requested. Never use a private repository commit hash.

## Request packaging

The [inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/) normally expects six months of active public development. Evidence of existing users can qualify a new project for an exception. Link to public issues, user reports or adoption information with permission. Avoid including personal media or private logs.

Follow the [packaging guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/). In a disposable checkout of [fdroiddata](https://gitlab.com/fdroid/fdroiddata), copy the recipe to the metadata directory. For example, with MemeGrep checked out beside fdroiddata, run

```sh
cp ../memegrep/distribution/fdroid/io.github.lita_llm.memegrep.yml metadata/
fdroid readmeta
fdroid lint -f io.github.lita_llm.memegrep
fdroid scanner -e io.github.lita_llm.memegrep
fdroid build --test io.github.lita_llm.memegrep
```

These commands need the public tag and F-Droid tools. Run the scanner on a disposable checkout. It removes wrapper files during preparation. Submit a merge request with the metadata and build results, or file a [request for packaging](https://gitlab.com/fdroid/rfp/-/issues) if you need a packager. Do not attach a private build, signing material or a developer’s personal gallery. The official repository is maintained independently and acceptance requires review.
