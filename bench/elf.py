"""What a native library for the APK must be: arm64, 16 KiB pages, only known system libraries, only JNI names visible.

python3 -I bench/elf.py LIBRARY JNI_PREFIX ALLOWED_LIBRARY...
"""
import struct
import sys


class Bad(Exception):
    pass


def need(condition, reason):
    if not condition:
        raise Bad(reason)


def inspect(data):
    """Machine, alignment of the loaded parts, needed libraries, names other code can call."""
    need(data[:6] == b"\x7fELF\x02\x01", "not a 64-bit little-endian ELF")
    machine = struct.unpack_from("<H", data, 18)[0]
    phoff, shoff = struct.unpack_from("<QQ", data, 32)
    phsize, phnum, shsize, shnum = struct.unpack_from("<HHHH", data, 54)
    loads = []
    for i in range(phnum):
        kind, _, offset, vaddr, _, _, _, align = struct.unpack_from("<IIQQQQQQ", data, phoff + i * phsize)
        if kind == 1:
            loads.append((offset, vaddr, align))
    sections = [struct.unpack_from("<IIQQQQIIQQ", data, shoff + i * shsize) for i in range(shnum)]

    def text(table, at):
        start = table[4] + at
        return data[start:data.index(b"\0", start)].decode()

    needed, names = [], []
    for kind, offset, size, link in ((s[1], s[4], s[5], s[6]) for s in sections):
        if kind == 6:  # dynamic
            for at in range(offset, offset + size, 16):
                tag, value = struct.unpack_from("<QQ", data, at)
                if tag == 1:
                    needed.append(text(sections[link], value))
        if kind == 11:  # dynamic symbols
            for at in range(offset, offset + size, 24):
                name, info, other, section, _, _ = struct.unpack_from("<IBBHQQ", data, at)
                if section and info >> 4 and other & 3 == 0:
                    names.append(text(sections[link], name))
    return machine, loads, needed, names


def check(data, prefix, allowed):
    machine, loads, needed, names = inspect(data)
    need(machine == 183, f"machine {machine}, not arm64")
    need(loads and all(a >= 16384 and (o - v) % a == 0 for o, v, a in loads), f"not made for 16 KiB pages: {loads}")
    need(set(needed) <= set(allowed), f"unexpected libraries {sorted(set(needed) - set(allowed))}")
    foreign = [n for n in names if not n.startswith(prefix) and n not in ("_init", "_fini", "JNI_OnLoad")]
    need(not foreign, f"visible names {foreign[:5]}")
    need(any(n.startswith(prefix) for n in names), "no JNI function")
    return {"needed": sorted(needed), "jni": sorted(n.removeprefix(prefix) for n in names if n.startswith(prefix))}


if __name__ == "__main__":
    try:
        with open(sys.argv[1], "rb") as file:
            print(check(file.read(), sys.argv[2], sys.argv[3:]))
    except (Bad, struct.error, ValueError) as error:
        raise SystemExit(f"{sys.argv[1]}: {error}")
