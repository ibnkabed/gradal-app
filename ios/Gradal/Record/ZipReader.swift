import Compression
import Foundation

/// Minimal ZIP archive reader: STORE and DEFLATE entries, UTF-8 names, ZIP64 (an archive over 4 GB), no encryption.
/// Enough for .xlsx files written by Excel, Numbers, Noor and XLSXWriter, and for Gradal's own backups. Give a backup
/// as mapped data: its entries are written out piece by piece, never held whole.
struct ZipReader {
    enum ZipError: LocalizedError {
        case notZip
        case missing(String)
        case unsupported(String)
        case corrupt(String)

        var errorDescription: String? {
            switch self {
            case .notZip: return "الملف ليس أرشيف ZIP صالحًا"
            case .missing(let name): return "لا يوجد في الأرشيف: \(name)"
            case .unsupported(let name): return "صيغة غير مدعومة في الأرشيف: \(name)"
            case .corrupt(let name): return "الأرشيف تالف: \(name)"
            }
        }
    }

    private struct Entry {
        let name: String
        let flags: UInt16
        let method: UInt16
        let crc: UInt32
        let compressedSize: Int
        let size: Int
        let localOffset: Int
    }

    private let bytes: Data
    private let entries: [String: Entry]
    /// Entry names in the order of the central directory (directories end with "/").
    let names: [String]

    init(_ data: Data) throws {
        bytes = data
        let count = data.count
        guard count >= 22 else { throw ZipError.notZip }

        // End of central directory: the last 0x06054b50 within the final 64 KiB + 22 bytes.
        var eocd = -1
        var i = count - 22
        let lowest = max(0, count - 22 - 0xFFFF)
        while i >= lowest {
            if Self.u32(data, i) == 0x0605_4B50 { eocd = i; break }
            i -= 1
        }
        guard eocd >= 0 else { throw ZipError.notZip }
        var total = Int(Self.u16(data, eocd + 10))
        var centralSize = Int(Self.u32(data, eocd + 12))
        var centralOffset = Int(Self.u32(data, eocd + 16))
        if eocd >= 20, Self.u32(data, eocd - 20) == 0x0706_4B50 {       // ZIP64: the real numbers are in its own record
            guard let at = Self.u64(data, eocd - 12), at + 56 <= count, Self.u32(data, at) == 0x0606_4B50,
                  let t = Self.u64(data, at + 32), let s = Self.u64(data, at + 40), let o = Self.u64(data, at + 48)
            else { throw ZipError.notZip }
            (total, centralSize, centralOffset) = (t, s, o)
        }
        guard centralSize <= count, centralOffset <= count - centralSize else { throw ZipError.notZip }

        var map: [String: Entry] = [:]
        var order: [String] = []
        var p = centralOffset
        for _ in 0..<total {
            guard p + 46 <= count, Self.u32(data, p) == 0x0201_4B50 else { throw ZipError.notZip }
            let flags = Self.u16(data, p + 8)
            let method = Self.u16(data, p + 10)
            let crc = Self.u32(data, p + 16)
            var csize = Int(Self.u32(data, p + 20))
            var usize = Int(Self.u32(data, p + 24))
            let nameLen = Int(Self.u16(data, p + 28))
            let extraLen = Int(Self.u16(data, p + 30))
            let commentLen = Int(Self.u16(data, p + 32))
            var offset = Int(Self.u32(data, p + 42))
            guard p + 46 + nameLen + extraLen <= count else { throw ZipError.notZip }
            // ZIP64 extra field: the values that did not fit, in this order
            var x = p + 46 + nameLen
            let extraEnd = x + extraLen
            while x + 4 <= extraEnd {
                let size = Int(Self.u16(data, x + 2))
                if Self.u16(data, x) == 1 {
                    var q = x + 4
                    func next(_ v: inout Int) throws {
                        guard v == 0xFFFF_FFFF else { return }
                        guard q + 8 <= min(x + 4 + size, extraEnd), let n = Self.u64(data, q) else { throw ZipError.notZip }
                        v = n
                        q += 8
                    }
                    try next(&usize)
                    try next(&csize)
                    try next(&offset)
                }
                x += 4 + size
            }
            let start = data.startIndex + p + 46
            let raw = data.subdata(in: start..<(start + nameLen))
            let name = String(data: raw, encoding: .utf8) ?? String(decoding: raw, as: UTF8.self)
            if map[name] == nil { order.append(name) }
            map[name] = Entry(name: name, flags: flags, method: method, crc: crc,
                              compressedSize: csize, size: usize, localOffset: offset)
            p += 46 + nameLen + extraLen + commentLen
        }
        entries = map
        names = order
    }

    func contains(_ name: String) -> Bool { entries[name] != nil }

    /// The uncompressed content of one small entry; the CRC is checked.
    func data(_ name: String) throws -> Data {
        var out = Data()
        try read(name) { out.append($0) }
        return out
    }

    /// One entry's uncompressed content in a file; the CRC is checked.
    func extract(_ name: String, to url: URL) throws {
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let file = try FileHandle(forWritingTo: url)
        defer { try? file.close() }
        try read(name) { try file.write(contentsOf: $0) }
    }

    /// The entry in pieces, in order. DEFLATE (RFC 1951) goes through Compression's .zlib.
    private func read(_ name: String, _ write: @escaping (Data) throws -> Void) throws {
        guard let e = entries[name] else { throw ZipError.missing(name) }
        if e.flags & 0x0001 != 0 { throw ZipError.unsupported(name) }   // encrypted
        let h = e.localOffset
        guard h <= bytes.count - 30, Self.u32(bytes, h) == 0x0403_4B50 else { throw ZipError.corrupt(name) }
        let begin = h + 30 + Int(Self.u16(bytes, h + 26)) + Int(Self.u16(bytes, h + 28))
        guard e.compressedSize <= bytes.count, begin <= bytes.count - e.compressedSize else { throw ZipError.corrupt(name) }

        var crc = CRC32()
        var size = 0
        func emit(_ piece: Data) throws {
            size += piece.count
            guard size <= e.size else { throw ZipError.corrupt(name) }
            crc.update(piece)
            try write(piece)
        }
        var filter: OutputFilter?
        switch e.method {
        case 0: break
        case 8:
            filter = try OutputFilter(.decompress, using: .zlib) { if let piece = $0 { try emit(piece) } }
        default: throw ZipError.unsupported(name)
        }
        let start = bytes.startIndex + begin, end = start + e.compressedSize
        do {
            for at in stride(from: start, to: end, by: 1 << 20) {
                try autoreleasepool {
                    let piece = bytes.subdata(in: at..<min(at + 1 << 20, end))
                    if let filter { try filter.write(piece) } else { try emit(piece) }
                }
            }
            try filter?.finalize()
        } catch is FilterError {
            throw ZipError.corrupt(name)
        }
        guard size == e.size, crc.value == e.crc else { throw ZipError.corrupt(name) }
    }

    private static func u16(_ d: Data, _ at: Int) -> UInt16 {
        let i = d.startIndex + at
        return UInt16(d[i]) | (UInt16(d[i + 1]) << 8)
    }

    /// nil for a number no real archive has.
    private static func u64(_ d: Data, _ at: Int) -> Int? {
        let high = u32(d, at + 4)
        return high < 0x1000 ? Int(high) << 32 | Int(u32(d, at)) : nil
    }

    private static func u32(_ d: Data, _ at: Int) -> UInt32 {
        let i = d.startIndex + at
        return UInt32(d[i]) | (UInt32(d[i + 1]) << 8) | (UInt32(d[i + 2]) << 16) | (UInt32(d[i + 3]) << 24)
    }
}
