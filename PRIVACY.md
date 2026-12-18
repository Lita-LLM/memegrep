# MemeGrep privacy

Updated 17 December 2026 for 0.4 beta 3. Contact the project at [lita.lightweightaitools@atomicmail.io](mailto:lita.lightweightaitools@atomicmail.io).

## On your device

MemeGrep reads the photos and videos you allow, including explicitly selected folders and their subfolders. The background indexer records media references, filenames, change times, recognized text, embeddings and optional descriptions in the app sandbox. Search results and thumbnails can appear on screen. The app uses local settings and model files. It has no analytics or advertising SDK. The app requests exclusion of its data from Android backup and device transfer.

Search history, enabled by default, stores up to 60 text queries and their cached vectors. This includes searches in the picker and text received through Android. Open the clock in Search to delete one or all entries. Disabling history stops new entries. Clear existing entries separately. A picture shared for similarity search is processed locally. It is not added to history or automatically imported into the index. If the same photo is already in a permitted gallery, normal background indexing still applies.

“Move to recent” changes the original file’s modification time on supported devices. This can affect sync and backups. It leaves the media content and capture date alone. Restore the original time in the viewer before closing it. Android may require a separate confirmation.

## What can leave the device

- Checking a public model repository or downloading a model contacts Hugging Face and its file hosts. They receive the requested model URL and normal connection information such as the IP address. These requests contain no media or search terms. Installed custom models store the repository ID, revision and model profile locally. Remove a custom model in Models to delete its files and private vectors. ZIP import works offline with a local file.
- The optional home server receives reduced frames from accessible items over Wi-Fi, including permitted hidden folders. The client uses TLS with a pinned certificate and a pairing key. The supplied server processes frames in memory. Its terminal shows pairing information and processing counts. Keep terminal output and pairing files private.
- Optional descriptions send images to a compatible local service on the phone or the home server. Only use engines you trust. A separate engine can keep or forward input under its own policy.
- Clipboard, sharing and picker actions give other apps the text or access to the files you choose. Shared originals can contain metadata. The Android picker returns only selected content URIs with temporary read permission.
- Feedback is voluntary. The preview includes the topic, app version, build variant, your message and optionally Android and chip details. Email opens a draft. The GitHub action copies the preview and opens the configured repository’s issue form without your message in the URL. You decide whether to paste and submit. Issues in a public repository are public. The email provider and GitHub handle submissions under their own policies. Avoid including keys, screenshots or private data.

## Controls

Pause indexing in Index, disable remote processing and history in Settings, and revoke permissions in Android. A successful rescan removes inaccessible and excluded entries from the active index. Revoking all access pauses indexing and does not erase the existing database. Clearing app storage or uninstalling removes local settings, the index, history and downloaded models. It does not undo file timestamps or delete copies, clipboard content, messages or reports already sent elsewhere. Contact the project about feedback you sent, or edit your GitHub issue directly.
