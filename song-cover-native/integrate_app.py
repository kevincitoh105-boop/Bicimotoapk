#!/usr/bin/env python3
"""Integrate the local song-cover UI and native engines into Voice Studio Android."""
from pathlib import Path
import os
import re
import shutil

ROOT = Path.cwd()
UPSTREAM = ROOT / "upstream"
MAIN = UPSTREAM / "android/app/src/main"
JAVA = MAIN / "java/com/voicestudio/phone"
LIBS = MAIN / "jniLibs/arm64-v8a"
ASSETS = MAIN / "assets/third_party"
NATIVE = ROOT / "native-libs"

def require(path: Path) -> None:
    if not path.is_file():
        raise SystemExit(f"Required input file is missing: {path}")

def main() -> None:
    require(UPSTREAM / "LICENSE")
    require(NATIVE / "seedvc/libaudiocpp.so")
    require(NATIVE / "seedvc/libsongvc.so")
    require(NATIVE / "seedvc/libc++_shared.so")
    require(NATIVE / "seedvc/AUDIOCPP_LICENSE.txt")
    require(NATIVE / "demucs/libsdengine_jni.so")
    require(NATIVE / "demucs/libc++_shared.so")
    require(NATIVE / "demucs/DEMUCS_ANDROID_LICENSE.txt")

    JAVA.mkdir(parents=True, exist_ok=True)
    LIBS.mkdir(parents=True, exist_ok=True)
    ASSETS.mkdir(parents=True, exist_ok=True)

    for name in ("SongCoverActivity.kt", "SongCoverEngine.kt", "NativeDemucs.kt"):
        shutil.copy2(ROOT / "song-cover-native" / name, JAVA / name)

    for src, dest in (
        (NATIVE / "seedvc/libaudiocpp.so", LIBS / "libaudiocpp.so"),
        (NATIVE / "seedvc/libsongvc.so", LIBS / "libsongvc.so"),
        (NATIVE / "seedvc/libc++_shared.so", LIBS / "libc++_shared.so"),
        (NATIVE / "demucs/libsdengine_jni.so", LIBS / "libsdengine_jni.so"),
    ):
        shutil.copy2(src, dest)

    if (NATIVE / "seedvc/libc++_shared.so").read_bytes() != (NATIVE / "demucs/libc++_shared.so").read_bytes():
        raise SystemExit("Seed-VC and Demucs were built with different C++ runtimes.")

    shutil.copy2(UPSTREAM / "LICENSE", ASSETS / "VOICE_STUDIO_LICENSE.txt")
    shutil.copy2(NATIVE / "seedvc/AUDIOCPP_LICENSE.txt", ASSETS / "AUDIOCPP_LICENSE.txt")
    shutil.copy2(NATIVE / "demucs/DEMUCS_ANDROID_LICENSE.txt", ASSETS / "DEMUCS_ANDROID_LICENSE.txt")
    shutil.copy2(ROOT / "song-cover-native/THIRD_PARTY_NOTICES.txt", ASSETS / "THIRD_PARTY_NOTICES.txt")

    manifest = MAIN / "AndroidManifest.xml"
    manifest_text = manifest.read_text(encoding="utf-8")
    activity = '        <activity android:name=".SongCoverActivity" android:exported="false" />'
    if 'android:name=".SongCoverActivity"' not in manifest_text:
        if "</application>" not in manifest_text:
            raise SystemExit("AndroidManifest.xml has no application closing tag.")
        manifest_text = manifest_text.replace("</application>", activity + "\n    </application>", 1)
    manifest.write_text(manifest_text, encoding="utf-8")

    layout = MAIN / "res/layout/activity_main.xml"
    xml = layout.read_text(encoding="utf-8")
    if "tab_song_cover" not in xml:
        tab_pattern = re.compile(
            r'            <TextView\s+android:id="@\+id/tab_live"[\s\S]*?android:textStyle="bold"\s*/>'
        )
        match = tab_pattern.search(xml)
        if not match:
            raise SystemExit("Could not locate the live-conversion tab in activity_main.xml.")
        tab = """            <TextView
                android:id="@+id/tab_song_cover"
                android:layout_width="0dp"
                android:layout_height="match_parent"
                android:layout_weight="1"
                android:background="@drawable/tab"
                android:gravity="center"
                android:text="Mi voz"
                android:textColor="@color/tab_text"
                android:textSize="14sp"
                android:textStyle="bold" />"""
        xml = xml[:match.end()] + "\n" + tab + xml[match.end():]
    layout.write_text(xml, encoding="utf-8")

    main_activity = MAIN / "java/com/voicestudio/phone/MainActivity.kt"
    source = main_activity.read_text(encoding="utf-8")
    anchor = "        f<View>(R.id.tab_live).setOnClickListener { showPage(LIVE) }"
    listener = anchor + "\n        f<View>(R.id.tab_song_cover).setOnClickListener { startActivity(Intent(this@MainActivity, SongCoverActivity::class.java)) }"
    if "R.id.tab_song_cover" not in source:
        if anchor not in source:
            raise SystemExit("Could not locate the live-tab click listener in MainActivity.kt.")
        source = source.replace(anchor, listener, 1)
    main_activity.write_text(source, encoding="utf-8")

    gradle = UPSTREAM / "android/app/build.gradle.kts"
    build = gradle.read_text(encoding="utf-8")
    build = build.replace(
        'applicationId = "com.voicestudio.phone"',
        'applicationId = "com.kevincitoh.songcover"',
        1
    )

    run_number = os.environ.get("GITHUB_RUN_NUMBER", "1")
    build, version_code_count = re.subn(
        r"(?m)^(\s*)versionCode\s*=\s*\d+\s*$",
        lambda m: m.group(1) + "versionCode = " + run_number,
        build,
        count=1,
    )
    if version_code_count != 1:
        raise SystemExit("Could not set an increasing Android versionCode.")

    build, version_name_count = re.subn(
        r'(?m)^(\s*)versionName\s*=\s*"[^"]+"\s*$',
        lambda m: m.group(1) + 'versionName = "1.0.' + run_number + '"',
        build,
        count=1,
    )
    if version_name_count != 1:
        raise SystemExit("Could not set Android versionName.")

    signing_block = """    signingConfigs {
        getByName("debug") {
            storeFile = file(System.getenv("HOME") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
"""
    if "storeFile = file(System.getenv("HOME") + \"/.android/debug.keystore\")" not in build:
        if "android {" not in build:
            raise SystemExit("Could not locate the Android Gradle configuration block.")
        build = build.replace("android {", "android {\n" + signing_block, 1)

    gradle.write_text(build, encoding="utf-8")
    print("Song-cover Android integration completed.")
    print("Application ID: com.kevincitoh.songcover")
    print("Version code:", run_number)
    print("Native libraries:", ", ".join(p.name for p in LIBS.glob("*.so")))

if __name__ == "__main__":
    main()
