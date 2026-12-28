import Foundation

/// The CRC-32 of a ZIP entry, piece by piece.
struct CRC32 {
    private static let table: [UInt32] = (0..<256).map { n -> UInt32 in
        var c = UInt32(n)
        for _ in 0..<8 { c = (c & 1) != 0 ? (0xEDB8_8320 ^ (c >> 1)) : (c >> 1) }
        return c
    }
    private var state: UInt32 = 0xFFFF_FFFF
    var value: UInt32 { state ^ 0xFFFF_FFFF }

    mutating func update(_ data: Data) {
        var c = state
        Self.table.withUnsafeBufferPointer { table in
            data.withUnsafeBytes { bytes in
                for b in bytes { c = table[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
            }
        }
        state = c
    }
}

/// ZIP archive writer for backups, from files to a file piece by piece, so a backup with large books needs no memory.
/// STORE only (a PDF is compressed already); ZIP64 when the archive passes 4 GB. A single file stays under 4 GB.
final class ZipFileWriter {
    private struct Entry {
        let name: [UInt8]
        let crc: UInt32
        let size: UInt32
        let offset: UInt64
    }

    private let out: FileHandle
    private var at: UInt64 = 0
    private var entries: [Entry] = []

    init(_ url: URL) throws {
        FileManager.default.createFile(atPath: url.path, contents: nil)
        out = try FileHandle(forWritingTo: url)
    }

    deinit { try? out.close() }

    private static func le<T: FixedWidthInteger>(_ v: T) -> [UInt8] { withUnsafeBytes(of: v.littleEndian) { Array($0) } }

    // 2026-01-01 00:00 in DOS format; the date does not matter.
    private static let dosTime: UInt16 = 0
    private static let dosDate: UInt16 = UInt16(((2026 - 1980) << 9) | (1 << 5) | 1)

    private func put(_ bytes: [UInt8]) throws {
        try out.write(contentsOf: Data(bytes))
        at += UInt64(bytes.count)
    }

    /// Version needed, UTF-8 names, STORE, the date, the CRC and both sizes: the same in both headers.
    private static func fields(_ crc: UInt32, _ size: UInt32) -> [UInt8] {
        le(UInt16(20)) + le(UInt16(0x0800)) + le(UInt16(0)) + le(dosTime) + le(dosDate) + le(crc) + le(size) + le(size)
    }

    func add(_ path: String, file: URL) throws {
        let input = try FileHandle(forReadingFrom: file)
        defer { try? input.close() }
        let name = Array(path.utf8), offset = at
        func header(_ crc: UInt32, _ size: UInt32) -> [UInt8] {
            Self.le(UInt32(0x0403_4B50)) + Self.fields(crc, size) + Self.le(UInt16(name.count)) + Self.le(UInt16(0)) + name
        }
        try put(header(0, 0))
        var crc = CRC32()
        var size: UInt64 = 0
        var more = true
        while more {
            try autoreleasepool {
                guard let piece = try input.read(upToCount: 1 << 20), !piece.isEmpty else { more = false; return }
                crc.update(piece)
                try out.write(contentsOf: piece)
                size += UInt64(piece.count)
            }
        }
        guard let small = UInt32(exactly: size) else { throw CocoaError(.fileWriteUnknown) }
        at += size
        try out.seek(toOffset: offset)          // the CRC and the size are known only now
        try out.write(contentsOf: Data(header(crc.value, small)))
        try out.seek(toOffset: at)
        entries.append(Entry(name: name, crc: crc.value, size: small, offset: offset))
    }

    func finish() throws {
        let start = at, most = UInt64(UInt32.max)
        for e in entries {
            let far = e.offset >= most
            let extra = far ? Self.le(UInt16(1)) + Self.le(UInt16(8)) + Self.le(e.offset) : []
            var c = Self.le(UInt32(0x0201_4B50)) + Self.le(UInt16(20)) + Self.fields(e.crc, e.size)
            c += Self.le(UInt16(e.name.count)) + Self.le(UInt16(extra.count))
            c += Self.le(UInt16(0)) + Self.le(UInt16(0)) + Self.le(UInt16(0)) + Self.le(UInt32(0))   // comment, disk, attributes
            c += Self.le(far ? UInt32.max : UInt32(e.offset)) + e.name + extra
            try put(c)
        }
        let size = at - start, count = UInt64(entries.count)
        if start >= most || count >= 0xFFFF {
            let record = at
            try put(Self.le(UInt32(0x0606_4B50)) + Self.le(UInt64(44)) + Self.le(UInt16(45)) + Self.le(UInt16(45))
                + Self.le(UInt32(0)) + Self.le(UInt32(0)) + Self.le(count) + Self.le(count) + Self.le(size) + Self.le(start))
            try put(Self.le(UInt32(0x0706_4B50)) + Self.le(UInt32(0)) + Self.le(record) + Self.le(UInt32(1)))
        }
        let shown = UInt16(min(count, 0xFFFF))
        try put(Self.le(UInt32(0x0605_4B50)) + Self.le(UInt16(0)) + Self.le(UInt16(0)) + Self.le(shown) + Self.le(shown)
            + Self.le(UInt32(size)) + Self.le(UInt32(min(start, most))) + Self.le(UInt16(0)))
        try out.close()
    }
}
