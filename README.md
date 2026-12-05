# Auto Mining AI

Android Kotlin starter project for screen capture, OCR-based mining UI analysis, floating START/STOP control, and AccessibilityService taps.

## Build

Run `gradle assembleDebug` with JDK 17 and Android SDK platform 35, or push to GitHub and run **Actions → Build Auto Mining AI APK**.

## Important first-version limitation

This version uses ML Kit OCR to find text candidates and read `MINED x OF y`. It does **not** yet contain a trained visual model for ore sprites. OCR text boxes are provisional tap candidates and may not correspond to the clickable ore itself. Test in a safe/non-critical round and stop immediately if it taps UI controls. A later calibration/model pass must use screenshots from the actual game to identify ore centers reliably.
