# File Duplicate

A lightweight Android utility that collects selected files with repeated filenames into one ZIP archive. Every duplicate is written as a separate physical ZIP entry with the exact same name in the archive root; no suffixes or extra folders are added.

## Platform
- Minimum Android version: Android 11 (API 30)
- Kotlin, native Android views, and the Storage Access Framework
- Files are streamed in bounded memory buffers; their formats are not inspected

## Compatibility note
ZIP permits repeated entry names, but some archive browsers display only one of them or choose one occurrence when extracting. Use an archive tool that enumerates physical entries (for example, SLADE 3) when you need to inspect all duplicates.

## Build
Run `gradle :app:testDebugUnitTest :app:assembleDebug` with JDK 17 and Android SDK Platform 35.
