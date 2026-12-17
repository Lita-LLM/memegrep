# Android integrations

MemeGrep is a local gallery picker. No server is needed for these actions. The public application ID is `io.github.lita_llm.memegrep`. Substitute `dev.memegrep.lab` for testing against Lab.

| Android action | Result |
|---|---|
| `ACTION_GET_CONTENT`, `ACTION_PICK` | Interactive picker. Restrict with an image or video MIME type and optionally `EXTRA_MIME_TYPES`. |
| `EXTRA_ALLOW_MULTIPLE=true` | Tap to mark items, hold to preview, keep searching, then confirm the selection. |
| `ACTION_SEND` with one image or video | Find similar media locally using indexed CLIP or SigLIP features. Video uses a representative frame near the middle. |
| `ACTION_SEND` with plain text, `ACTION_PROCESS_TEXT` | Open search with the shared text. This does not edit the source text. |
| Launcher shortcuts | Open Search with focus, Select files or Recent searches. Availability depends on the launcher. |

From MemeGrep, tap the checklist in Search to collect items from different searches. Tap a thumbnail in the selection strip to remove it. Share uses `ACTION_SEND` or `ACTION_SEND_MULTIPLE`. Recipients decide how to handle groups and mixed types. An app with its own fixed gallery may never ask Android for another picker.

## Example for a caller such as a messenger

Register a result launcher in the caller. Keep the MIME type as narrow as possible. The optional query is limited to 320 characters. Searches follow the user's history setting. A plugin should avoid putting sensitive chat text into a query without asking.

```kotlin
val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
    val intent = result.data ?: return@registerForActivityResult
    val clip = intent.clipData
    val uris = if (clip == null) listOfNotNull(intent.data)
               else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    // Show these in the calling app's attachment preview.
    // Use ContentResolver while the temporary read grants are active.
}

val request = Intent(Intent.ACTION_GET_CONTENT).apply {
    setPackage("io.github.lita_llm.memegrep")
    addCategory(Intent.CATEGORY_OPENABLE)
    type = "image/*"
    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    putExtra("query", "sunset")
}
try {
    pick.launch(request)
} catch (missing: ActivityNotFoundException) {
    // Offer the system picker or explain that MemeGrep is not installed.
}
```

The caller receives a content URI in data for one item and ClipData for the selection. Avoid double counting when both are present. Files can move or permission can expire. Handle failures opening streams. The interface never enumerates the gallery for the caller and cannot send anything to a chat itself.

## Before release on a phone

1. Test image-only, video-only and mixed requests, including cancellation and a receiver that requests just one attachment.
2. Select photos from two queries, deselect one, rotate, then confirm. Check the receiving app can read exactly the confirmed items. Turn off search history and check a fresh query is absent.
3. Send a photo, a video and plain text to MemeGrep. Test highlighted text and long-press launcher shortcuts. Try again with no visual pack and with access revoked.
4. Try “Move to recent” on a disposable local file. Deny access, then allow it. Check the file hash is unchanged, the modification time changes and restoring works. Some galleries sort by capture or import time. Files outside MediaStore are excluded.
