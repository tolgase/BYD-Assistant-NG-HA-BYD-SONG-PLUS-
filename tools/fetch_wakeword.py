#!/usr/bin/env python3
"""Song PLUS edition: fetches the wake word's engine and model and puts them where the build expects them.

The results are committed, so a normal build needs nothing from the network; this script is how they were made and how
to make them again (for a newer engine, change the versions and the checksums below).

  engine  sherpa-onnx (Apache-2.0)            -> app/libs/sherpa-onnx-<version>-arm64.aar
          the release AAR cut down to what the car needs: the Kotlin classes, and for arm64-v8a only the JNI library
          and the ONNX Runtime it loads (the C and C++ API libraries are not used from Kotlin)
  model   sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01 (Apache-2.0)
                                               -> app/src/main/assets/wakeword/{encoder,decoder,joiner}.int8.onnx, tokens.txt
          and pieces.tsv: the model's word pieces with their scores, read out of its SentencePiece file (bpe.model),
          which is what WakeTokenizer needs to cut a typed word the way the model was trained to hear it

Only the Python standard library is used. Every download is checked against a pinned SHA-256 before anything is written.
"""
import hashlib, io, os, struct, sys, tarfile, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENGINE_VERSION = "2.0.2"
ENGINE_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v%s/sherpa-onnx-%s.aar" % (ENGINE_VERSION, ENGINE_VERSION)
ENGINE_SHA256 = "6420cfb86c2ef8462dadd77b2202b7430487bdfb2bc715e9ce2864871209a80e"
MODEL_NAME = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
MODEL_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/%s.tar.bz2" % MODEL_NAME
MODEL_SHA256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a"
STEM = "-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
KEEP_FROM_AAR = ("AndroidManifest.xml", "classes.jar", "R.txt", "proguard.txt",
                 "jni/arm64-v8a/libsherpa-onnx-jni.so", "jni/arm64-v8a/libonnxruntime.so")


def fetch(url, sha256):
    print("fetching", url)
    data = urllib.request.urlopen(url, timeout=120).read()
    got = hashlib.sha256(data).hexdigest()
    if got != sha256:
        sys.exit("checksum mismatch for %s:\n  expected %s\n  got      %s" % (url, sha256, got))
    return data


def varint(buf, pos):
    value, shift = 0, 0
    while True:
        byte = buf[pos]
        pos += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, pos
        shift += 7


def fields(buf):
    """The (number, wire type, value) triples of one protobuf message."""
    pos = 0
    while pos < len(buf):
        key, pos = varint(buf, pos)
        number, wire = key >> 3, key & 7
        if wire == 0:
            value, pos = varint(buf, pos)
        elif wire == 1:
            value, pos = buf[pos:pos + 8], pos + 8
        elif wire == 2:
            size, pos = varint(buf, pos)
            value, pos = buf[pos:pos + size], pos + size
        elif wire == 5:
            value, pos = buf[pos:pos + 4], pos + 4
        else:
            raise ValueError("unsupported wire type %d" % wire)
        yield number, wire, value


def pieces_of(sentencepiece_model):
    """(piece, score) in id order: field 1 of ModelProto is the repeated SentencePiece {1: piece, 2: score}."""
    out = []
    for number, wire, value in fields(sentencepiece_model):
        if number != 1 or wire != 2:
            continue
        piece, score = "", 0.0
        for n, w, v in fields(value):
            if n == 1 and w == 2:
                piece = v.decode("utf-8")
            elif n == 2 and w == 5:
                score = struct.unpack("<f", v)[0]
        out.append((piece, score))
    return out


def main():
    libs = os.path.join(ROOT, "app", "libs")
    assets = os.path.join(ROOT, "app", "src", "main", "assets", "wakeword")
    os.makedirs(libs, exist_ok=True)
    os.makedirs(assets, exist_ok=True)

    aar = zipfile.ZipFile(io.BytesIO(fetch(ENGINE_URL, ENGINE_SHA256)))
    target = os.path.join(libs, "sherpa-onnx-%s-arm64.aar" % ENGINE_VERSION)
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        for name in KEEP_FROM_AAR:
            # A fixed date, so the file does not change with the day it was made.
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            out.writestr(info, aar.read(name))
    print("wrote", target, os.path.getsize(target), "bytes")

    tar = tarfile.open(fileobj=io.BytesIO(fetch(MODEL_URL, MODEL_SHA256)), mode="r:bz2")
    read = lambda name: tar.extractfile("%s/%s" % (MODEL_NAME, name)).read()
    for part in ("encoder", "decoder", "joiner"):
        with open(os.path.join(assets, part + ".int8.onnx"), "wb") as f:
            f.write(read(part + STEM))
    tokens = read("tokens.txt")
    with open(os.path.join(assets, "tokens.txt"), "wb") as f:
        f.write(tokens)
    pieces = pieces_of(read("bpe.model"))
    listed = [line.rsplit(" ", 1)[0] for line in tokens.decode("utf-8").splitlines() if line.strip()]
    if [p for p, _ in pieces] != listed:
        sys.exit("the SentencePiece model and tokens.txt do not list the same pieces in the same order")
    with open(os.path.join(assets, "pieces.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for piece, score in pieces:
            f.write("%s\t%.6f\n" % (piece, score))
    for name in sorted(os.listdir(assets)):
        print("wrote", os.path.join(assets, name), os.path.getsize(os.path.join(assets, name)), "bytes")


if __name__ == "__main__":
    main()
