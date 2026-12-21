#!/usr/bin/env python3
"""Builds the starling-android library module from a Starling checkout and its built APK.

  python3 scripts/embed_starling.py --src starling-src/packaging/android \
      --apk starling-apk --out starling-android/src/main

Copies Starling's Java sources and resources, adapts its manifest so it can be merged into the
Duotone app, and takes the native libraries and assets from the APK that Starling's own CI built.
Nothing is changed in the Starling sources themselves.
"""
import argparse
import glob
import os
import re
import shutil
import sys
import zipfile


def transform_manifest(text):
    # The module's namespace comes from build.gradle, and the app id from the host app.
    text = re.sub(r'\s+package="@APPLICATION_ID@"', '', text, count=1)
    text = text.replace('@APPLICATION_ID@', '${applicationId}')
    text = text.replace('@LABEL@', 'Starling')
    # Application-level attributes (label, icon, flags) belong to the host app.
    text = re.sub(r'<application\b[^>]*>', '<application>', text, count=1, flags=re.S)
    # Starling's launcher process must not collide with Duotone's own ":launcher" process.
    text = text.replace('android:process=":launcher"', 'android:process=":starling_launcher"')
    # Keep the activity-alias component name, but no second home-screen icon or shortcuts.
    text = re.sub(r'(<activity-alias\b[^>]*>).*?(</activity-alias>)', r'\1\2', text, flags=re.S)
    # A library manifest must not force a minimum SDK on the host app.
    text = re.sub(r'<uses-sdk\b[^>]*/>', '', text)
    return text


def copy_tree(src, dst):
    if os.path.isdir(dst):
        shutil.rmtree(dst)
    shutil.copytree(src, dst)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', required=True, help='Starling packaging/android folder')
    ap.add_argument('--apk', required=True, help='folder holding the built Starling APK')
    ap.add_argument('--out', required=True, help='starling-android/src/main')
    a = ap.parse_args()

    manifest = os.path.join(a.src, 'AndroidManifest.xml')
    if not os.path.isfile(manifest):
        sys.exit('missing ' + manifest)
    os.makedirs(a.out, exist_ok=True)
    with open(manifest, encoding='utf-8') as f:
        text = transform_manifest(f.read())
    with open(os.path.join(a.out, 'AndroidManifest.xml'), 'w', encoding='utf-8') as f:
        f.write(text)

    for name in ('java', 'res'):
        if os.path.isdir(os.path.join(a.src, name)):
            copy_tree(os.path.join(a.src, name), os.path.join(a.out, name))

    apks = sorted(glob.glob(os.path.join(a.apk, '**', '*.apk'), recursive=True))
    if not apks:
        sys.exit('no APK found in ' + a.apk)
    libs = assets = 0
    for sub in ('jniLibs', 'assets'):
        shutil.rmtree(os.path.join(a.out, sub), ignore_errors=True)
    with zipfile.ZipFile(apks[0]) as z:
        for info in z.infolist():
            n = info.filename
            if info.is_dir():
                continue
            if n.startswith('lib/') and n.endswith('.so'):
                target = os.path.join(a.out, 'jniLibs', n[len('lib/'):])
                libs += 1
            elif n.startswith('assets/'):
                target = os.path.join(a.out, n)
                assets += 1
            else:
                continue
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with z.open(info) as src, open(target, 'wb') as dst:
                shutil.copyfileobj(src, dst)
    print('starling-android: %d native libs, %d assets from %s' % (libs, assets, os.path.basename(apks[0])))


if __name__ == '__main__':
    main()
