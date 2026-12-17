# Carry

Move contacts to another phone together with their custom ringtones.

- Export: pick contacts, get one `Contacts.zip` in Downloads (plain `contacts.vcf`, `ringtones.map`, `ringtones/` audio).
- Import: choose the zip; each contact is saved, its ringtone linked, then read back.
- Verify: shows name / number / ringtone checks per contact. No valid number = skipped.
- Offline (no INTERNET permission), no Google services, installed only from GitHub Releases.

Build: pushing a `v*` tag runs the workflow (tests, signed APK, release).
