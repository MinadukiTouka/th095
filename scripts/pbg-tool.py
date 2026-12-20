#!/usr/bin/env python3
"""TH095 (THA1/PBG) archive reader.

Used to compare the Japanese/Chinese/English th095*.dat archives and emit
per-language overlay trees containing only the differing decompressed files.
"""
import os
import struct
import sys
import zipfile

PROFILES = [
    (0x1B, 0x37, 0x0040, 0x2800),
    (0x51, 0xE9, 0x0040, 0x3000),
    (0xC1, 0x51, 0x0080, 0x3200),
    (0x03, 0x19, 0x0400, 0x7800),
    (0xAB, 0xCD, 0x0200, 0x2800),
    (0x12, 0x34, 0x0080, 0x3200),
    (0x35, 0x97, 0x0080, 0x2800),
    (0x99, 0x37, 0x0400, 0x2000),
]


def crypt(data, size, xor_value, xor_step, chunk_size, max_bytes):
    if size <= 0:
        return bytes(data[:0])
    raw = bytearray(data)
    total = size
    remainder = total % chunk_size
    unencrypted = remainder if remainder < chunk_size // 4 else 0
    unencrypted += total & 1
    total -= unencrypted
    temporary = bytes(raw[:min(size, max_bytes)])
    in_cursor = 0
    out_cursor = 0
    while total > 0 and max_bytes > 0:
        chunk = min(chunk_size, total)
        # Replicate the two in-place passes exactly.
        for idx in range((chunk + 1) // 2):
            raw[out_cursor + chunk - 1 - 2 * idx] = temporary[in_cursor] ^ xor_value
            in_cursor += 1
            xor_value = (xor_value + xor_step) & 0xFF
        for idx in range(chunk // 2):
            raw[out_cursor + chunk - 2 - 2 * idx] = temporary[in_cursor] ^ xor_value
            in_cursor += 1
            xor_value = (xor_value + xor_step) & 0xFF
        total -= chunk
        out_cursor += chunk
        max_bytes -= chunk
    return bytes(raw[:size])


def lzss(data, out_size):
    dictionary = bytearray(8192)
    out = bytearray()
    in_pos = 0
    bit_mask = 0x80
    current = 0
    head = 1

    def fetch():
        nonlocal current, in_pos
        if bit_mask == 0x80:
            if in_pos < len(data):
                current = data[in_pos]
                in_pos += 1
            else:
                current = 0
        value = current & bit_mask

    def advance():
        nonlocal bit_mask
        bit_mask >>= 1
        if bit_mask == 0:
            bit_mask = 0x80

    def unpack(count):
        nonlocal current
        value = 0
        mask = 1 << (count - 1)
        while mask != 0:
            fetch()
            if current & bit_mask:
                value |= mask
            mask >>= 1
            advance()
        return value

    while len(out) < out_size:
        fetch()
        is_literal = current & bit_mask
        advance()
        if is_literal:
            byte = unpack(8)
            out.append(byte)
            dictionary[head] = byte
            head = (head + 1) & 8191
        else:
            offset = unpack(13)
            if offset == 0:
                break
            length = unpack(4) + 2
            for i in range(length + 1):
                byte = dictionary[(offset + i) & 8191]
                out.append(byte)
                dictionary[head] = byte
                head = (head + 1) & 8191
                if len(out) >= out_size:
                    break
    return bytes(out[:out_size])


class Archive:
    def __init__(self, path):
        self.path = path
        raw = open(path, "rb").read()
        header = crypt(raw[:16], 16, 0x1B, 0x37, 16, 16)
        magic, decompressed_size, compressed_size, encoded_count = struct.unpack("<IIII", header)
        if magic != 0x31414854:
            raise ValueError("%s: bad THA1 magic 0x%08x" % (path, magic))
        self.count = encoded_count - 135792468
        decompressed_size -= 123456789
        compressed_size -= 987654321
        table_offset = len(raw) - compressed_size
        table_enc = raw[table_offset:]
        table_enc = crypt(table_enc, len(table_enc), 0x3E, 0x9B, 0x80, len(table_enc))
        table = lzss(table_enc, decompressed_size)
        self.entries = []
        pos = 0
        for _ in range(self.count):
            end = table.index(b"\0", pos)
            name = table[pos:end].decode("ascii", "replace")
            name_size = end - pos + 1
            pos = pos + ((name_size + 3) // 4) * 4
            offset, size, meta = struct.unpack_from("<III", table, pos)
            pos += 12
            self.entries.append([name, offset, size, meta])
        self.entries.append(["", table_offset, 0, 0])
        self.raw = raw
        self.base_table_offset = table_offset

    def read(self, index):
        name, offset, size, _meta = self.entries[index]
        end = self.entries[index + 1][1]
        compressed_size = end - offset
        chunk = self.raw[offset:end]
        # Entries are decrypted even when compressed_size == size; the
        # uncompressed path is still XOR-obfuscated (mission.msg, jpg, wav...).
        checksum = sum(name.encode("ascii")) & 0xFF
        xor_value, xor_step, block, maximum = PROFILES[checksum % 8]
        chunk = crypt(chunk, compressed_size, xor_value, xor_step, block, min(maximum, compressed_size))
        if compressed_size == size:
            return chunk
        return lzss(chunk, size)

    def extract(self, directory):
        for i, (name, _offset, size, _meta) in enumerate(self.entries[:-1]):
            data = self.read(i)
            target = os.path.join(directory, name)
            os.makedirs(os.path.dirname(target) or ".", exist_ok=True)
            with open(target, "wb") as fh:
                fh.write(data)
        return self.entries[:-1]


def main():
    if len(sys.argv) < 3:
        print("usage: pbg-tool.py <dat> <extract-dir>")
        return 2
    archive = Archive(sys.argv[1])
    entries = archive.extract(sys.argv[2])
    print("%s: %d entries, table 0x%x" % (sys.argv[1], len(entries), archive.base_table_offset))
    return 0


if __name__ == "__main__":
    sys.exit(main())
