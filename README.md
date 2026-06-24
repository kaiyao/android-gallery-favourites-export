# Gallery Favourites Exporter

An Android app that exports the file paths of favourite media items (photos and videos) from the system gallery to a text file or CSV, and allows importing favourites back to the system gallery (assuming the favourited items exist at the same path). FYI: Mostly coded with Claude Code.

## Background

I use the favourites feature in the system gallery for my favourite pictures and videos, but also regularly archive older items to cloud storage. When items are deleted, they are also (sensibly) removed from favourites. Thus, I want to be able to record which items were favourites before archiving, in case I want to restore them back to my phone. Thus the reason for the existence of this app.

## Features

- Fetches favourite items from Android's MediaStore API (which is used by the system gallery)
- Exports file paths to a text file / CSV
- User-configurable export directory
- Supports Android 10 (API 29) and above
- Handles runtime permissions for media access

## Requirements

- Android Studio Hedgehog or later
- Minimum SDK: Android 10 (API 29)
- Target SDK: Android 14 (API 34)

## How to Use

1. Launch the app
2. Grant media access permissions when prompted
3. Tap "Select Export Directory" to choose where to save the export file
4. Tap "Export as Text" to generate the text file
5. The file will be named `favourites_YYYY-MM-DD_HH-mm-ss.txt`

## File Format

The exported text file contains:
- Header with generation timestamp and item count
- Numbered list of favourite items with:
  - Media type (IMAGE/VIDEO)
  - Display name
  - Full file path

## Permissions

- `READ_MEDIA_IMAGES` - Access favourite images (Android 13+)
- `READ_MEDIA_VIDEO` - Access favourite videos (Android 13+)
- `READ_EXTERNAL_STORAGE` - Access media (Android 10-12)

## Building

```bash
./gradlew assembleDebug
```

## Installing

```bash
./gradlew installDebug
```
