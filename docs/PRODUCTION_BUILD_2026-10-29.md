# TorX-One 0.1.2, build 16

The user requested a production release build after the 23 selected on-device tests passed. Version metadata now uses 0.1.2 and versionCode 16. No application source changed after those tests except the version metadata.

Signed APK: `release-artifacts/production-build16/torxone-v0.1.2-build16.apk`

Full release assembly and lint passed in 15m 41s. Release lint has {'Warning': 39} and zero errors. The actual APK passed trusted production signer, package/version/non-debuggable verification, ZIP alignment including 16 KiB native library ZIP alignment, and packaged Tor JNI reflection/native-member contract verification. Checksums, signing report, mapping and validation results are in the artifact folder.

The source batch previously passed 603 JVM tests and 23 isolated synthetic Android tests on the Realme. This final minified production APK has not been installed or runtime-tested. Live sharing between two updated peers remains unverified. The phone remains on build 15; GitHub publication and automatic distribution were not performed.

SHA-256: `db6ca4666f8eda5095ffc9f57217908798bd2471f0949df4aecae11dc59e4ce0`
