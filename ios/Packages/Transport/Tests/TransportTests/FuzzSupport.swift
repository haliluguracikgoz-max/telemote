import Foundation

/// SplitMix64: a small seedable generator, so a fuzz failure repeats exactly.
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

/// Seeded input for fuzz tests: random numbers, bytes and text, and random edits of valid input.
/// Each test fixes its seed, so a failing case repeats exactly.
struct Fuzzer {
    private var generator: SplitMix64

    init(seed: UInt64) {
        generator = SplitMix64(seed: seed)
    }

    mutating func int(_ range: ClosedRange<Int>) -> Int {
        Int.random(in: range, using: &generator)
    }

    mutating func byte() -> UInt8 {
        UInt8(truncatingIfNeeded: generator.next())
    }

    mutating func uint32() -> UInt32 {
        UInt32(truncatingIfNeeded: generator.next())
    }

    mutating func uint64() -> UInt64 {
        generator.next()
    }

    /// One of `elements`, which must not be empty.
    mutating func pick<Element>(_ elements: [Element]) -> Element {
        elements[int(0...(elements.count - 1))]
    }

    mutating func data(count: Int) -> Data {
        var data = Data(capacity: count)
        for _ in 0..<count {
            data.append(byte())
        }
        return data
    }

    /// Up to `maxCount` characters from `alphabet`.
    mutating func string(from alphabet: [Character], maxCount: Int) -> String {
        var text = ""
        for _ in 0..<int(0...maxCount) {
            text.append(pick(alphabet))
        }
        return text
    }

    /// `text` with up to three characters from `alphabet` inserted, replaced or removed.
    mutating func edit(_ text: String, alphabet: [Character]) -> String {
        var characters = Array(text)
        for _ in 0..<int(0...3) {
            let position = int(0...characters.count)
            let character = pick(alphabet)
            switch int(0...2) {
            case 0:
                characters.insert(character, at: position)
            case 1 where position < characters.count:
                characters[position] = character
            default:
                if position < characters.count {
                    characters.remove(at: position)
                }
            }
        }
        return String(characters)
    }

    /// `input` with one to four random edits: a changed or flipped byte, inserted random bytes, a
    /// dropped range or a cut end, a repeated range, or a range spliced in from `donor`.
    mutating func mutate(_ input: Data, donor: Data = Data()) -> Data {
        var bytes = [UInt8](input)
        let donorBytes = [UInt8](donor)
        for _ in 0..<int(1...4) {
            randomEdit(&bytes, donor: donorBytes)
        }
        return Data(bytes)
    }

    private mutating func randomEdit(_ bytes: inout [UInt8], donor: [UInt8]) {
        let position = int(0...bytes.count)
        switch int(0...4) {
        case 0:
            guard position < bytes.count else { return }
            let flip = int(0...1) == 0
            let bit = UInt8(1) << UInt8(int(0...7))
            bytes[position] = flip ? bytes[position] ^ bit : byte()
        case 1:
            let count = int(1...8)
            let inserted = data(count: count)
            bytes.insert(contentsOf: inserted, at: position)
        case 2:
            let cutEnd = int(0...1) == 0
            let length = int(1...16)
            bytes.removeSubrange(position..<(cutEnd ? bytes.count : min(bytes.count, position + length)))
        case 3:
            let length = int(1...32)
            let repeated = Array(bytes[position..<min(bytes.count, position + length)])
            let target = int(0...bytes.count)
            bytes.insert(contentsOf: repeated, at: target)
        default:
            guard !donor.isEmpty else { return }
            let start = int(0...(donor.count - 1))
            let length = int(1...64)
            bytes.insert(contentsOf: donor[start..<min(donor.count, start + length)], at: position)
        }
    }
}
