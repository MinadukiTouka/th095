#!/usr/bin/env python3
"""Extract the original TH095 executable icon and generate Android mipmaps.

The 1.02a th095.exe is a PE32 image; its RT_GROUP_ICON/RT_ICON resources are
parsed directly so no external pefile module is needed.
"""
import io
import os
import struct
import sys

from PIL import Image


def u16(data, off):
    return struct.unpack_from("<H", data, off)[0]


def u32(data, off):
    return struct.unpack_from("<I", data, off)[0]


class PeResources:
    def __init__(self, path):
        self.data = open(path, "rb").read()
        data = self.data
        if data[:2] != b"MZ":
            raise ValueError("not an MZ file")
        pe = u32(data, 0x3C)
        if data[pe:pe + 4] != b"PE\0\0":
            raise ValueError("not a PE file")
        coff = pe + 4
        self.sections = []
        num_sections = u16(data, coff + 2)
        opt_size = u16(data, coff + 16)
        opt = coff + 20
        magic = u16(data, opt)
        if magic == 0x10B:
            dirs = opt + 96
            count = u32(data, opt + 92)
        elif magic == 0x20B:
            dirs = opt + 112
            count = u32(data, opt + 108)
        else:
            raise ValueError("unknown optional header magic 0x%x" % magic)
        if count <= 2:
            raise ValueError("no resource data directory")
        self.res_rva = u32(data, dirs + 2 * 8)
        self.res_size = u32(data, dirs + 2 * 8 + 4)
        sec = opt + opt_size
        for _ in range(num_sections):
            name = data[sec:sec + 8].rstrip(b"\0").decode("ascii", "replace")
            vsize = u32(data, sec + 8)
            va = u32(data, sec + 12)
            raw_size = u32(data, sec + 16)
            raw = u32(data, sec + 20)
            self.sections.append((name, va, max(vsize, raw_size), raw))
            sec += 40
        self.resources = {}
        self._walk()

    def rva_to_offset(self, rva):
        for name, va, size, raw in self.sections:
            if va <= rva < va + size:
                return raw + (rva - va)
        raise ValueError("RVA 0x%x is outside every section" % rva)

    def _walk(self):
        base = self.rva_to_offset(self.res_rva)

        def entries(dir_off):
            n_named = u16(self.data, dir_off + 12)
            n_id = u16(self.data, dir_off + 14)
            out = []
            at = dir_off + 16
            for _ in range(n_named + n_id):
                name = u32(self.data, at)
                off = u32(self.data, at + 4)
                out.append((name, off))
                at += 8
            return out

        for type_name, type_off in entries(base):
            if type_name & 0x80000000:
                continue
            type_dir = base + (type_off & 0x7FFFFFFF)
            for name_id, name_off in entries(type_dir):
                if name_id & 0x80000000:
                    continue
                id_dir = base + (name_off & 0x7FFFFFFF)
                for _lang, lang_off in entries(id_dir):
                    if lang_off & 0x80000000:
                        continue
                    data_entry = base + lang_off
                    data_rva = u32(self.data, data_entry)
                    size = u32(self.data, data_entry + 4)
                    start = self.rva_to_offset(data_rva)
                    self.resources[(type_name, name_id)] = self.data[start:start + size]

    def icon_groups(self):
        return [v for (t, _i), v in self.resources.items() if t == 14]


def build_ico(group, icons):
    _reserved, _type, count = struct.unpack_from("<HHH", group, 0)
    if count <= 0:
        raise ValueError("empty icon group")
    payloads = []
    entries = []
    offset = 6 + 16 * count
    for i in range(count):
        width, height, colors, reserved, planes, bpp, size, icon_id = \
            struct.unpack_from("<BBBBHHIH", group, 6 + 14 * i)
        image = icons.get(icon_id)
        if image is None:
            continue
        payloads.append(image)
        entries.append(struct.pack("<BBBBHHII", width, height, colors, reserved,
                                   planes, bpp, len(image), offset))
        offset += len(image)
    if not payloads:
        raise ValueError("no icon payloads")
    header = struct.pack("<HHH", 0, 1, len(payloads))
    return header + b"".join(entries) + b"".join(payloads)


def main():
    if len(sys.argv) < 3:
        print("usage: extract-icon.py th095.exe out-dir")
        return 2
    exe, out_dir = sys.argv[1], sys.argv[2]
    pe = PeResources(exe)
    groups = pe.icon_groups()
    if not groups:
        raise SystemExit("no RT_GROUP_ICON resources")
    icons = {i: v for (t, i), v in pe.resources.items() if t == 3}
    # Use the group with the largest total payload.
    group = max(groups, key=lambda g: sum(
        struct.unpack_from("<I", g, 6 + 14 * i + 8)[0]
        for i in range(struct.unpack_from("<H", g, 4)[0])))
    ico = build_ico(group, icons)
    os.makedirs(out_dir, exist_ok=True)
    ico_path = os.path.join(out_dir, "th095.ico")
    with open(ico_path, "wb") as fh:
        fh.write(ico)
    image = Image.open(io.BytesIO(ico)).convert("RGBA")
    print("ico sizes:", image.info.get("sizes"), "selected:", image.size)
    image.save(os.path.join(out_dir, "th095-icon.png"))

    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    res_root = os.path.join(out_dir, "res")
    resample = getattr(Image, "Resampling", Image).NEAREST
    for name, size in densities.items():
        folder = os.path.join(res_root, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        scaled = image.resize((size, size), resample)
        scaled.save(os.path.join(folder, "ic_launcher.png"))
    print("wrote", ico_path, "and mipmaps under", res_root)
    return 0


if __name__ == "__main__":
    sys.exit(main())
