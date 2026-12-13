import Foundation

/// A cheap check before decoding stored JSON: the size and the nesting depth of arrays and
/// objects, so damaged or hostile data can never exhaust memory or the stack. It does not
/// validate the JSON; the decoder does.
enum JSONShape {
    /// Whether `data` is at most `maximumBytes` long, nests at most `maximumDepth` deep and closes
    /// every bracket and string. Brackets inside strings do not count.
    static func fits(_ data: Data, maximumBytes: Int, maximumDepth: Int) -> Bool {
        guard data.count <= maximumBytes else { return false }
        var scanner = Scanner()
        for byte in data where !scanner.consume(byte, maximumDepth: maximumDepth) {
            return false
        }
        return scanner.depth == 0 && !scanner.isInString
    }

    private struct Scanner {
        var depth = 0
        var isInString = false
        var isEscaped = false

        /// Reads one byte; false when the data breaks a limit.
        mutating func consume(_ byte: UInt8, maximumDepth: Int) -> Bool {
            if isInString {
                if isEscaped {
                    isEscaped = false
                } else if byte == UInt8(ascii: "\\") {
                    isEscaped = true
                } else if byte == UInt8(ascii: "\"") {
                    isInString = false
                }
                return true
            }
            switch byte {
            case UInt8(ascii: "\""):
                isInString = true
            case UInt8(ascii: "["), UInt8(ascii: "{"):
                depth += 1
                return depth <= maximumDepth
            case UInt8(ascii: "]"), UInt8(ascii: "}"):
                depth -= 1
                return depth >= 0
            default:
                break
            }
            return true
        }
    }
}
