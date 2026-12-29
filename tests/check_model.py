"""Fail the build on missing, duplicated or corrupt offline assets."""
import hashlib
import sys
import zipfile

MODEL = 'assets/u2netp.onnx'
SHA256 = '309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8'
with zipfile.ZipFile(sys.argv[1]) as apk:
    for name in (MODEL, 'assets/sample.jpg', 'assets/ORT_LICENSE.txt', 'assets/U2Net-LICENSE.txt',
                 'lib/arm64-v8a/libonnxruntime.so', 'lib/arm64-v8a/libonnxruntime4j_jni.so'):
        if apk.namelist().count(name) != 1 or not apk.getinfo(name).file_size:
            sys.exit('Missing, duplicate or empty APK entry: ' + name)
    if hashlib.sha256(apk.read(MODEL)).hexdigest() != SHA256:
        sys.exit('Wrong bundled U2NetP SHA-256')
    print('PASS bundled offline model', SHA256)
